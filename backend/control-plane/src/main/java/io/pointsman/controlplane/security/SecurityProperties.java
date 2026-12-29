package io.pointsman.controlplane.security;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("pointsman.security")
public record SecurityProperties(
        @NotNull @Size(min = 32, message = "must be at least 32 characters") String jwtSecret,
        @NotNull Duration accessTokenTtl, @NotNull Duration refreshTokenTtl, boolean cookieSecure,
        String bootstrapAdminEmail, String bootstrapAdminPassword) {
}
