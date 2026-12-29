package io.flowforge.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.flowforge.worker.PermanentTaskException;
import io.flowforge.worker.TaskContext;
import io.flowforge.worker.TaskHandler;
import io.flowforge.worker.WorkerProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Calls a URL. Client errors are permanent; server errors, 408 and 429 are retried. Every attempt sends the same
 * {@code Idempotency-Key}, so services that honour it perform the effect once.
 *
 * <p>URLs come from tenants, so private and local addresses are refused and redirects are not followed.
 */
@Component
class HttpTask implements TaskHandler {

    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD");
    private static final int MAX_BODY_BYTES = 64 * 1024;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final boolean allowPrivate;

    HttpTask(WorkerProperties properties) {
        this.allowPrivate = properties.httpAllowPrivateAddresses();
    }

    @Override
    public String type() {
        return "http.request";
    }

    @Override
    public JsonNode execute(TaskContext context) throws PermanentTaskException, IOException, InterruptedException {
        HttpRequest request = buildRequest(context);
        requirePublicAddress(request.uri());
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        String body;
        try (InputStream in = response.body()) {
            body = new String(in.readNBytes(MAX_BODY_BYTES), StandardCharsets.UTF_8);
        }
        int status = response.statusCode();
        context.log().accept("%s %s returned %d".formatted(request.method(), request.uri().getHost(), status));
        if (status >= 500 || status == 429 || status == 408) {
            throw new IOException("The server answered with status " + status);
        }
        if (status >= 400) {
            throw new PermanentTaskException("The server refused the request with status " + status);
        }
        return JsonNodeFactory.instance.objectNode().put("status", status).put("body", body);
    }

    private static HttpRequest buildRequest(TaskContext context) throws PermanentTaskException {
        String method = context.config().path("method").asText("GET").toUpperCase(Locale.ROOT);
        if (!METHODS.contains(method)) {
            throw new PermanentTaskException("Unsupported method " + method);
        }
        try {
            URI uri = URI.create(context.requireText("url"));
            JsonNode body = context.config().path("body");
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5));
            for (Map.Entry<String, JsonNode> header : context.config().path("headers").properties()) {
                builder.setHeader(header.getKey(), header.getValue().asText());
            }
            builder.setHeader("Idempotency-Key", context.idempotencyKey());
            return builder.method(method, body.isMissingNode() || body.isNull() ? BodyPublishers.noBody()
                    : BodyPublishers.ofString(body.isTextual() ? body.asText() : body.toString())).build();
        } catch (IllegalArgumentException e) {
            throw new PermanentTaskException("Invalid request: " + e.getMessage(), e);
        }
    }

    // shortcut: the client resolves the name again, so a DNS answer changing in between slips through; restrict worker egress on the network too
    private void requirePublicAddress(URI uri) throws PermanentTaskException, IOException {
        if (allowPrivate) {
            return;
        }
        for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
            if (!isPublic(address)) {
                throw new PermanentTaskException("Requests to private or local addresses are not allowed");
            }
        }
    }

    static boolean isPublic(InetAddress address) {
        byte[] b = address.getAddress();
        boolean uniqueLocalV6 = b.length == 16 && (b[0] & 0xfe) == 0xfc;
        boolean carrierNat = b.length == 4 && b[0] == 100 && (b[1] & 0xc0) == 64;
        boolean thisNetwork = b.length == 4 && b[0] == 0;
        return !(address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress() || uniqueLocalV6 || carrierNat || thisNetwork);
    }
}
