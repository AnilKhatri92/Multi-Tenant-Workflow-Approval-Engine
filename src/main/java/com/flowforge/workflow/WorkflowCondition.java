package com.flowforge.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

final class WorkflowCondition {
    private static final Pattern FIELD_PATH =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    private WorkflowCondition() {}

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
