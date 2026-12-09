package com.example.timeeval;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Loads named runnable scenarios and their optional expected wage totals. */
final class ScenarioMenu {
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build());

    record Scenario(String name, Path config, Path input, Map<String, Integer> expected) { }

    private ScenarioMenu() { }

    static List<Scenario> load(Path file) throws IOException {
        JsonNode root = readYaml(file);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Invalid scenario menu: expected an object");
        }
        rejectUnknownFields(root, Set.of("scenarios"), "scenario menu");
        JsonNode rows = root == null ? null : root.get("scenarios");
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            throw new IllegalArgumentException("Invalid scenario menu: expected a non-empty scenarios array");
        }

        List<Scenario> scenarios = new ArrayList<>();
        Map<String, Boolean> names = new LinkedHashMap<>();
        for (int index = 0; index < rows.size(); index++) {
            JsonNode row = rows.get(index);
            String prefix = "scenarios[" + index + "]";
            if (!row.isObject()) throw new IllegalArgumentException("Invalid field " + prefix + ": expected an object");
            rejectUnknownFields(row, Set.of("name", "config", "input", "expected"), prefix);
            String name = requiredText(row, "name", prefix);
            if (names.putIfAbsent(name, true) != null) {
                throw new IllegalArgumentException("Duplicate scenario name: " + name);
            }
            Path config = Path.of(requiredText(row, "config", prefix));
            Path input = Path.of(requiredText(row, "input", prefix));
            scenarios.add(new Scenario(name, config, input, readExpected(row.get("expected"), prefix + ".expected")));
        }
        return List.copyOf(scenarios);
    }

    static JsonNode readYaml(Path file) throws IOException {
        return YAML.readTree(Files.readString(file));
    }

    static Scenario select(List<Scenario> scenarios, BufferedReader input, PrintStream output) throws IOException {
        output.println("Available scenarios:");
        for (int index = 0; index < scenarios.size(); index++) {
            output.printf("%d) %s%n", index + 1, scenarios.get(index).name());
        }

        while (true) {
            output.print("Select a scenario by number (q to quit): ");
            output.flush();
            String line = input.readLine();
            if (line == null || line.trim().equalsIgnoreCase("q")) return null;
            try {
                int selection = Integer.parseInt(line.trim());
                if (selection >= 1 && selection <= scenarios.size()) return scenarios.get(selection - 1);
            } catch (NumberFormatException ignored) {
                // Invalid input is reported below, then the prompt is repeated.
            }
            output.println("Invalid selection. Enter a number from 1 to " + scenarios.size() + ", or q to quit.");
        }
    }

    static Scenario findByName(List<Scenario> scenarios, String name) {
        return scenarios.stream()
                .filter(scenario -> scenario.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown scenario: " + name));
    }

    static int checkExpected(Scenario scenario, List<Engine.Result> results, PrintStream output) {
        if (scenario.expected().isEmpty()) {
            output.println("No expected-value checks configured.");
            return 0;
        }

        Map<String, Long> actualByName = new LinkedHashMap<>();
        for (Engine.Result result : results) {
            actualByName.merge(result.name(), (long) result.minutes(), Long::sum);
        }

        int exitCode = 0;
        for (var expected : scenario.expected().entrySet()) {
            Long actual = actualByName.get(expected.getKey());
            if (actual != null && actual.longValue() == expected.getValue().longValue()) {
                output.printf("OK - %s: expected %d minutes, actual %d minutes%n",
                        expected.getKey(), expected.getValue(), actual);
            } else {
                output.printf("MISMATCH - %s: expected %d minutes, actual %s%n",
                        expected.getKey(), expected.getValue(), actual == null ? "missing" : actual + " minutes");
                exitCode = 1;
            }
        }
        return exitCode;
    }

    private static String requiredText(JsonNode node, String field, String prefix) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Invalid field " + prefix + "." + field + ": required text");
        }
        return value.asText();
    }

    private static Map<String, Integer> readExpected(JsonNode node, String field) {
        if (node == null || node.isNull()) return Map.of();
        if (!node.isObject()) throw new IllegalArgumentException("Invalid field " + field + ": expected an object of minute values");

        Map<String, Integer> expected = new LinkedHashMap<>();
        var fields = node.properties().iterator();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode value = entry.getValue();
            if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
                throw new IllegalArgumentException("Invalid field " + field + "." + entry.getKey() + ": expected non-negative whole minutes");
            }
            expected.put(entry.getKey(), value.intValue());
        }
        return Collections.unmodifiableMap(expected);
    }

    private static void rejectUnknownFields(JsonNode node, Set<String> allowed, String prefix) {
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!allowed.contains(field)) {
                throw new IllegalArgumentException("Unknown field " + prefix + "." + field);
            }
        }
    }
}
