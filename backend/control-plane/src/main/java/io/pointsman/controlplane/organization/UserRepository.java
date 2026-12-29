package io.pointsman.controlplane.organization;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<User, UUID> {

    /** @param email normalized with {@link User#normalize} */
    @Query("SELECT u FROM User u WHERE lower(u.email) = :email")
    Optional<User> findByEmail(String email);
}
