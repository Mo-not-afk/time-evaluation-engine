package com.example.timeeval;

import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.timeeval.Engine.*;

class EngineRegressionTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 2);
    private static Literal minutes(int n) { return new Literal(Type.DURATION, n); }
    private static Literal flag(boolean b) { return new Literal(Type.BOOLEAN, b); }
    private static Call op(String name, Expr... args) { return new Call(name, List.of(args)); }
    private static Expr overflow() { return op("add", minutes(Integer.MAX_VALUE), minutes(1)); }
    private static List<Day> days(LocalDate start, int count) {
        return start.datesUntil(start.plusDays(count)).map(date ->
                new Day(date, IntervalSet.empty(), IntervalSet.empty(), 0, false)).toList();
    }
    private static Result daily(Expr expression) {
        return new Engine(List.of(new Wage("test", Scope.DAY, expression)))
                .evaluate(days(MONDAY, 1)).getFirst();
    }

    @Test void falseWhenSkipsOverflowAndMarksTrace() {
        var result = daily(op("when", flag(false), overflow()));
        assertEquals(0, result.minutes());
        assertTrue(result.explanation().contains("<skipped>"));
        assertThrows(IllegalArgumentException.class, () -> daily(op("when", flag(true), overflow())));
    }

    @Test void caseSkipsUnselectedValuesAndLaterConditions() {
        Expr dangerousCondition = op("case", flag(true), flag(true), flag(false));
        // Boolean expressions cannot directly overflow, so place a dangerous computation in a later duration branch.
        assertEquals(7, daily(op("case", flag(false), overflow(), flag(true), minutes(7),
                dangerousCondition, overflow(), overflow())).minutes());
        assertEquals(3, daily(op("case", flag(false), overflow(), minutes(3))).minutes());
        assertThrows(IllegalArgumentException.class, () -> daily(op("case", flag(true), overflow(), minutes(3))));
    }

    @Test void booleanOperationsShortCircuitAndMarkTrace() {
        var all = daily(op("when", op("all", flag(false), flag(true)), minutes(10)));
        assertEquals(0, all.minutes());
        assertTrue(all.explanation().contains("all(false, <skipped>)"));
        var any = daily(op("when", op("any", flag(true), flag(false)), minutes(10)));
        assertEquals(10, any.minutes());
        assertTrue(any.explanation().contains("any(true, <skipped>)"));
    }

    @Test void sameScopeReferenceContributesOncePerPeriod() {
        var base = new Wage("base", Scope.WEEK, minutes(20));
        var total = new Wage("total", Scope.WEEK, op("sum", new Ref("base")));
        var results = new Engine(List.of(total, base)).evaluate(days(MONDAY, 14));
        assertEquals(List.of(20, 20), results.stream().filter(r -> r.name().equals("total"))
                .map(Result::minutes).toList());
        assertTrue(results.getLast().explanation().contains("period result counted on"));
    }

    @Test void missingReferenceIsDifferentFromActualZero() {
        assertEquals(0, Engine.requireReference(Map.of(MONDAY, 0), "base", MONDAY));
        assertThrows(IllegalArgumentException.class, () -> Engine.requireReference(Map.of(), "base", MONDAY));
        assertThrows(IllegalArgumentException.class, () -> Engine.requireReference(null, "base", MONDAY));
    }

    @Test void completePeriodsSkipPartialEdgesAndHandleLeapMonth() {
        var index = new PeriodIndex(days(LocalDate.of(2024, 1, 30), 34));
        var month = index.complete(Scope.MONTH).getFirst();
        assertEquals(29, month.size());
        assertEquals(LocalDate.of(2024, 2, 1), month.getFirst().date());
        assertEquals(LocalDate.of(2024, 2, 29), month.getLast().date());
        assertEquals(1, index.complete(Scope.MONTH).size());
        assertEquals(4, index.complete(Scope.WEEK).size());
        assertEquals(34, index.complete(Scope.DAY).size());
    }

    @Test void periodRuleRejectsUnaggregatedCalendarOperations() {
        for (String operation : List.of("weekday", "publicHoliday")) {
            var wage = new Wage("invalid", Scope.WEEK, op("when", op(operation), minutes(1)));
            assertThrows(IllegalArgumentException.class, () -> new Engine(List.of(wage)));
        }
        var valid = new Wage("valid", Scope.WEEK, op("sum", op("when", op("weekday"), minutes(1))));
        assertEquals(5, new Engine(List.of(valid)).evaluate(days(MONDAY, 7)).getFirst().minutes());
    }

    @Test void sumDoesNotEvaluateUnusedAnchorOutsideItsMemberLoop() {
        var daily = op("when", op("weekday", minutes(1)), minutes(10));
        var wage = new Wage("weekly", Scope.WEEK, op("sum", daily));
        var result = new Engine(List.of(wage)).evaluate(days(MONDAY, 7)).getFirst();
        assertEquals(10, result.minutes());
        assertEquals(7, result.explanation().split("when\\(", -1).length - 1);
    }
}
