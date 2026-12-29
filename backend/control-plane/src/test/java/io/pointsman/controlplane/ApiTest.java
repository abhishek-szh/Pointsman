package io.pointsman.controlplane;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import testapp.PostgresTest;

/** Calls the real API with real PostgreSQL and Redis behind it. */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
abstract class ApiTest extends PostgresTest {

    static final String PASSWORD = "correct horse battery";

    @SuppressWarnings("resource") // stopped by Ryuk when the JVM exits
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper mapper;

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        REDIS.start();
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("pointsman.security.jwt-secret", () -> "test-secret-test-secret-test-secret-");
        registry.add("pointsman.rate-limit.login-per-minute", () -> 5);
    }

    record Response(int status, JsonNode body, String refreshCookie) {
        UUID id() {
            return UUID.fromString(body.get("id").asText());
        }
    }

    record Account(String email, String token, String refreshCookie, UUID userId, UUID organizationId) {
    }

    Account register() throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        Response r = call("POST", "/auth/register", null, """
                {"email":"%s","password":"%s","displayName":"Test","organizationName":"Org"}""".formatted(email, PASSWORD));
        return account(email, r);
    }

    Account account(String email, Response r) {
        JsonNode user = r.body().get("user");
        return new Account(email, r.body().get("accessToken").asText(), r.refreshCookie(), UUID.fromString(user.get("id").asText()),
                UUID.fromString(user.get("organizationId").asText()));
    }

    /** Adds a new person to the admin's organization and signs them in there. */
    Account member(Account admin, String role) throws Exception {
        Account person = register();
        call("POST", "/organization/members", admin.token(), "{\"email\":\"%s\",\"role\":\"%s\"}".formatted(person.email(), role));
        return account(person.email(), call("POST", "/auth/switch-organization", person.token(),
                "{\"organizationId\":\"%s\"}".formatted(admin.organizationId())));
    }

    Response login(String email, String password) throws Exception {
        return call("POST", "/auth/login", null, "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password));
    }

    Response refresh(String cookie) throws Exception {
        return perform("POST", "/auth/refresh", null, null, cookie, null);
    }

    Response call(String method, String path, String token, String body) throws Exception {
        return perform(method, path, token, body, null, null);
    }

    Response perform(String method, String path, String token, String body, String cookie, String idempotencyKey) throws Exception {
        var request = request(HttpMethod.valueOf(method), URI.create("/api/v1" + path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        if (cookie != null) {
            request.cookie(new Cookie("ff_refresh", cookie));
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        Cookie set = response.getCookie("ff_refresh");
        return new Response(response.getStatus(), mapper.readTree(response.getContentAsString()), set == null ? null : set.getValue());
    }
}
