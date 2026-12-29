package io.pointsman.worker.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.pointsman.worker.PermanentTaskException;
import io.pointsman.worker.TaskContext;
import io.pointsman.worker.WorkerProperties;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HttpTaskTest {

    private final List<String> keys = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.sendResponseHeaders(Integer.parseInt(exchange.getRequestURI().getPath().substring(1)), -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static HttpTask task(boolean allowPrivate) {
        Duration second = Duration.ofSeconds(1);
        return new HttpTask(new WorkerProperties("w", 1, Set.of(), second, second.multipliedBy(3), second, second, second, allowPrivate));
    }

    private static TaskContext context(String url) {
        ObjectNode config = JsonNodeFactory.instance.objectNode().put("url", url);
        return new TaskContext(UUID.randomUUID(), UUID.randomUUID(), 1, "key-1", config, null, null, line -> { });
    }

    private String url(int status) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + status;
    }

    @Test
    void repeatsTheSameIdempotencyKey() throws Exception {
        assertThat(task(true).execute(context(url(200))).get("status").asInt()).isEqualTo(200);
        task(true).execute(context(url(200)));
        assertThat(keys).containsExactly("key-1", "key-1");
    }

    @Test
    void onlyServerSideProblemsAreWorthRetrying() {
        assertThatThrownBy(() -> task(true).execute(context(url(503)))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> task(true).execute(context(url(429)))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> task(true).execute(context(url(404)))).isInstanceOf(PermanentTaskException.class);
    }

    @Test
    void refusesInternalTargetsByDefault() {
        assertThatThrownBy(() -> task(false).execute(context(url(200)))).isInstanceOf(PermanentTaskException.class).hasMessageContaining("private");
        assertThat(keys).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"file:///etc/passwd", "not a url", "/relative"})
    void refusesAnythingButHttpUrls(String url) {
        assertThatThrownBy(() -> task(false).execute(context(url))).isInstanceOf(PermanentTaskException.class);
    }

    @ParameterizedTest
    @CsvSource({"8.8.8.8,true", "169.254.169.254,false", "10.1.2.3,false", "172.20.0.1,false", "192.168.1.1,false", "100.64.0.1,false",
        "0.0.0.0,false", "::1,false", "fd00::1,false", "::ffff:127.0.0.1,false", "2001:4860:4860::8888,true"})
    void knowsPublicAddresses(String address, boolean expected) throws Exception {
        assertThat(HttpTask.isPublic(InetAddress.getByName(address))).isEqualTo(expected);
    }
}
