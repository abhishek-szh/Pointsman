package io.flowforge.common.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * A comparison such as {@code nodes.fetch.status EQ 200}. Deliberately not an expression language: definitions come
 * from tenants, and a fixed set of operators leaves nothing to inject.
 */
public record Condition(String source, Operator operator, JsonNode value) {

    public enum Operator { EQ, NE, GT, GTE, LT, LTE, CONTAINS, EXISTS }

    /** @throws IllegalArgumentException if the configuration is incomplete or malformed */
    public static Condition parse(JsonNode config) {
        String source = config.path("source").asText("");
        if (!source.matches("input(\\.[\\w-]+)+|nodes(\\.[\\w-]+){1,}")) {
            throw new IllegalArgumentException("source must look like input.<field> or nodes.<node>.<field>");
        }
        Operator operator;
        try {
            operator = Operator.valueOf(config.path("operator").asText(""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("operator must be one of EQ, NE, GT, GTE, LT, LTE, CONTAINS, EXISTS", e);
        }
        JsonNode value = config.path("value");
        if (operator != Operator.EXISTS && value.isMissingNode()) {
            throw new IllegalArgumentException("value is required for operator " + operator);
        }
        return new Condition(source, operator, value);
    }

    /** Key of the node whose output is read, if any. */
    public Optional<String> referencedNode() {
        String[] parts = source.split("\\.");
        return parts[0].equals("nodes") ? Optional.of(parts[1]) : Optional.empty();
    }

    /** @param context object with the members {@code input} and {@code nodes} */
    public boolean evaluate(JsonNode context) {
        JsonNode actual = context;
        for (String part : source.split("\\.")) {
            actual = actual.isArray() && part.matches("\\d{1,9}") ? actual.path(Integer.parseInt(part)) : actual.path(part);
        }
        if (actual.isMissingNode() || actual.isNull()) {
            return operator == Operator.NE && !value.isNull() || operator == Operator.EQ && value.isNull();
        }
        return switch (operator) {
            case EXISTS -> true;
            case EQ -> same(actual);
            case NE -> !same(actual);
            case CONTAINS -> contains(actual);
            case GT -> compare(actual) > 0;
            case GTE -> compare(actual) >= 0;
            case LT -> compare(actual) < 0;
            case LTE -> compare(actual) <= 0;
        };
    }

    private boolean same(JsonNode actual) {
        if (actual.isNumber() && value.isNumber()) {
            return compare(actual) == 0;
        }
        return actual.isValueNode() && value.isValueNode() ? actual.asText().equals(value.asText()) : actual.equals(value);
    }

    private boolean contains(JsonNode actual) {
        if (actual.isArray()) {
            for (JsonNode element : actual) {
                if (same(element)) {
                    return true;
                }
            }
            return false;
        }
        return actual.asText().contains(value.asText());
    }

    private int compare(JsonNode actual) {
        try {
            return new BigDecimal(actual.asText()).compareTo(new BigDecimal(value.asText()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("%s cannot compare '%s' with '%s'".formatted(operator, actual.asText(), value.asText()), e);
        }
    }
}
