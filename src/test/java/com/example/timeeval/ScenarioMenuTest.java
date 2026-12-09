package com.example.timeeval;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScenarioMenuTest {
    @TempDir Path tempDir;

    private static ScenarioMenu.Scenario scenario(String name) {
        return new ScenarioMenu.Scenario(name, Path.of("rules.yaml"), Path.of("week.json"), Map.of());
    }

    private static PrintStream utf8(ByteArrayOutputStream output) {
        return new PrintStream(output, true, StandardCharsets.UTF_8);
    }

    @Test void menuSelectsScenarioByNumber() throws Exception {
        var output = new ByteArrayOutputStream();
        var selected = ScenarioMenu.select(List.of(scenario("Example A"), scenario("Example B")),
                new java.io.BufferedReader(new java.io.StringReader("2\n")), utf8(output));

        assertEquals("Example B", selected.name());
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("2) Example B"));
    }

    @Test void invalidMenuInputCanBeRetriedUntilValidSelection() throws Exception {
        var output = new ByteArrayOutputStream();
        var selected = ScenarioMenu.select(List.of(scenario("Example A"), scenario("Example B")),
                new java.io.BufferedReader(new java.io.StringReader("abc\n0\n3\n1\n")), utf8(output));

        assertEquals("Example A", selected.name());
        assertEquals(3, output.toString(StandardCharsets.UTF_8).split("Invalid selection", -1).length - 1);
    }

    @Test void qQuitsMenu() throws Exception {
        assertNull(ScenarioMenu.select(List.of(scenario("Example A")),
                new java.io.BufferedReader(new java.io.StringReader("q\n")), utf8(new ByteArrayOutputStream())));
    }

    @Test void unknownScenarioNameIsRejected() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> ScenarioMenu.findByName(List.of(scenario("Example A")), "Missing"));
        assertTrue(error.getMessage().contains("Unknown scenario: Missing"));
    }

    @Test void expectedValuesCompareAgainstAggregatedResultMinutes() {
        var example = new ScenarioMenu.Scenario("Totals", Path.of("rules.yaml"), Path.of("week.json"),
                Map.of("attendance", 100));
        var results = List.of(
                new Engine.Result("attendance", Engine.Scope.DAY, LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 5), 60, ""),
                new Engine.Result("attendance", Engine.Scope.DAY, LocalDate.of(2026, 1, 6), LocalDate.of(2026, 1, 6), 40, ""));
        var output = new ByteArrayOutputStream();

        assertEquals(0, ScenarioMenu.checkExpected(example, results, utf8(output)));
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("OK - attendance: expected 100 minutes, actual 100 minutes"));
    }

    @Test void scenarioWithoutExpectedValuesDoesNotFail() {
        assertEquals(0, ScenarioMenu.checkExpected(scenario("No checks"), List.of(), utf8(new ByteArrayOutputStream())));
    }

    @Test void incorrectExpectedValueReturnsMismatchExitStatus() throws Exception {
        Path workspace = createScenarioWorkspace("attendance: 9999");
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = Main.run(new String[] {"--scenario", "Mismatch"},
                new ByteArrayInputStream(new byte[0]), utf8(output), utf8(error), workspace);

        assertEquals(1, exitCode);
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("MISMATCH - attendance"));
    }

    @Test void directExecutionRejectsUnknownScenarioName() {
        var error = new ByteArrayOutputStream();

        int exitCode = Main.run(new String[] {"--scenario", "Missing"}, new ByteArrayInputStream(new byte[0]),
                utf8(new ByteArrayOutputStream()), utf8(error), Path.of("."));

        assertEquals(2, exitCode);
        assertTrue(error.toString(StandardCharsets.UTF_8).contains("Unknown scenario: Missing"));
    }

    @Test void existingTwoFileCliStillPrintsTheWageJson() throws Exception {
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = Main.run(new String[] {"config/all-scenarios.yaml", "examples/input-week.json"},
                new ByteArrayInputStream(new byte[0]), utf8(output), utf8(error), Path.of("."));

        assertEquals(0, exitCode, error.toString(StandardCharsets.UTF_8));
        assertTrue(output.toString(StandardCharsets.UTF_8).startsWith("{"));
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("\"wages\""));
        assertFalse(output.toString(StandardCharsets.UTF_8).contains("Running scenario:"));
    }

    private Path createScenarioWorkspace(String expectedYaml) throws Exception {
        Files.createDirectories(tempDir.resolve("config"));
        Files.createDirectories(tempDir.resolve("examples"));
        Files.copy(Path.of("config/all-scenarios.yaml"), tempDir.resolve("config/all-scenarios.yaml"));
        Files.copy(Path.of("examples/input-week.json"), tempDir.resolve("examples/input-week.json"));
        Files.writeString(tempDir.resolve("config/scenarios.yaml"), """
                scenarios:
                  - name: Mismatch
                    config: config/all-scenarios.yaml
                    input: examples/input-week.json
                    expected:
                      %s
                """.formatted(expectedYaml));
        return tempDir;
    }
}
