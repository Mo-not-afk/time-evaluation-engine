package com.example.timeeval;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;

/** Typed, data-driven expression evaluator. YAML expressions are maps with an op and arguments. */
public final class Engine {
    public enum Type {
        TIME_SET, DURATION, BOOLEAN
    }

    public enum Scope {
        DAY, WEEK, MONTH
    }

    public sealed interface Expr permits Source, Literal, Ref, Call {}

    public record Source(String name) implements Expr {}

    public record Literal(Type type, Object value, String label) implements Expr {
        public Literal(Type type, Object value) {
            this(type, value, null);
        }
    }

    public record Ref(String name) implements Expr {}

    public record Call(String op, List<Expr> args, String label) implements Expr {
        public Call {
            Objects.requireNonNull(op, "op");
            args = List.copyOf(Objects.requireNonNull(args, "args"));
        }

        public Call(String op, List<Expr> args) {
            this(op, args, null);
        }
    }

    public record Wage(String name, Scope scope, Expr expression) {}

    public record Day(
            LocalDate date,
            IntervalSet attendance,
            IntervalSet expectedWindow,
            int expectedMinutes,
            boolean holiday) {
        public Day {
            Objects.requireNonNull(date);
            Objects.requireNonNull(attendance);
            Objects.requireNonNull(expectedWindow);
            if (expectedMinutes < 0) {
                throw new IllegalArgumentException("Invalid expected duration for " + date);
            }
        }
    }

    public record Result(String name, Scope scope, LocalDate start, LocalDate end, int minutes, String explanation) {}

    private record Val(Type type, Object value) {}

    private record Evaluated(Val value, String trace) {}

    private final Map<Expr, Type> types;
    private final Map<String, Wage> byName;
    private final List<Wage> order;

    public Engine(List<Wage> wages) {
        Objects.requireNonNull(wages, "wages");
        if (wages.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Invalid wage: entries cannot be null");
        }
        var immutableWages = List.copyOf(wages);
        var map = new LinkedHashMap<String, Wage>();
        for (var wage : immutableWages) {
            if (wage == null || wage.name() == null || wage.name().isBlank()
                    || wage.scope() == null || wage.expression() == null) {
                throw new IllegalArgumentException("Invalid wage: name, scope, and expression are required");
            }
            if (map.putIfAbsent(wage.name(), wage) != null) {
                throw new IllegalArgumentException("Duplicate wage name: " + wage.name());
            }
        }
        byName = Map.copyOf(map);
        var validator = new RuleValidator(immutableWages, byName);
        order = validator.validateAndSort();
        types = validator.types();
    }

    public static Expr parse(JsonNode node) {
        return ExpressionParser.parse(node);
    }

    public List<Result> evaluate(List<Day> days) {
        if (days == null || days.isEmpty()) {
            throw new IllegalArgumentException("Input must contain a complete evaluation period");
        }
        var sorted = days.stream().sorted(Comparator.comparing(Day::date)).toList();
        for (int i = 1; i < sorted.size(); i++) {
            if (!sorted.get(i).date().equals(sorted.get(i - 1).date().plusDays(1))) {
                throw new IllegalArgumentException("Input dates must be consecutive and complete");
            }
        }

        var periods = new PeriodIndex(sorted);
        var values = new HashMap<String, Map<LocalDate, Integer>>();
        var output = new ArrayList<Result>();
        for (var wage : order) {
            var perDate = new TreeMap<LocalDate, Integer>();
            for (var members : periods.complete(wage.scope())) {
                var day = members.getFirst();
                var evaluated = eval(wage.expression(), day, members, values);
                int total = (Integer) evaluated.value().value();
                if (total < 0) {
                    throw new IllegalArgumentException(
                            "Negative wage result for " + wage.name() + " on " + day.date()
                                    + ": " + total + " minutes");
                }
                perDate.put(day.date(), total);
                output.add(new Result(wage.name(), wage.scope(), day.date(),
                        members.getLast().date(), total, evaluated.trace()));
            }
            if (perDate.isEmpty()) {
                throw new IllegalArgumentException(
                        "Input contains no complete " + wage.scope() + " period for wage " + wage.name());
            }
            values.put(wage.name(), perDate);
        }
        return List.copyOf(output);
    }

    private Evaluated eval(
            Expr expression, Day day, List<Day> period, Map<String, Map<LocalDate, Integer>> refs) {
        if (expression instanceof Source source) {
            Val value = switch (source.name()) {
                case "attendance" -> new Val(Type.TIME_SET, day.attendance());
                case "expectedWindow" -> new Val(Type.TIME_SET, day.expectedWindow());
                case "expectedDuration" -> new Val(Type.DURATION, day.expectedMinutes());
                case "weekday" -> new Val(Type.BOOLEAN, day.date().getDayOfWeek().getValue() <= 5);
                case "publicHoliday" -> new Val(Type.BOOLEAN, day.holiday());
                default -> throw new IllegalArgumentException("Unknown source: " + source.name());
            };
            return new Evaluated(value, sourceTrace(source.name(), value));
        }

        if (expression instanceof Literal literal) {
            var value = new Val(literal.type(), literal.value());
            String trace = literal.label() == null
                    ? formatValue(value)
                    : literal.label() + "=" + formatValue(value);
            return new Evaluated(value, trace);
        }
        if (expression instanceof Ref ref) {
            var values = refs.get(ref.name());
            LocalDate anchor = PeriodIndex.start(day.date(), byName.get(ref.name()).scope());
            int stored = requireReference(values, ref.name(), anchor);
            // Period-level results contribute only on the anchor date, including inside sum.
            if (!anchor.equals(day.date())) {
                return new Evaluated(new Val(Type.DURATION, 0),
                        ref.name() + "=0 minutes (period result counted on " + anchor + ")");
            }
            int amount = stored;
            var value = new Val(Type.DURATION, amount);
            return new Evaluated(value, ref.name() + "=" + amount + " minutes");
        }

        var call = (Call) expression;
        if (call.op().equals("sum")) {
            var items = new ArrayList<String>();
            int total = 0;
            for (var member : period) {
                for (var argument : call.args()) {
                    var item = eval(argument, member, period, refs);
                    total = checkedAdd(total, (Integer) item.value().value(), "duration aggregation");
                    items.add(item.trace());
                }
            }
            return traced(call, new Val(Type.DURATION, total), "sum(" + String.join(" + ", items) + ")");
        }
        if (Set.of("when", "case", "all", "any").contains(call.op())) {
            return evalConditional(call, day, period, refs);
        }
        var arguments = call.args().stream()
                .map(argument -> eval(argument, day, period, refs))
                .toList();
        Object value = switch (call.op()) {
            case "union" -> timeSet(arguments, 0).union(timeSet(arguments, 1));
            case "intersect" -> timeSet(arguments, 0).intersect(timeSet(arguments, 1));
            case "minus" -> timeSet(arguments, 0).minus(timeSet(arguments, 1));
            case "duration" -> timeSet(arguments, 0).duration();
            case "add" -> checkedAdd(
                    num(arguments, 0), num(arguments, 1), "duration addition");
            case "subtract" -> checkedSubtract(num(arguments, 0), num(arguments, 1));
            case "max" -> Math.max(num(arguments, 0), num(arguments, 1));
            case "min" -> Math.min(num(arguments, 0), num(arguments, 1));
            case "weekday" -> call.args().isEmpty()
                    ? day.date().getDayOfWeek().getValue() <= 5
                    : call.args().stream().anyMatch(argument ->
                            (Integer) ((Literal) argument).value()
                                    == day.date().getDayOfWeek().getValue());
            case "publicHoliday" -> day.holiday();
            case "not" -> !(Boolean) arguments.getFirst().value().value();
            default -> throw new IllegalArgumentException("Unknown operation: " + call.op());
        };
        return traced(call, new Val(types.get(call), value),
                call.op() + "(" + String.join(", ", arguments.stream().map(Evaluated::trace).toList()) + ")");
    }

    private Evaluated evalConditional(Call call, Day day, List<Day> period,
            Map<String, Map<LocalDate, Integer>> refs) {
        var traces = new ArrayList<String>();
        Object value;
        switch (call.op()) {
            case "when" -> {
                var condition = eval(call.args().getFirst(), day, period, refs);
                traces.add(condition.trace());
                if ((Boolean) condition.value().value()) {
                    var selected = eval(call.args().get(1), day, period, refs);
                    traces.add(selected.trace());
                    value = selected.value().value();

                } else {
                    value = 0;
                }
            }
            case "case" -> {
                value = null;
                boolean matched = false;
                for (int i = 0; i < call.args().size() - 1; i += 2) {
                    var condition = eval(call.args().get(i), day, period, refs);
                    traces.add(condition.trace());

                    if ((Boolean) condition.value().value()) {
                        var selected = eval(call.args().get(i + 1), day, period, refs);
                        traces.add(selected.trace());

                        value = selected.value().value();
                        matched = true;
                        break;
                    }
                    traces.add("<skipped>");
                }
                if (!matched) {
                    var fallback = eval(call.args().getLast(), day, period, refs);
                    traces.add(fallback.trace());

                    value = fallback.value().value();
                }
            }
            case "all", "any" -> {
                boolean all = call.op().equals("all");
                value = all;
                for (var argument : call.args()) {
                    var item = eval(argument, day, period, refs);
                    traces.add(item.trace());

                    boolean flag = (Boolean) item.value().value();
                    if (flag != all) {
                        value = flag;
                        break;
                    }
                }
            }
            default -> throw new IllegalStateException("Not a conditional: " + call.op());
        }
        // Preserve the argument positions of branches skipped by short-circuit evaluation.
        while (traces.size() < call.args().size()) traces.add("<skipped>");
        return traced(call, new Val(types.get(call), value),
                call.op() + "(" + String.join(", ", traces) + ")");
    }

    private static Evaluated traced(Call call, Val result, String details) {
        if (call.label() != null) details = call.label() + ": " + details;
        return new Evaluated(result, details + " = " + formatValue(result));
    }

    static int requireReference(Map<LocalDate, Integer> values, String name, LocalDate anchor) {
        Integer stored = values == null ? null : values.get(anchor);
        if (stored == null) {
            throw new IllegalArgumentException("Missing wage reference: " + name + " for " + anchor);
        }
        return stored;
    }

    private static IntervalSet timeSet(List<Evaluated> values, int index) {
        return (IntervalSet) values.get(index).value().value();
    }

    private static int checkedAdd(int left, int right, String operation) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "Integer overflow during " + operation + ": " + left + " + " + right, exception);
        }
    }

    private static int checkedSubtract(int left, int right) {
        try {
            return Math.subtractExact(left, right);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "Integer overflow during duration subtraction: " + left + " - " + right, exception);
        }
    }

    private static int num(List<Evaluated> values, int index) {
        return ((Number) values.get(index).value().value()).intValue();
    }

    private static String sourceTrace(String name, Val value) {
        return name + "=" + formatValue(value);
    }

    private static String formatValue(Val value) {
        return switch (value.type()) {
            case DURATION -> value.value() + " minutes";
            case BOOLEAN -> value.value().toString();
            case TIME_SET -> ((IntervalSet) value.value()).intervals().toString();
        };
    }
}
