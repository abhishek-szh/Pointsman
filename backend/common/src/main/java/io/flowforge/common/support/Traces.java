package io.flowforge.common.support;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

/** Captures the current span as a W3C traceparent, so a trace survives being parked in the database. */
@Component
public class Traces {

    private final Tracer tracer;

    public Traces(Tracer tracer) {
        this.tracer = tracer;
    }

    public String currentTraceParent() {
        Span span = tracer.currentSpan();
        if (span == null || span.isNoop()) {
            return null;
        }
        var ctx = span.context();
        return "00-%s-%s-%s".formatted(ctx.traceId(), ctx.spanId(), Boolean.TRUE.equals(ctx.sampled()) ? "01" : "00");
    }
}
