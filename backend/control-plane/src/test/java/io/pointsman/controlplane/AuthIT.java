package io.pointsman.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuthIT extends ApiTest {

    @ParameterizedTest
    @ValueSource(strings = {"/jobs", "/workflows", "/organization/members", "/audit-events", "/dashboard/overview", "/workers", "/events", "/auth/me"})
    void everythingNeedsAToken(String path) throws Exception {
        assertThat(call("GET", path, null, null).status()).isEqualTo(401);
        assertThat(call("GET", path, "eyJhbGciOiJub25lIn0.eyJzdWIiOiJ4In0.", null).status()).as("unsigned token").isEqualTo(401);
    }

    @Test
    void registersAndSignsIn() throws Exception {
        Account account = register();
        Response login = login(account.email().toUpperCase(), PASSWORD);
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.body().toString()).doesNotContain(login.refreshCookie()).doesNotContainIgnoringCase("password");
        assertThat(call("GET", "/auth/me", account(account.email(), login).token(), null).body().get("role").asText()).isEqualTo("ORGANIZATION_ADMIN");
        assertThat(jdbc.sql("SELECT password_hash FROM users WHERE id = ?").param(account.userId()).query(String.class).single()).startsWith("{bcrypt}");
    }

    @Test
    void rejectsWeakPasswordsAndNamesTheField() throws Exception {
        Response r = call("POST", "/auth/register", null, "{\"email\":\"nope\",\"password\":\"short\",\"displayName\":\"x\",\"organizationName\":\"y\"}");
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body().get("fields").has("password")).isTrue();
        assertThat(r.body().get("fields").has("email")).isTrue();
    }

    @Test
    void wrongPasswordAndUnknownAccountLookTheSame() throws Exception {
        Response wrong = login(register().email(), "wrong password!!");
        Response unknown = login("nobody@example.com", "wrong password!!");
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(unknown.body()).isEqualTo(wrong.body());
    }

    @Test
    void limitsSignInAttempts() throws Exception {
        String email = register().email();
        for (int i = 0; i < 5; i++) {
            assertThat(login(email, "wrong password!!").status()).isEqualTo(401);
        }
        assertThat(login(email, PASSWORD).status()).isEqualTo(429);
    }

    @Test
    void rotatesRefreshTokensAndEndsTheSessionOnReuse() throws Exception {
        Account account = register();
        Response second = refresh(account.refreshCookie());
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.refreshCookie()).isNotEqualTo(account.refreshCookie());

        assertThat(refresh(account.refreshCookie()).status()).as("stolen token").isEqualTo(401);
        assertThat(refresh(second.refreshCookie()).status()).as("whole family revoked").isEqualTo(401);
        assertThat(call("GET", "/auth/me", account(account.email(), second).token(), null).status()).as("access token too").isEqualTo(401);
    }

    @Test
    void parallelUseOfOneRefreshTokenSucceedsAtMostOnce() throws Exception {
        String cookie = register().refreshCookie();
        try (var pool = Executors.newFixedThreadPool(5)) {
            List<Callable<Integer>> attempts = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                attempts.add(() -> refresh(cookie).status());
            }
            List<Integer> statuses = new ArrayList<>();
            for (var f : pool.invokeAll(attempts)) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsOnlyOnce(200);
        }
    }

    @Test
    void logoutRevokesTheAccessTokenImmediately() throws Exception {
        Account account = register();
        assertThat(call("GET", "/auth/me", account.token(), null).status()).isEqualTo(200);
        perform("POST", "/auth/logout", null, null, account.refreshCookie(), null);
        assertThat(call("GET", "/auth/me", account.token(), null).status()).isEqualTo(401);
        assertThat(refresh(account.refreshCookie()).status()).isEqualTo(401);
    }
}
