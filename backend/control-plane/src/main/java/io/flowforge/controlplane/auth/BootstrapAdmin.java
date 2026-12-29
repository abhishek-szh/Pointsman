package io.flowforge.controlplane.auth;

import io.flowforge.controlplane.organization.OrganizationService;
import io.flowforge.controlplane.organization.User;
import io.flowforge.controlplane.organization.UserRepository;
import io.flowforge.controlplane.security.SecurityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Creates the platform administrator from the environment, once. */
@Component
class BootstrapAdmin implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdmin.class);

    private final SecurityProperties properties;
    private final UserRepository users;
    private final OrganizationService organizations;
    private final PasswordEncoder passwords;
    private final TransactionTemplate transaction;

    BootstrapAdmin(SecurityProperties properties, UserRepository users, OrganizationService organizations, PasswordEncoder passwords,
                   TransactionTemplate transaction) {
        this.properties = properties;
        this.users = users;
        this.organizations = organizations;
        this.passwords = passwords;
        this.transaction = transaction;
    }

    @Override
    public void run(ApplicationArguments args) {
        String email = properties.bootstrapAdminEmail();
        if (email == null || email.isBlank() || users.findByEmail(User.normalize(email)).isPresent()) {
            return;
        }
        if (properties.bootstrapAdminPassword() == null || properties.bootstrapAdminPassword().length() < 12) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_PASSWORD needs at least 12 characters");
        }
        try {
            transaction.executeWithoutResult(tx -> organizations.create("Platform",
                    users.saveAndFlush(new User(email, "Platform administrator", passwords.encode(properties.bootstrapAdminPassword()), true))));
            log.info("Created the platform administrator");
        } catch (DataIntegrityViolationException e) {
            log.info("Another instance has just created the platform administrator");
        }
    }
}
