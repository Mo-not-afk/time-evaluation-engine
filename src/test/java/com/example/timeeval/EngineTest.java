package com.example.timeeval;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EngineTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int HOUR = 60;
    @TempDir Path tempDir;

    private static IntervalSet set(int... pairs) {
        var intervals = new ArrayList<IntervalSet.Interval>();
        for (int i=0; i<pairs.length; i+=2) intervals.add(new IntervalSet.Interval(pairs[i],pairs[i+1]));
        return new IntervalSet(intervals);
    }
    private static Engine.Source source(String name) { return new Engine.Source(name); }
    private static Engine.Literal minutes(int value) { return new Engine.Literal(Engine.Type.DURATION,value); }
    private static Engine.Day day(LocalDate date,int minutes,int expected,boolean holiday,int[] window) {
        return new Engine.Day(date,minutes==0?IntervalSet.empty():set(0,minutes),set(window[0],window[1]),expected,holiday);
    }
    private static List<Engine.Day> dates(LocalDate start,int count,int attendanceMinutes) {
        var result=new ArrayList<Engine.Day>();
        for(int i=0;i<count;i++)result.add(day(start.plusDays(i),attendanceMinutes,480,false,new int[]{540,1020}));
        return result;
    }
    private static Engine.Wage attendanceWage() {
        return new Engine.Wage("attendance",Engine.Scope.DAY,new Engine.Call("duration",List.of(source("attendance"))));
    }
    private static Engine.Expr dailyOvertimeExpr(List<Engine.Expr> weekdayArgs) {
        Engine.Expr eligible=new Engine.Call("weekday",weekdayArgs);
        Engine.Expr excess=new Engine.Call("max",List.of(new Engine.Call("subtract",List.of(new Engine.Ref("attendance"),source("expectedDuration"))),minutes(0)));
        return new Engine.Call("when",List.of(eligible,excess));
    }
    private static Engine.Wage dailyOvertime() {
        return new Engine.Wage("daily_overtime",Engine.Scope.DAY,dailyOvertimeExpr(List.of()));
    }
    private static Engine.Wage weeklyGross(int threshold) {
        Engine.Expr total=new Engine.Call("sum",List.of(new Engine.Call("duration",List.of(source("attendance")))));
        return new Engine.Wage("weekly_gross",Engine.Scope.WEEK,new Engine.Call("max",List.of(new Engine.Call("subtract",List.of(total,minutes(threshold))),minutes(0))));
    }
    private static Engine.Wage weeklyAccounted() {
        return new Engine.Wage("daily_accounted",Engine.Scope.WEEK,new Engine.Call("sum",List.of(new Engine.Ref("daily_overtime"))));
    }
    private static Engine.Wage weeklyRemaining() {
        return new Engine.Wage("weekly_remaining",Engine.Scope.WEEK,new Engine.Call("max",List.of(new Engine.Call("subtract",List.of(new Engine.Ref("weekly_gross"),new Engine.Ref("daily_accounted"))),minutes(0))));
    }
    private static int value(List<Engine.Result> results,String name) {
        return results.stream().filter(r->r.name().equals(name)).mapToInt(Engine.Result::minutes).sum();
    }

    @Test void intervalSingleAndEmptySet() {
        assertEquals(75,set(30,105).duration());
        assertEquals(0,IntervalSet.empty().duration());
        assertEquals(90,set(0,30,60,120).duration());
    }
    @Test void adjacentAndOverlappingIntervalsNormalize() {
        assertEquals(set(0,90),set(0,60,60,90));
        assertEquals(set(0,90),set(0,60,60,90,30,80));
        assertEquals(90,set(0,60,60,90,30,80).duration());
    }
    @Test void intersectionDifferenceAndBoundaries() {
        assertEquals(set(0,30),set(0,10).union(set(10,30)));
        assertEquals(IntervalSet.empty(),set(0,10).intersect(set(10,20)));
        assertEquals(set(10,20),set(0,30).intersect(set(10,20)));
        assertEquals(set(0,10,20,30),set(0,30).minus(set(10,20)));
        assertEquals(set(10,30),set(10,30).minus(set(0,10)));
        assertEquals(set(0,10),set(0,10).minus(set(10,20)));
    }
    @Test void fullDayIntervalIsValid() {
        assertEquals(1440,new IntervalSet.Interval(0,1440).end());
        assertEquals(1440,set(0,1440).duration());
    }
    @Test void invalidIntervalsAreRejected() {
        assertThrows(IllegalArgumentException.class,()->new IntervalSet.Interval(10,10));
        assertThrows(IllegalArgumentException.class,()->new IntervalSet.Interval(-1,5));
        assertThrows(IllegalArgumentException.class,()->new IntervalSet.Interval(0,1441));
    }

    @Test void intervalOperationsMatchMinuteArrayOracle() {
        var random = new Random(0x5EEDC0DEL);
        for (int testCase = 0; testCase < 250; testCase++) {
            var leftIntervals = randomIntervals(random);
            var rightIntervals = randomIntervals(random);
            var left = new IntervalSet(leftIntervals);
            var right = new IntervalSet(rightIntervals);
            var leftMinutes = toMinuteArray(leftIntervals);
            var rightMinutes = toMinuteArray(rightIntervals);

            assertMatchesOracle("union", testCase,
                    leftMinutes, rightMinutes, left.union(right), (a, b) -> a || b);
            assertMatchesOracle("intersection", testCase,
                    leftMinutes, rightMinutes, left.intersect(right), (a, b) -> a && b);
            assertMatchesOracle("subtraction", testCase,
                    leftMinutes, rightMinutes, left.minus(right), (a, b) -> a && !b);
        }
    }

    private static List<IntervalSet.Interval> randomIntervals(Random random) {
        var intervals = new ArrayList<IntervalSet.Interval>();
        int count = random.nextInt(12);
        for (int i = 0; i < count; i++) {
            int start = random.nextInt(1440);
            int end = start + 1 + random.nextInt(1440 - start);
            intervals.add(new IntervalSet.Interval(start, end));
        }
        return intervals;
    }

    private static boolean[] toMinuteArray(List<IntervalSet.Interval> intervals) {
        var minutes = new boolean[1440];
        for (var interval : intervals) {
            for (int minute = interval.start(); minute < interval.end(); minute++) {
                minutes[minute] = true;
            }
        }
        return minutes;
    }

    private static void assertMatchesOracle(
            String operation,
            int testCase,
            boolean[] left,
            boolean[] right,
            IntervalSet actual,
            java.util.function.BiPredicate<Boolean, Boolean> combine) {
        var actualMinutes = toMinuteArray(actual.intervals());
        for (int minute = 0; minute < 1440; minute++) {
            boolean expected = combine.test(left[minute], right[minute]);
            assertEquals(expected, actualMinutes[minute],
                    operation + " mismatch in case " + testCase + " at minute " + minute);
        }
    }

    @Test void attendanceWageExcludesGaps() {
        var d=new Engine.Day(LocalDate.of(2026,1,5),set(480,600,660,720),IntervalSet.empty(),480,false);
        assertEquals(180,new Engine(List.of(attendanceWage())).evaluate(List.of(d)).getFirst().minutes());
    }
    @Test void durationConvertsTimeSetsAndRejectsDurationInput() {
        var valid=new Engine.Wage("minutes",Engine.Scope.DAY,new Engine.Call("duration",List.of(source("attendance"))));
        var d=day(LocalDate.of(2026,1,5),90,480,false,new int[]{0,1440});
        assertEquals(90,new Engine(List.of(valid)).evaluate(List.of(d)).getFirst().minutes());
        var invalid=new Engine.Wage("bad",Engine.Scope.DAY,new Engine.Call("duration",List.of(source("expectedDuration"))));
        assertTrue(assertThrows(IllegalArgumentException.class,()->new Engine(List.of(invalid))).getMessage().contains("TIME_SET"));
    }
    @ParameterizedTest @CsvSource({"420,0","480,0","540,60"})
    void dailyOvertimeClampsBelowAtAndAboveThreshold(int worked,int expected) {
        var d=day(LocalDate.of(2026,1,5),worked,480,false,new int[]{0,1440});
        assertEquals(expected,value(new Engine(List.of(attendanceWage(),dailyOvertime())).evaluate(List.of(d)),"daily_overtime"));
    }
    @Test void outsideWindowUsesSetDifference() {
        var d=new Engine.Day(LocalDate.of(2026,1,5),set(480,600,960,1140),set(540,1020),480,false);
        var outside=new Engine.Wage("outside",Engine.Scope.DAY,new Engine.Call("duration",List.of(new Engine.Call("minus",List.of(source("attendance"),source("expectedWindow"))))));
        assertEquals(180,new Engine(List.of(outside)).evaluate(List.of(d)).getFirst().minutes());
    }
    @Test void sundayWorkAndWeekdayHolidayAreNamed() {
        var sunday=day(LocalDate.of(2026,1,4),120,0,false,new int[]{0,1440});
        var holiday=day(LocalDate.of(2026,1,5),120,0,true,new int[]{0,1440});
        var isSunday=new Engine.Call("weekday",List.of(minutes(7)));
        var sundayWage=new Engine.Wage("sunday",Engine.Scope.DAY,new Engine.Call("when",List.of(isSunday,new Engine.Ref("attendance"))));
        var holidayWage=new Engine.Wage("holiday",Engine.Scope.DAY,new Engine.Call("when",List.of(source("publicHoliday"),new Engine.Ref("attendance"))));
        var engine=new Engine(List.of(attendanceWage(),sundayWage,holidayWage));
        var sundayResults=engine.evaluate(List.of(sunday)); var holidayResults=engine.evaluate(List.of(holiday));
        assertEquals(120,value(sundayResults,"sunday")); assertEquals(0,value(sundayResults,"holiday"));
        assertEquals(0,value(holidayResults,"sunday")); assertEquals(120,value(holidayResults,"holiday"));
    }
    @Test void publicHolidayOnSundayOnlyProducesHolidayWage() {
        var day=day(LocalDate.of(2026,1,4),120,0,true,new int[]{0,1440});
        var sunday=new Engine.Wage("sunday",Engine.Scope.DAY,new Engine.Call("when",List.of(new Engine.Call("all",List.of(new Engine.Call("weekday",List.of(minutes(7))),new Engine.Call("not",List.of(source("publicHoliday"))))),new Engine.Ref("attendance"))));
        var holiday=new Engine.Wage("holiday",Engine.Scope.DAY,new Engine.Call("when",List.of(source("publicHoliday"),new Engine.Ref("attendance"))));
        var results=new Engine(List.of(attendanceWage(),sunday,holiday)).evaluate(List.of(day));
        assertEquals(0,value(results,"sunday")); assertEquals(120,value(results,"holiday"));
    }

    @Test void nestedAggregationIsRejectedWithActionableMessage() {
        var nested = new Engine.Call("sum", List.of(
                new Engine.Call("sum", List.of(
                        new Engine.Call("duration", List.of(source("attendance")))))));
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Engine(List.of(new Engine.Wage("nested", Engine.Scope.WEEK, nested))));

        assertTrue(error.getMessage().contains("nested sum aggregation"));
        assertTrue(error.getMessage().contains("aggregate day-level values once"));

        var parsedRules = assertDoesNotThrow(() -> Main.readWages(new ObjectMapper(new YAMLFactory()).readTree("""
                wages:
                  - name: nested
                    scope: WEEK
                    expression: { op: sum, args: [{ op: sum, args: [{ op: duration, args: [{ source: attendance }] }] }] }
                """)));
        var parsedError = assertThrows(IllegalArgumentException.class, () -> new Engine(parsedRules));
        assertTrue(parsedError.getMessage().contains("wage nested"));
    }

    @Test void callArgumentsAreDefensivelyCopiedAndNullWagesUseValidationError() {
        var mutableArguments = new ArrayList<Engine.Expr>();
        mutableArguments.add(minutes(1));
        var call = new Engine.Call("sum", mutableArguments);
        mutableArguments.add(minutes(2));
        assertEquals(1, call.args().size());
        assertThrows(UnsupportedOperationException.class, () -> call.args().add(minutes(3)));

        var wagesWithNull = new ArrayList<Engine.Wage>();
        wagesWithNull.add(null);
        var error = assertThrows(IllegalArgumentException.class, () -> new Engine(wagesWithNull));
        assertTrue(error.getMessage().contains("entries cannot be null"));
    }

    @Test void durationLiteralsAndArithmeticRejectNegativeAndOverflowButAllowClamping() throws Exception {
        var negativeLiteral = assertThrows(IllegalArgumentException.class,
                () -> Engine.parse(JSON.readTree("{\"literal\":-1}")));
        assertTrue(negativeLiteral.getMessage().contains("non-negative"));

        var zero = new Engine(List.of(new Engine.Wage("zero", Engine.Scope.DAY, minutes(0))));
        assertEquals(0, zero.evaluate(List.of(day(LocalDate.of(2026, 1, 5), 0, 0, false,
                new int[]{0, 1440})) ).getFirst().minutes());

        var maximum = new Engine(List.of(
                new Engine.Wage("maximum", Engine.Scope.DAY, minutes(Integer.MAX_VALUE))));
        assertEquals(Integer.MAX_VALUE, maximum.evaluate(List.of(day(LocalDate.of(2026, 1, 5),
                0, 0, false, new int[]{0, 1440})) ).getFirst().minutes());
        JsonNode maxExpectedDuration = JSON.readTree("""
                {"days":[{"date":"2026-01-05","weekday":"MONDAY","attendance":[],
                "expectedDuration":"PT2147483647M","expectedWindow":{"start":"00:00","end":"24:00"},
                "publicHoliday":false}]}
                """);
        assertEquals(Integer.MAX_VALUE, Main.readDays(maxExpectedDuration).getFirst().expectedMinutes());

        var addition = new Engine.Call("add", List.of(minutes(Integer.MAX_VALUE), minutes(1)));
        var additionError = assertThrows(IllegalArgumentException.class,
                () -> new Engine(List.of(new Engine.Wage("add_overflow", Engine.Scope.DAY, addition)))
                        .evaluate(List.of(day(LocalDate.of(2026, 1, 5), 0, 0, false, new int[]{0, 1440}))));
        assertTrue(additionError.getMessage().contains("duration addition"));

        var negativeIntermediate = new Engine.Call("subtract", List.of(minutes(0), minutes(Integer.MAX_VALUE)));
        var subtraction = new Engine.Call("subtract", List.of(minutes(Integer.MAX_VALUE), negativeIntermediate));
        var subtractionError = assertThrows(IllegalArgumentException.class,
                () -> new Engine(List.of(new Engine.Wage("subtract_overflow", Engine.Scope.DAY, subtraction)))
                        .evaluate(List.of(day(LocalDate.of(2026, 1, 5), 0, 0, false, new int[]{0, 1440}))));
        assertTrue(subtractionError.getMessage().contains("duration subtraction"));

        var weeklySum = new Engine.Call("sum", List.of(minutes(Integer.MAX_VALUE)));
        var aggregationError = assertThrows(IllegalArgumentException.class,
                () -> new Engine(List.of(new Engine.Wage("sum_overflow", Engine.Scope.WEEK, weeklySum)))
                        .evaluate(dates(LocalDate.of(2026, 1, 5), 7, 0)));
        assertTrue(aggregationError.getMessage().contains("duration aggregation"));

        var clamped = new Engine.Call("max", List.of(
                new Engine.Call("subtract", List.of(minutes(60), minutes(90))), minutes(0)));
        assertEquals(0, new Engine(List.of(new Engine.Wage("clamped", Engine.Scope.DAY, clamped)))
                .evaluate(List.of(day(LocalDate.of(2026, 1, 5), 0, 0, false, new int[]{0, 1440})))
                .getFirst().minutes());

        var negativeResult = new Engine.Call("subtract", List.of(minutes(60), minutes(90)));
        var negativeResultError = assertThrows(IllegalArgumentException.class,
                () -> new Engine(List.of(new Engine.Wage("negative_result", Engine.Scope.DAY, negativeResult)))
                        .evaluate(List.of(day(LocalDate.of(2026, 1, 5), 0, 0, false, new int[]{0, 1440}))));
        assertTrue(negativeResultError.getMessage().contains("Negative wage result"));
    }

    @ParameterizedTest @CsvSource({"42,240,120,0","46,120,360,240"})
    void weeklyReconciliationExamples(int totalHours,int daily,int gross,int remaining) {
        int[] hours=totalHours==42?new int[]{10,10,8,8,6,0,0}:new int[]{9,9,8,8,8,4,0};
        var days=new ArrayList<Engine.Day>(); LocalDate start=LocalDate.of(2026,11,2);
        for(int i=0;i<7;i++)days.add(day(start.plusDays(i),hours[i]*HOUR,480,false,new int[]{0,1440}));
        var results=new Engine(List.of(attendanceWage(),dailyOvertime(),weeklyGross(2400),weeklyAccounted(),weeklyRemaining())).evaluate(days);
        assertEquals(daily,value(results,"daily_overtime")); assertEquals(gross,value(results,"weekly_gross"));
        assertEquals(daily,value(results,"daily_accounted")); assertEquals(remaining,value(results,"weekly_remaining"));
        var grossRow=results.stream().filter(r->r.name().equals("weekly_gross")).findFirst().orElseThrow();
        assertTrue(grossRow.explanation().contains((totalHours*HOUR)+" minutes"));
        assertTrue(grossRow.explanation().contains("2400 minutes"));
        var remainingRow=results.stream().filter(r->r.name().equals("weekly_remaining")).findFirst().orElseThrow();
        assertTrue(remainingRow.explanation().contains("weekly_gross="+gross+" minutes"));
        assertTrue(remainingRow.explanation().contains("daily_accounted="+daily+" minutes"));
    }
    @Test void weekCrossingMonthBoundaryIsEvaluatedCompletely() {
        var days=dates(LocalDate.of(2026,1,26),7,8*HOUR);
        var results=new Engine(List.of(weeklyGross(40*HOUR))).evaluate(days);
        assertEquals(16*HOUR,value(results,"weekly_gross"));
        assertEquals(LocalDate.of(2026,1,26),results.getFirst().start());
        assertEquals(LocalDate.of(2026,2,1),results.getFirst().end());
    }
    @Test void incompleteWeekWithoutAnyCompleteWeekIsRejected() {
        var partial=dates(LocalDate.of(2026,1,6),3,HOUR);
        assertTrue(assertThrows(IllegalArgumentException.class,()->new Engine(List.of(weeklyGross(2400))).evaluate(partial)).getMessage().contains("no complete WEEK period"));
    }
    @Test void monthAggregatesIndependentlyAndSkipsIncompleteEdges() {
        var days=dates(LocalDate.of(2025,12,30),34,HOUR);
        var month=new Engine.Wage("monthly",Engine.Scope.MONTH,new Engine.Call("sum",List.of(new Engine.Ref("attendance"))));
        var results=new Engine(List.of(attendanceWage(),month)).evaluate(days);
        var monthlyResults=results.stream().filter(r->r.name().equals("monthly")).toList();
        assertEquals(1,monthlyResults.size());
        assertEquals(31*HOUR,monthlyResults.getFirst().minutes());
        assertEquals(LocalDate.of(2026,1,1),monthlyResults.getFirst().start());
        assertEquals(LocalDate.of(2026,1,31),monthlyResults.getFirst().end());
    }

    @Test void monthlyAggregationIsValidThroughYamlRules() throws Exception {
        String yaml = """
                wages:
                  - name: monthly_attendance
                    scope: MONTH
                    expression: { op: sum, args: [{ op: duration, args: [{ source: attendance }] }] }
                """;
        var rules = Main.readWages(new ObjectMapper(new YAMLFactory()).readTree(yaml));
        var days = dates(LocalDate.of(2026, 1, 1), 31, 60);

        assertEquals(31 * 60, value(new Engine(rules).evaluate(days), "monthly_attendance"));
    }
    @Test void weekAndMonthWagesCanShareAnInputRange() {
        var days=dates(LocalDate.of(2026,1,1),32,HOUR);
        var week=new Engine.Wage("week",Engine.Scope.WEEK,new Engine.Call("sum",List.of(new Engine.Call("duration",List.of(source("attendance"))))));
        var month=new Engine.Wage("month",Engine.Scope.MONTH,new Engine.Call("sum",List.of(new Engine.Call("duration",List.of(source("attendance"))))));
        var results=new Engine(List.of(week,month)).evaluate(days);
        assertEquals(4,results.stream().filter(r->r.name().equals("week")).count());
        assertEquals(31*HOUR,value(results,"month"));
        assertEquals(4*7*HOUR,value(results,"week"));
    }
    @Test void monthlyWageCannotSilentlyReferenceWeeklyWage() {
        var week=new Engine.Wage("week",Engine.Scope.WEEK,new Engine.Call("sum",List.of(new Engine.Call("duration",List.of(source("attendance"))))));
        var month=new Engine.Wage("month",Engine.Scope.MONTH,new Engine.Ref("week"));
        var ex=assertThrows(IllegalArgumentException.class,()->new Engine(List.of(week,month)));
        assertTrue(ex.getMessage().contains("Ambiguous aggregation scope"));
    }

    @Test void narrowerWageCannotReferenceBroaderScope() {
        var monthly = new Engine.Wage("monthly", Engine.Scope.MONTH,
                new Engine.Call("sum", List.of(new Engine.Call("duration", List.of(source("attendance"))))));
        var weekly = new Engine.Wage("weekly", Engine.Scope.WEEK, new Engine.Ref("monthly"));

        var error = assertThrows(IllegalArgumentException.class, () -> new Engine(List.of(monthly, weekly)));
        assertTrue(error.getMessage().contains("Invalid aggregation scope"));
        assertTrue(error.getMessage().contains("weekly"));
    }
    @Test void thresholdsAndWeekdaysAreConfigurableThroughYaml() throws Exception {
        var saturday=day(LocalDate.of(2026,1,3),9*HOUR,8*HOUR,false,new int[]{0,1440});
        String dailyYaml="""
                wages:
                  - name: attendance
                    scope: DAY
                    expression: { op: duration, args: [{ source: attendance }] }
                  - name: custom_daily
                    scope: DAY
                    expression:
                      op: when
                      args:
                        - op: weekday
                          args: [{ literal: 6 }]
                        - op: max
                          args:
                            - op: subtract
                              args: [{ ref: attendance }, { source: expectedDuration }]
                            - literal: 0
                """;
        var dailyRules=Main.readWages(new ObjectMapper(new YAMLFactory()).readTree(dailyYaml));
        assertEquals(60,value(new Engine(dailyRules).evaluate(List.of(saturday)),"custom_daily"));
        var sunday=day(LocalDate.of(2026,1,4),9*HOUR,8*HOUR,false,new int[]{0,1440});
        assertEquals(0,value(new Engine(dailyRules).evaluate(List.of(sunday)),"custom_daily"));
        var reducedExpected=day(LocalDate.of(2026,1,3),8*HOUR,450,false,new int[]{0,1440});
        assertEquals(30,value(new Engine(dailyRules).evaluate(List.of(reducedExpected)),"custom_daily"));
        var days=new ArrayList<Engine.Day>();
        for(int i=0;i<7;i++)days.add(day(LocalDate.of(2026,1,5).plusDays(i),i<6?334:336,480,false,new int[]{0,1440}));
        String weeklyYaml="""
                wages:
                  - name: weekly_gross
                    scope: WEEK
                    expression:
                      op: max
                      args:
                        - op: subtract
                          args:
                            - op: sum
                              args: [{ op: duration, args: [{ source: attendance }] }]
                            - literal: 2280
                        - literal: 0
                """;
        var weeklyRules=Main.readWages(new ObjectMapper(new YAMLFactory()).readTree(weeklyYaml));
        assertEquals(60,value(new Engine(weeklyRules).evaluate(days),"weekly_gross"));
    }
    @Test void expectedWindowIsInputConfigurable() {
        var d=new Engine.Day(LocalDate.of(2026,1,5),set(480,1080),set(540,1020),480,false);
        var outside=new Engine.Wage("outside",Engine.Scope.DAY,new Engine.Call("duration",List.of(new Engine.Call("minus",List.of(source("attendance"),source("expectedWindow"))))));
        assertEquals(120,new Engine(List.of(outside)).evaluate(List.of(d)).getFirst().minutes());
        var changed=new Engine.Day(d.date(),d.attendance(),set(480,1080),480,false);
        assertEquals(0,new Engine(List.of(outside)).evaluate(List.of(changed)).getFirst().minutes());
    }

    @Test void rejectsInvalidConditionalTypesBeforeEvaluation() {
        var timeSetWhen=new Engine.Call("when",List.of(new Engine.Call("weekday",List.of()),source("attendance")));
        assertThrows(IllegalArgumentException.class,()->new Engine(List.of(new Engine.Wage("bad",Engine.Scope.DAY,new Engine.Call("duration",List.of(timeSetWhen))))));
        var booleanWhen=new Engine.Call("when",List.of(new Engine.Call("weekday",List.of()),new Engine.Call("not",List.of(source("publicHoliday")))));
        assertThrows(IllegalArgumentException.class,()->new Engine(List.of(new Engine.Wage("bad",Engine.Scope.DAY,new Engine.Call("when",List.of(booleanWhen,minutes(5)))))));
    }
    @ParameterizedTest
    @CsvSource({"WEEK,publicHoliday", "WEEK,weekday", "MONTH,publicHoliday", "MONTH,weekday"})
    void periodWageRejectsBareDateDependentSources(String scopeName, String sourceName) {
        var totalAttendance = new Engine.Call("sum", List.of(
                new Engine.Call("duration", List.of(source("attendance")))));
        var expression = new Engine.Call("when", List.of(source(sourceName), totalAttendance));
        var wage = new Engine.Wage(
                "period_attendance", Engine.Scope.valueOf(scopeName), expression);

        var exception = assertThrows(
                IllegalArgumentException.class, () -> new Engine(List.of(wage)));

        assertTrue(exception.getMessage().contains("must wrap date-dependent values in sum"));
    }

    @Test void caseUsesFirstMatchingBranchAndOtherwiseDefault() {
        var firstCondition=source("publicHoliday");
        var sundayCondition=new Engine.Call("weekday",List.of(minutes(7)));
        var expression=new Engine.Call("case",List.of(firstCondition,minutes(111),sundayCondition,minutes(222),minutes(0)));
        var wage=new Engine.Wage("case_result",Engine.Scope.DAY,expression);
        var engine=new Engine(List.of(wage));

        assertEquals(111,engine.evaluate(List.of(day(LocalDate.of(2026,1,4),0,0,true,new int[]{0,1440}))).getFirst().minutes());
        assertEquals(222,engine.evaluate(List.of(day(LocalDate.of(2026,1,4),0,0,false,new int[]{0,1440}))).getFirst().minutes());
        assertEquals(0,engine.evaluate(List.of(day(LocalDate.of(2026,1,5),0,0,false,new int[]{0,1440}))).getFirst().minutes());
    }
    @Test void validatesReferencesDuplicatesCyclesAndScopes() {
        assertThrows(IllegalArgumentException.class,()->new Engine(List.of(new Engine.Wage("a",Engine.Scope.DAY,new Engine.Ref("missing")))));
        var a=new Engine.Wage("a",Engine.Scope.DAY,minutes(0)); assertThrows(IllegalArgumentException.class,()->new Engine(List.of(a,a)));
        assertThrows(IllegalArgumentException.class,()->new Engine(List.of(new Engine.Wage("a",Engine.Scope.DAY,new Engine.Ref("b")),new Engine.Wage("b",Engine.Scope.DAY,new Engine.Ref("a")))));
        assertThrows(IllegalArgumentException.class,()->new Engine(List.of(new Engine.Wage("bad",Engine.Scope.DAY,source("weekday")))));
        assertThrows(IllegalArgumentException.class,()->new Engine(List.of(new Engine.Wage("bad",Engine.Scope.DAY,new Engine.Call("weekday",List.of(minutes(8)))))));
    }
    @Test void invalidInputAndYamlConfigurationHaveFieldSpecificErrors() throws Exception {
        JsonNode missingDays=JSON.readTree("{}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(missingDays)).getMessage().contains("days"));
        JsonNode missingWages=JSON.readTree("{}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readWages(missingWages)).getMessage().contains("wages"));
        JsonNode missingExpression = new ObjectMapper(new YAMLFactory()).readTree("wages: [{name: attendance, scope: DAY}]");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Main.readWages(missingExpression))
                .getMessage().contains("wages[0].expression"));
        JsonNode wrongYamlRoot=JSON.readTree("[]");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readWages(wrongYamlRoot)).getMessage().contains("YAML root"));
        JsonNode wrongDaysType=JSON.readTree("{\"days\":{}} ");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(wrongDaysType)).getMessage().contains("days"));
        JsonNode badDate=JSON.readTree("{\"days\":[{\"date\":\"not-a-date\"}]}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(badDate)).getMessage().contains(".date"));
        JsonNode badWeekday=JSON.readTree("{\"days\":[{\"date\":\"2026-01-05\",\"weekday\":\"SUNDAY\",\"attendance\":[],\"expectedDuration\":\"PT8H\",\"expectedWindow\":{\"start\":\"09:00\",\"end\":\"17:00\"},\"publicHoliday\":false}]}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(badWeekday)).getMessage().contains("weekday"));
        JsonNode missingDate = JSON.readTree("{\"days\":[{\"weekday\":\"MONDAY\",\"attendance\":[],\"expectedDuration\":\"PT8H\",\"expectedWindow\":{\"start\":\"09:00\",\"end\":\"17:00\"},\"publicHoliday\":false}]}");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Main.readDays(missingDate))
                .getMessage().contains("days[0].date"));
        JsonNode missingHoliday=JSON.readTree("{\"days\":[{\"date\":\"2026-01-05\",\"weekday\":\"MONDAY\",\"attendance\":[],\"expectedDuration\":\"PT8H\",\"expectedWindow\":{\"start\":\"09:00\",\"end\":\"17:00\"}}]}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(missingHoliday)).getMessage().contains("publicHoliday"));
    }
    @Test void validYamlConfigurationLoadsWithJackson() throws Exception {
        String yaml="wages:\n  - name: attendance\n    scope: DAY\n    expression: { op: duration, args: [{ source: attendance }] }\n";
        var rules=Main.readWages(new ObjectMapper(new YAMLFactory()).readTree(yaml));
        assertEquals(60,new Engine(rules).evaluate(List.of(day(LocalDate.of(2026,1,5),60,480,false,new int[]{0,1440}))).getFirst().minutes());
    }
    @Test void suppliedYamlAndJsonExamplesLoadAndProduceExampleA() throws Exception {
        var scenario = ScenarioMenu.findByName(
                ScenarioMenu.load(Path.of("config/scenarios.yaml")), "Example A");
        var yaml=Main.readYaml(scenario.config());
        var json=Main.readJson(scenario.input());
        var results=new Engine(Main.readWages(yaml)).evaluate(Main.readDays(json));
        assertEquals(42*HOUR,value(results,"attendance")); assertEquals(4*HOUR,value(results,"daily_overtime"));
        assertEquals(List.of(600, 600, 480, 480, 360, 0, 0), results.stream()
                .filter(result -> result.name().equals("attendance"))
                .map(Engine.Result::minutes).toList());
        assertEquals(List.of(120, 120, 0, 0, 0, 0, 0), results.stream()
                .filter(result -> result.name().equals("daily_overtime"))
                .map(Engine.Result::minutes).toList());
        assertEquals(2*HOUR,value(results,"weekly_gross_overtime"));
        assertEquals(4*HOUR,value(results,"weekly_daily_overtime_accounted"));
        assertEquals(0,value(results,"weekly_overtime_remaining"));
        assertEquals(4*HOUR,value(results,"outside_window"));
        var gross=results.stream().filter(r->r.name().equals("weekly_gross_overtime")).findFirst().orElseThrow().explanation();
        assertTrue(gross.contains("Total attendance")); assertTrue(gross.contains("Weekly threshold=2400 minutes"));
        assertEquals(0, ScenarioMenu.checkExpected(scenario, results,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));
    }

    @Test void shippedRulesSumIntervalsWithoutGapsAndPrioritizeSundayHoliday() throws Exception {
        var rules = Main.readWages(Main.readYaml(Path.of("config/all-scenarios.yaml")));
        var days = Main.readDays(Main.readJson(Path.of("examples/input-gap-and-holiday.json")));
        var results = new Engine(rules).evaluate(days);

        var monday = results.stream()
                .filter(result -> result.name().equals("attendance")
                        && result.start().equals(LocalDate.of(2026, 11, 2)))
                .findFirst()
                .orElseThrow();
        assertEquals(240, monday.minutes());

        LocalDate sunday = LocalDate.of(2026, 11, 8);
        assertEquals(240, results.stream()
                .filter(result -> result.name().equals("attendance") && result.start().equals(sunday))
                .findFirst().orElseThrow().minutes());
        assertEquals(0, results.stream()
                .filter(result -> result.name().equals("sunday_work") && result.start().equals(sunday))
                .findFirst().orElseThrow().minutes());
        assertEquals(240, results.stream()
                .filter(result -> result.name().equals("public_holiday_work") && result.start().equals(sunday))
                .findFirst().orElseThrow().minutes());
    }

    @Test void shippedExampleBMatchesAssignmentDaysAndTotals() throws Exception {
        var scenario = ScenarioMenu.findByName(
                ScenarioMenu.load(Path.of("config/scenarios.yaml")), "Example B");
        var yaml = Main.readYaml(scenario.config());
        var json = Main.readJson(scenario.input());
        var results = new Engine(Main.readWages(yaml)).evaluate(Main.readDays(json));

        assertEquals(List.of(540, 540, 480, 480, 480, 240, 0), results.stream()
                .filter(result -> result.name().equals("attendance"))
                .map(Engine.Result::minutes)
                .toList());
        assertEquals(List.of(60, 60, 0, 0, 0, 0, 0), results.stream()
                .filter(result -> result.name().equals("daily_overtime"))
                .map(Engine.Result::minutes)
                .toList());
        assertEquals(2760, value(results, "attendance"));
        assertEquals(120, value(results, "daily_overtime"));
        assertEquals(360, value(results, "weekly_gross_overtime"));
        assertEquals(120, value(results, "weekly_daily_overtime_accounted"));
        assertEquals(240, value(results, "weekly_overtime_remaining"));

        var expectedOutput = new ByteArrayOutputStream();
        int exitCode = ScenarioMenu.checkExpected(
                scenario, results, new PrintStream(expectedOutput, true, StandardCharsets.UTF_8));
        assertEquals(0, exitCode, expectedOutput.toString(StandardCharsets.UTF_8));
    }
    @Test void inputRejectsSecondsAndFractionalMinutesAndAllows24AsEndOnly() throws Exception {
        String base="\"date\":\"2026-01-05\",\"weekday\":\"MONDAY\",\"attendance\":[%s],\"expectedDuration\":\"%s\",\"expectedWindow\":{\"start\":\"09:00\",\"end\":\"17:00\"},\"publicHoliday\":false";
        JsonNode withSeconds=JSON.readTree("{\"days\":[{"+base.formatted("{\"start\":\"09:00:30\",\"end\":\"10:00\"}","PT8H")+"}]}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(withSeconds)).getMessage().contains("minute precision"));
        JsonNode fractionalDuration=JSON.readTree("{\"days\":[{"+base.formatted("","PT8H0.5S")+"}]}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(fractionalDuration)).getMessage().contains("whole minutes"));
        JsonNode fullDay=JSON.readTree("{\"days\":[{"+base.formatted("{\"start\":\"23:00\",\"end\":\"24:00\"}","PT8H")+"}]}");
        assertEquals(60,Main.readDays(fullDay).getFirst().attendance().duration());
        JsonNode badStart=JSON.readTree("{\"days\":[{"+base.formatted("{\"start\":\"24:00\",\"end\":\"24:00\"}","PT8H")+"}]}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->Main.readDays(badStart)).getMessage().contains("start"));
    }

    @Test void unknownInputAndRuleFieldsAreRejectedWithLocations() throws Exception {
        JsonNode unknownJson = JSON.readTree("{\"days\":[],\"extra\":true}");
        var jsonError = assertThrows(IllegalArgumentException.class, () -> Main.readDays(unknownJson));
        assertTrue(jsonError.getMessage().contains("input.extra"));

        JsonNode unknownWage = new ObjectMapper(new YAMLFactory()).readTree("""
                wages:
                  - name: attendance
                    scope: DAY
                    expression: { op: duration, args: [{ source: attendance }] }
                    surprise: true
                """);
        var wageError = assertThrows(IllegalArgumentException.class, () -> Main.readWages(unknownWage));
        assertTrue(wageError.getMessage().contains("wages[0].surprise"));

        JsonNode unknownExpression = new ObjectMapper(new YAMLFactory()).readTree("""
                wages:
                  - name: attendance
                    scope: DAY
                    expression: { op: duration, args: [{ source: attendance }], unexpected: true }
                """);
        var expressionError = assertThrows(IllegalArgumentException.class,
                () -> Main.readWages(unknownExpression));
        assertTrue(expressionError.getMessage().contains("attendance"));
        assertTrue(expressionError.getMessage().contains("Unknown expression field"));
    }

    @Test void duplicateJsonAndYamlKeysAreRejectedByProductionReaders() throws Exception {
        Path duplicateJson = tempDir.resolve("duplicate.json");
        Files.writeString(duplicateJson, "{\"days\":[],\"days\":[]}");
        var jsonError = assertThrows(java.io.IOException.class, () -> Main.readJson(duplicateJson));
        assertTrue(jsonError.getMessage().toLowerCase().contains("duplicate"));

        Path duplicateYaml = tempDir.resolve("duplicate.yaml");
        Files.writeString(duplicateYaml, "wages: []\nwages: []\n");
        var yamlError = assertThrows(java.io.IOException.class, () -> Main.readYaml(duplicateYaml));
        assertTrue(yamlError.getMessage().toLowerCase().contains("duplicate"));
    }

    @Test void duplicateInputDatesAreRejected() {
        var date = LocalDate.of(2026, 1, 5);
        var duplicateDays = List.of(
                day(date, 0, 0, false, new int[]{0, 1440}),
                day(date, 0, 0, false, new int[]{0, 1440}));
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Engine(List.of(attendanceWage())).evaluate(duplicateDays));
        assertTrue(error.getMessage().contains("consecutive and complete"));
    }
}
