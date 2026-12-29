package io.flowforge.controlplane.web;

import java.util.Map;
import org.springframework.http.HttpStatus;

/** An expected refusal whose message is safe to show to the caller. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final transient Map<String, Object> properties;

    public ApiException(HttpStatus status, String message, Map<String, Object> properties) {
        super(message);
        this.status = status;
        this.properties = properties;
    }

    public ApiException(HttpStatus status, String message) {
        this(status, message, Map.of());
    }

    /** Also used for resources of other organizations, so their existence is not revealed. */
    public static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, what + " not found");
    }

    public static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, message);
    }

    public static ApiException invalid(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    public HttpStatus status() {
        return status;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
