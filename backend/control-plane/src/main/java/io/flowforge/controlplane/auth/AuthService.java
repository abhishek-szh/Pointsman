package io.flowforge.controlplane.auth;

import io.flowforge.controlplane.audit.AuditService;
import io.flowforge.controlplane.organization.MemberRepository;
import io.flowforge.controlplane.organization.Organization;
import io.flowforge.controlplane.organization.OrganizationMember;
import io.flowforge.controlplane.organization.OrganizationRepository;
import io.flowforge.controlplane.organization.OrganizationService;
import io.flowforge.controlplane.organization.User;
import io.flowforge.controlplane.organization.UserRepository;
import io.flowforge.controlplane.security.AccessTokens;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.security.RateLimiter;
import io.flowforge.controlplane.security.Role;
import io.flowforge.controlplane.security.SecurityProperties;
import io.flowforge.controlplane.security.Sessions;
import io.flowforge.controlplane.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration, login and rotating refresh tokens. */
@Service
public class AuthService {

    public record UserView(UUID id, String email, String displayName, Role role, UUID organizationId, String organizationName) {
    }

    /** @param refreshToken goes into the HttpOnly cookie, never into a response body */
    public record Session(String accessToken, long expiresInSeconds, UserView user, String refreshToken) {
    }

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final MemberRepository members;
    private final OrganizationRepository organizations;
    private final OrganizationService organizationService;
    private final RefreshTokenRepository tokens;
    private final AccessTokens accessTokens;
    private final Sessions sessions;
    private final PasswordEncoder passwords;
    private final SecurityProperties properties;
    private final RateLimiter limiter;
    private final AuditService audit;
    private final int loginsPerMinute;
    private final String dummyHash;

    AuthService(UserRepository users, MemberRepository members, OrganizationRepository organizations, OrganizationService organizationService,
                RefreshTokenRepository tokens, AccessTokens accessTokens, Sessions sessions, PasswordEncoder passwords,
                SecurityProperties properties, RateLimiter limiter, AuditService audit,
                @Value("${flowforge.rate-limit.login-per-minute}") int loginsPerMinute) {
        this.users = users;
        this.members = members;
        this.organizations = organizations;
        this.organizationService = organizationService;
        this.tokens = tokens;
        this.accessTokens = accessTokens;
        this.sessions = sessions;
        this.passwords = passwords;
        this.properties = properties;
        this.limiter = limiter;
        this.audit = audit;
        this.loginsPerMinute = loginsPerMinute;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public Session register(String email, String password, String displayName, String organizationName) {
        if (users.findByEmail(User.normalize(email)).isPresent()) {
            throw ApiException.conflict("An account with this email address already exists");
        }
        User user = users.saveAndFlush(new User(email, displayName, passwords.encode(password), false));
        Organization organization = organizationService.create(organizationName, user);
        return open(user, organization, Role.ORGANIZATION_ADMIN, UUID.randomUUID());
    }

    @Transactional
    public Session login(String email, String password, String address) {
        String normalized = User.normalize(email);
        if (!limiter.allow("login:" + address + ":" + normalized, loginsPerMinute)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts. Try again in a minute.");
        }
        User user = users.findByEmail(normalized).orElse(null);
        // Hash even for unknown addresses, so response time does not reveal which accounts exist.
        boolean matches = passwords.matches(password, user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches || !user.isEnabled()) {
            log.info("Rejected sign-in from {}", address);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Email or password is wrong");
        }
        OrganizationMember first = members.findByUserIdOrderByCreatedAt(user.getId()).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "Your account does not belong to any organization"));
        audit.record(first.getOrganization().getId(), user.getId(), "LOGIN", "user", user.getId(), Map.of());
        return open(user, first.getOrganization(), user.isSuperAdmin() ? Role.SUPER_ADMIN : first.getRole(), UUID.randomUUID());
    }

    /**
     * Exchanges a refresh token for a new pair. Every token works once; seeing one again means that it was copied, so
     * the whole session ends for both the thief and the owner.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Session refresh(String refreshToken) {
        RefreshToken token = tokens.findByTokenHash(hash(refreshToken)).orElseThrow(AuthService::signInAgain);
        if (token.usedAt != null && token.revokedAt == null) {
            log.warn("Refresh token reuse detected, revoking session {}", token.familyId);
            sessions.revoke(token.familyId);
            audit.record(token.organizationId, token.userId, "TOKEN_REUSE_DETECTED", "session", token.familyId, Map.of());
        }
        if (token.usedAt != null || token.revokedAt != null || token.expiresAt.isBefore(Instant.now())) {
            throw signInAgain();
        }
        token.usedAt = Instant.now();
        User user = users.findById(token.userId).filter(User::isEnabled).orElseThrow(AuthService::signInAgain);
        return open(user, organizations.findById(token.organizationId).orElseThrow(), roleIn(user, token.organizationId), token.familyId);
    }

    /** Moves the caller to another organization in a new session. */
    @Transactional
    public Session switchOrganization(CurrentUser current, UUID organizationId) {
        User user = users.findById(current.userId()).orElseThrow();
        Organization target = organizations.findById(organizationId).orElseThrow(() -> ApiException.notFound("Organization"));
        Role role = roleIn(user, organizationId);
        sessions.revoke(current.sessionId());
        return open(user, target, role, UUID.randomUUID());
    }

    @Transactional
    public void logout(String refreshToken) {
        tokens.findByTokenHash(hash(refreshToken)).ifPresent(token -> {
            sessions.revoke(token.familyId);
            audit.record(token.organizationId, token.userId, "LOGOUT", "user", token.userId, Map.of());
        });
    }

    @Transactional(readOnly = true)
    public UserView me(CurrentUser current) {
        return view(users.findById(current.userId()).orElseThrow(), organizations.findById(current.organizationId()).orElseThrow(), current.role());
    }

    private Role roleIn(User user, UUID organizationId) {
        if (user.isSuperAdmin()) {
            return Role.SUPER_ADMIN;
        }
        return members.findByOrganizationIdAndUserId(organizationId, user.getId()).map(OrganizationMember::getRole)
                .orElseThrow(() -> ApiException.notFound("Organization"));
    }

    private Session open(User user, Organization organization, Role role, UUID sessionId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tokens.save(new RefreshToken(sessionId, user.getId(), organization.getId(), hash(refreshToken),
                Instant.now().plus(properties.refreshTokenTtl())));
        String accessToken = accessTokens.issue(new CurrentUser(user.getId(), organization.getId(), role, sessionId));
        return new Session(accessToken, properties.accessTokenTtl().toSeconds(), view(user, organization, role), refreshToken);
    }

    private static UserView view(User user, Organization organization, Role role) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), role, organization.getId(), organization.getName());
    }

    private static ApiException signInAgain() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "Sign in again");
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
