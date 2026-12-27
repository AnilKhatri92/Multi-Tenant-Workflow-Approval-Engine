package com.flowforge.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import java.util.regex.Pattern;

/**
 * Validates and evaluates declarative, scalar workflow step conditions.
 */
final class WorkflowCondition {
    private static final Pattern FIELD_PATH =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    private WorkflowCondition() {}

    /**
     * Evaluates the condition against the payload without coercing mismatched types.
     * Missing fields never match, even for inequality; a null rule is unconditional.
     *
     * @param condition optional step rule
     * @param payload request JSON used for dot-separated field lookup
     * @return whether this condition matches
     * @throws IllegalArgumentException if the condition is invalid
     */
    static boolean matches(JsonNode condition, JsonNode payload) {
        if (condition == null || condition.isNull()) {
            return true;
        }
        validate(condition);
        JsonNode actual = payload;
        for (String segment : condition.get("field").textValue().split("\\.")) {
            actual = actual.path(segment);
        }
        JsonNode expected = condition.get("value");
        // Missing fields or mismatched types never match, including NE.
        if (actual.isMissingNode() || actual.getNodeType() != expected.getNodeType()) {
            return false;
        }
        int comparison = actual.getNodeType() == JsonNodeType.NUMBER
                ? actual.decimalValue().compareTo(expected.decimalValue()) : 0;
        boolean equal = actual.isNumber() ? comparison == 0 : actual.equals(expected);
        return switch (condition.get("operator").textValue()) {
            case "EQ" -> equal;
            case "NE" -> !equal;
            case "GT" -> comparison > 0;
            case "GTE" -> comparison >= 0;
            case "LT" -> comparison < 0;
            case "LTE" -> comparison <= 0;
            default -> throw new IllegalArgumentException("Unsupported condition operator");
        };
    }

    /**
     * Checks rule structure, field syntax, operator and value type, and JSONB numeric bounds.
     *
     * @param condition optional rule to validate
     * @throws IllegalArgumentException if the rule is malformed or unsupported
     */
    static void validate(JsonNode condition) {
        if (condition == null || condition.isNull()) {
            return;
        }
        JsonNode field = condition.path("field");
        JsonNode operator = condition.path("operator");
        JsonNode value = condition.path("value");
        if (!condition.isObject() || condition.size() != 3
                || !field.isTextual() || field.textValue().length() > 200
                || !FIELD_PATH.matcher(field.textValue()).matches() || !operator.isTextual()) {
            throw new IllegalArgumentException("condition must contain a valid field, operator and value");
        }
        boolean valid = switch (operator.textValue()) {
            case "GT", "GTE", "LT", "LTE" -> value.isNumber();
            case "EQ", "NE" -> value.isNumber() || value.isTextual() || value.isBoolean() || value.isNull();
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException("condition has an unsupported operator or value type");
        }
        if (value.isNumber()) {
            var number = value.decimalValue();
            long integerDigits = (long) number.precision() - number.scale();
            if (integerDigits > 131_072 || number.scale() > 16_383) {
                throw new IllegalArgumentException("condition value exceeds PostgreSQL JSONB numeric bounds");
            }
        }
    }
}
