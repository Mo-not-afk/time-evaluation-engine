package com.example.timeeval;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import static com.example.timeeval.Engine.*;

/** Parses external expression trees without evaluating them. */
final class ExpressionParser {
    private ExpressionParser() {}
    static Expr parse(JsonNode n) {
        if (!n.isObject()) {
            throw new IllegalArgumentException("Expression must be an object");
        }
        int forms = (n.has("source") ? 1 : 0) + (n.has("ref") ? 1 : 0)
                + (n.has("literal") ? 1 : 0) + (n.has("op") ? 1 : 0);
        if (forms != 1) {
            throw new IllegalArgumentException("Expression must contain exactly one of source, ref, literal, or op");
        }
        Set<String> allowedFields = n.has("source") || n.has("ref")
                ? Set.of("source", "ref", "label")
                : n.has("literal") ? Set.of("literal", "label") : Set.of("op", "args", "label");
        rejectUnknownExpressionFields(n, allowedFields);
        if (n.has("label") && !n.get("label").isTextual()) {
            throw new IllegalArgumentException("Expression label must be text");
        }
        if (n.has("source")) {
            return new Source(requiredExpressionName(n.get("source"), "source"));
        }
        if (n.has("ref")) {
            return new Ref(requiredExpressionName(n.get("ref"), "ref"));
        }
        String label = n.has("label") ? n.get("label").asText() : null;
        if (n.has("literal")) {
            var value = n.get("literal");
            if (value.isBoolean()) {
                return new Literal(Type.BOOLEAN, value.asBoolean(), label);
            }
            if (value.isIntegralNumber() && value.canConvertToInt()) {
                if (value.intValue() < 0) {
                    throw new IllegalArgumentException("Duration literal must be non-negative");
                }
                return new Literal(Type.DURATION, value.intValue(), label);
            }
            throw new IllegalArgumentException(
                    "Literal must be boolean or a non-negative integer number of minutes");
        }
        if (n.has("op")) {
            var args = new ArrayList<Expr>();
            JsonNode opNode = n.get("op");
            if (opNode == null || !opNode.isTextual() || opNode.asText().isBlank()) {
                throw new IllegalArgumentException("Expression op must be text");
            }
            JsonNode argsNode = n.get("args");
            if (argsNode != null) {
                if (!argsNode.isArray()) {
                    throw new IllegalArgumentException("Expression args must be an array");
                }
                argsNode.forEach(arg -> args.add(parse(arg)));
            }
            return new Call(opNode.asText(), args, label);
        }
        throw new IllegalArgumentException("Expression requires source, ref, literal, or op");
    }

    private static void rejectUnknownExpressionFields(JsonNode node, Set<String> allowed) {
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!allowed.contains(field)) {
                throw new IllegalArgumentException("Unknown expression field: " + field);
            }
        }
    }

    private static String requiredExpressionName(JsonNode n, String field) {
        if (n == null || !n.isTextual() || n.asText().isBlank()) {
            throw new IllegalArgumentException("Expression " + field + " must be non-empty text");
        }
        return n.asText();
    }
}
