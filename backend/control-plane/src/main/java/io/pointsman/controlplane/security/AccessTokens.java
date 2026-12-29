package io.pointsman.controlplane.security;

import java.time.Instant;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/** Issues access tokens and turns verified ones back into a {@link CurrentUser}. */
@Component
public class AccessTokens implements Converter<Jwt, AbstractAuthenticationToken> {

    static final String ISSUER = "pointsman";

    private final JwtEncoder encoder;
    private final SecurityProperties properties;
    private final Sessions sessions;

    AccessTokens(JwtEncoder encoder, SecurityProperties properties, Sessions sessions) {
        this.encoder = encoder;
        this.properties = properties;
        this.sessions = sessions;
    }

    public String issue(CurrentUser user) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(ISSUER).issuedAt(now).expiresAt(now.plus(properties.accessTokenTtl()))
                .subject(user.userId().toString()).claim("org", user.organizationId().toString())
                .claim("role", user.role().name()).claim("sid", user.sessionId().toString()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        CurrentUser user = new CurrentUser(UUID.fromString(jwt.getSubject()), UUID.fromString(jwt.getClaimAsString("org")),
                Role.valueOf(jwt.getClaimAsString("role")), UUID.fromString(jwt.getClaimAsString("sid")));
        if (!sessions.isActive(user.sessionId())) {
            throw new InvalidBearerTokenException("Session has been revoked");
        }
        return UsernamePasswordAuthenticationToken.authenticated(user, jwt, AuthorityUtils.createAuthorityList("ROLE_" + user.role()));
    }
}
