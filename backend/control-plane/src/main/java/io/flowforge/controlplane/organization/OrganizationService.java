package io.flowforge.controlplane.organization;

import io.flowforge.controlplane.audit.AuditService;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.security.Role;
import io.flowforge.controlplane.security.Sessions;
import io.flowforge.controlplane.web.ApiException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class OrganizationService {

    public record OrganizationView(UUID id, String name, String slug, Role role, Instant createdAt) {
    }

    public record MemberView(UUID userId, String email, String displayName, Role role, boolean enabled, Instant joinedAt) {
    }

    private final OrganizationRepository organizations;
    private final MemberRepository members;
    private final UserRepository users;
    private final Sessions sessions;
    private final AuditService audit;
    private final JdbcClient jdbc;

    OrganizationService(OrganizationRepository organizations, MemberRepository members, UserRepository users, Sessions sessions,
                        AuditService audit, JdbcClient jdbc) {
        this.organizations = organizations;
        this.members = members;
        this.users = users;
        this.sessions = sessions;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** Creates an organization with its default queue and retry policy, administered by {@code owner}. */
    public Organization create(String name, User owner) {
        Organization organization = organizations.saveAndFlush(new Organization(name));
        members.saveAndFlush(new OrganizationMember(organization, owner, Role.ORGANIZATION_ADMIN));
        jdbc.sql("INSERT INTO queues (id, organization_id, name) VALUES (?, ?, 'default')")
                .params(UUID.randomUUID(), organization.getId()).update();
        jdbc.sql("""
                INSERT INTO retry_policies (id, organization_id, name, max_attempts, initial_delay_ms, multiplier, max_delay_ms)
                VALUES (?, ?, 'default', 4, 1000, 2, 60000)""").params(UUID.randomUUID(), organization.getId()).update();
        audit.record(organization.getId(), owner.getId(), "ORGANIZATION_CREATED", "organization", organization.getId(), Map.of("name", name));
        return organization;
    }

    @PreAuthorize("hasRole('VIEWER')")
    public OrganizationView create(CurrentUser user, String name) {
        return view(create(name, users.findById(user.userId()).orElseThrow()), Role.ORGANIZATION_ADMIN);
    }

    /** Organizations the caller can switch to; platform administrators see all of them. */
    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    public List<OrganizationView> list(CurrentUser user) {
        if (user.role() == Role.SUPER_ADMIN) {
            return organizations.findAll().stream().map(o -> view(o, Role.SUPER_ADMIN)).toList();
        }
        return members.findByUserIdOrderByCreatedAt(user.userId()).stream().map(m -> view(m.getOrganization(), m.getRole())).toList();
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public OrganizationView rename(CurrentUser user, String name) {
        Organization organization = organizations.findById(user.organizationId()).orElseThrow();
        organization.rename(name);
        audit.record(user, "ORGANIZATION_RENAMED", "organization", organization.getId(), Map.of("name", name));
        return view(organization, user.role());
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    public List<MemberView> members(CurrentUser user) {
        return members.findByOrganizationIdOrderByCreatedAt(user.organizationId()).stream().map(OrganizationService::view).toList();
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public MemberView addMember(CurrentUser user, String email, Role role) {
        requireAssignable(role);
        User added = users.findByEmail(User.normalize(email))
                .orElseThrow(() -> ApiException.invalid("No account uses this email address. Ask the person to register first."));
        if (members.findByOrganizationIdAndUserId(user.organizationId(), added.getId()).isPresent()) {
            throw ApiException.conflict("This person is already a member");
        }
        OrganizationMember member = members.save(
                new OrganizationMember(organizations.findById(user.organizationId()).orElseThrow(), added, role));
        audit.record(user, "MEMBER_ADDED", "user", added.getId(), Map.of("email", added.getEmail(), "role", role));
        return view(member);
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public MemberView changeRole(CurrentUser user, UUID memberId, Role role) {
        requireAssignable(role);
        OrganizationMember member = lockedMember(user, memberId);
        if (role != Role.ORGANIZATION_ADMIN) {
            requireAnotherAdmin(user, member);
        }
        audit.record(user, "MEMBER_ROLE_CHANGED", "user", memberId, Map.of("from", member.getRole(), "to", role));
        member.setRole(role);
        sessions.revokeAll(memberId, user.organizationId());
        return view(member);
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public void removeMember(CurrentUser user, UUID memberId) {
        OrganizationMember member = lockedMember(user, memberId);
        requireAnotherAdmin(user, member);
        members.delete(member);
        sessions.revokeAll(memberId, user.organizationId());
        audit.record(user, "MEMBER_REMOVED", "user", memberId, Map.of("email", member.getUser().getEmail()));
    }

    /** Locks or unlocks an account on the whole platform. */
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public void setEnabled(CurrentUser user, UUID userId, boolean enabled) {
        User target = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        if (userId.equals(user.userId())) {
            throw ApiException.conflict("You cannot lock your own account");
        }
        target.setEnabled(enabled);
        if (!enabled) {
            sessions.revokeAll(userId);
        }
        audit.record(user, enabled ? "USER_UNLOCKED" : "USER_LOCKED", "user", userId, Map.of("email", target.getEmail()));
    }

    private OrganizationMember lockedMember(CurrentUser user, UUID memberId) {
        organizations.lock(user.organizationId());
        return members.findByOrganizationIdAndUserId(user.organizationId(), memberId).orElseThrow(() -> ApiException.notFound("Member"));
    }

    private void requireAnotherAdmin(CurrentUser user, OrganizationMember member) {
        if (member.getRole() == Role.ORGANIZATION_ADMIN
                && members.countByOrganizationIdAndRole(user.organizationId(), Role.ORGANIZATION_ADMIN) == 1) {
            throw ApiException.conflict("An organization needs at least one administrator");
        }
    }

    private static void requireAssignable(Role role) {
        if (role == Role.SUPER_ADMIN) {
            throw ApiException.invalid("SUPER_ADMIN is a platform role and cannot be given within an organization");
        }
    }

    private static OrganizationView view(Organization o, Role role) {
        return new OrganizationView(o.getId(), o.getName(), o.getSlug(), role, o.getCreatedAt());
    }

    private static MemberView view(OrganizationMember m) {
        User u = m.getUser();
        return new MemberView(u.getId(), u.getEmail(), u.getDisplayName(), m.getRole(), u.isEnabled(), m.getCreatedAt());
    }
}
