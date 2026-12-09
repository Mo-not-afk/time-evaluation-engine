package com.example.timeeval;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class Main {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build());
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build());
    private Main() { }

    public static void main(String[] args) {
        int exitCode = run(args, System.in, System.out, System.err, Path.of("."));
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(
            String[] args,
            InputStream input,
            PrintStream output,
            PrintStream error,
            Path workingDirectory) {
        try {
            Path base = workingDirectory.toAbsolutePath().normalize();
            if (args.length == 0) {
                List<ScenarioMenu.Scenario> scenarios = ScenarioMenu.load(base.resolve("config/scenarios.yaml"));
                ScenarioMenu.Scenario selected = ScenarioMenu.select(
                        scenarios, new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)), output);
                if (selected == null) {
                    return 0;
                }
                return runScenario(selected, base, output);
            }

            if (args.length == 2 && args[0].equals("--scenario")) {
                List<ScenarioMenu.Scenario> scenarios = ScenarioMenu.load(base.resolve("config/scenarios.yaml"));
                ScenarioMenu.Scenario selected = ScenarioMenu.findByName(scenarios, args[1]);
                return runScenario(selected, base, output);
            }

            if (args.length == 2) {
                evaluateFiles(resolve(base, Path.of(args[0])), resolve(base, Path.of(args[1])), output);
                return 0;
            }

            throw new IllegalArgumentException(
                    "Usage: java -jar time-evaluation-engine-1.0.0.jar [<config.yaml> <input.json> | --scenario \"<name>\"]");
        } catch (Exception e) {
            error.println("Error: " + (e.getMessage() == null
                    ? e.getClass().getSimpleName()
                    : e.getMessage()));
            return 2;
        }
    }

    private static int runScenario(ScenarioMenu.Scenario scenario, Path base, PrintStream output) throws Exception {
        output.println("Running scenario: " + scenario.name());
        List<Engine.Result> results = evaluateFiles(
                resolve(base, scenario.config()), resolve(base, scenario.input()), output);
        return ScenarioMenu.checkExpected(scenario, results, output);
    }

    private static Path resolve(Path base, Path path) {
        return (path.isAbsolute() ? path : base.resolve(path)).normalize();
    }

    private static List<Engine.Result> evaluateFiles(
            Path configFile, Path inputFile, PrintStream output) throws Exception {
        JsonNode config = readYaml(configFile);
        List<Engine.Wage> wages = readWages(config);
        Engine engine = new Engine(wages);
        JsonNode input = readJson(inputFile);
        List<Engine.Day> days = readDays(input);
        List<Engine.Result> results = engine.evaluate(days);
        var jsonOutput = JSON.createObjectNode();
        var array = jsonOutput.putArray("wages");
        for (var result : results) {
            var item = array.addObject();
            item.put("name", result.name());
            item.put("scope", result.scope().name());
            item.put("startDate", result.start().toString());
            item.put("endDate", result.end().toString());
            item.put("minutes", result.minutes());
            item.put("duration", String.format(
                    "%d:%02d", result.minutes() / 60, result.minutes() % 60));
            item.put("explanation", result.explanation());
        }
        output.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(jsonOutput));
        return results;
    }

    static JsonNode readYaml(Path file) throws java.io.IOException {
        return YAML.readTree(Files.readString(file));
    }

    static JsonNode readJson(Path file) throws java.io.IOException {
        return JSON.readTree(Files.readString(file));
    }

    static List<Engine.Wage> readWages(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Invalid YAML root: expected an object");
        }
        rejectUnknownFields(root, Set.of("wages"), "config");
        JsonNode rows = root.get("wages");
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            throw new IllegalArgumentException("Invalid field wages: expected a non-empty array");
        }
        var wages = new ArrayList<Engine.Wage>();
        for (JsonNode row : rows) {
            String prefix = "wages[" + wages.size() + "]";
            if (!row.isObject()) {
                throw new IllegalArgumentException("Invalid field " + prefix + ": expected an object");
            }
            rejectUnknownFields(row, Set.of("name", "scope", "expression"), prefix);
            String name = requiredText(row, "name", prefix);
            String scopeText = requiredText(row, "scope", prefix);
            Engine.Scope scope;
            try {
                scope = Engine.Scope.valueOf(scopeText);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "Invalid field " + prefix + ".scope: expected DAY, WEEK, or MONTH");
            }
            JsonNode expression = row.get("expression");
            if (expression == null || expression.isNull()) {
                throw new IllegalArgumentException("Invalid field " + prefix + ".expression: required");
            }
            try {
                wages.add(new Engine.Wage(name, scope, Engine.parse(expression)));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "Invalid expression for wage " + name + ": " + ex.getMessage(), ex);
            }
        }
        return List.copyOf(wages);
    }

    static List<Engine.Day> readDays(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Invalid JSON root: expected an object");
        }
        rejectUnknownFields(root, Set.of("days"), "input");
        JsonNode rows = root.get("days");
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            throw new IllegalArgumentException("Invalid field days: expected a non-empty array");
        }
        var days = new ArrayList<Engine.Day>();
        for (JsonNode row : rows) {
            String prefix = "days[" + days.size() + "]";
            if (!row.isObject()) {
                throw new IllegalArgumentException("Invalid field " + prefix + ": expected an object");
            }
            rejectUnknownFields(row, Set.of(
                    "date", "weekday", "attendance", "expectedDuration", "expectedWindow", "publicHoliday"), prefix);
            LocalDate date;
            try {
                date = LocalDate.parse(requiredText(row, "date", prefix));
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException("Invalid field " + prefix + ".date: expected YYYY-MM-DD");
            }
            String weekday = requiredText(row, "weekday", prefix);
            if (!date.getDayOfWeek().name().equalsIgnoreCase(weekday)) {
                throw new IllegalArgumentException(
                        "Invalid field " + prefix + ".weekday: does not match date " + date);
            }
            JsonNode attendanceNode = row.get("attendance");
            if (attendanceNode == null || !attendanceNode.isArray()) {
                throw new IllegalArgumentException(
                        "Invalid field " + prefix + ".attendance: expected an array");
            }
            var intervals = new ArrayList<IntervalSet.Interval>();
            int intervalIndex = 0;
            for (JsonNode interval : attendanceNode) {
                intervals.add(readInterval(
                        interval, prefix + ".attendance[" + intervalIndex++ + "]"));
            }
            JsonNode window = row.get("expectedWindow");
            if (window == null || !window.isObject()) {
                throw new IllegalArgumentException(
                        "Invalid field " + prefix + ".expectedWindow: expected an interval object");
            }
            IntervalSet.Interval expectedWindow = readInterval(window, prefix + ".expectedWindow");
            String durationText = requiredText(row, "expectedDuration", prefix);
            boolean holiday = requiredBoolean(row, "publicHoliday", prefix);
            days.add(new Engine.Day(
                    date,
                    new IntervalSet(intervals),
                    new IntervalSet(List.of(expectedWindow)),
                    parseDuration(durationText, prefix + ".expectedDuration"),
                    holiday));
        }
        return List.copyOf(days);
    }

    private static String requiredText(JsonNode node, String field, String prefix) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid field " + prefix + "." + field + ": required text");
        }
        return value.asText();
    }
    private static boolean requiredBoolean(JsonNode node, String field, String prefix) {
        JsonNode value = node.get(field);
        if (value == null || !value.isBoolean()) {
            throw new IllegalArgumentException(
                    "Invalid field " + prefix + "." + field + ": expected true or false");
        }
        return value.asBoolean();
    }
    private static int parseDuration(String text, String field) {
        try {
            Duration duration = Duration.parse(text);
            if (duration.isNegative()
                    || duration.getNano() != 0
                    || duration.getSeconds() % 60 != 0
                    || duration.toMinutes() > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(
                        "Invalid duration in " + field
                                + ": use non-negative whole minutes (for example PT7H30M)");
            }
            return Math.toIntExact(duration.toMinutes());
        } catch (DateTimeParseException | ArithmeticException ex) {
            throw new IllegalArgumentException(
                    "Invalid duration in " + field
                            + ": use ISO-8601 whole minutes (for example PT8H)");
        }
    }
    private static IntervalSet.Interval readInterval(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Invalid interval " + field + ": expected start and end");
        }
        rejectUnknownFields(node, Set.of("start", "end"), field);
        String start = requiredText(node, "start", field);
        String end = requiredText(node, "end", field);
        int startMinute = parseTime(start, field + ".start", false);
        int endMinute = parseTime(end, field + ".end", true);
        try {
            return new IntervalSet.Interval(startMinute, endMinute);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid interval " + field + ": " + ex.getMessage(), ex);
        }
    }

    private static int parseTime(String value, String field, boolean endpoint) {
        if (endpoint && value.equals("24:00")) {
            return 1440;
        }
        if (!value.matches("\\d{2}:\\d{2}")) {
            String endHint = endpoint ? " (24:00 is allowed as an end only)" : "";
            throw new IllegalArgumentException(
                    "Invalid field " + field + ": use HH:mm with minute precision" + endHint);
        }
        try {
            LocalTime time = LocalTime.parse(value);
            return time.getHour() * 60 + time.getMinute();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid field " + field + ": invalid time " + value, ex);
        }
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
