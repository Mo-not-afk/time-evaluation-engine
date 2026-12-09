package com.example.timeeval;

import java.util.*;
import static com.example.timeeval.Engine.*;

/** Validates the rule graph and records expression types before execution. */
final class RuleValidator {
    private final List<Wage> wages;
    private final Map<String, Wage> byName;
    private final Map<Expr, Type> types = new IdentityHashMap<>();

    RuleValidator(List<Wage> wages, Map<String, Wage> byName) {
        this.wages = wages;
        this.byName = byName;
    }

    Map<Expr, Type> types() {
        return Collections.unmodifiableMap(new IdentityHashMap<>(types));
    }

    List<Wage> validateAndSort() {
        var state = new HashMap<String, Integer>();
        var result = new ArrayList<Wage>();
        for (var wage : wages) {
            visit(wage, state, result);
        }
        return List.copyOf(result);
    }
    private void visit(Wage wage, Map<String, Integer> state, List<Wage> out) {
        int currentState = state.getOrDefault(wage.name(), 0);
        if (currentState == 1) {
            throw new IllegalArgumentException("Circular dependency at wage: " + wage.name());
        }
        if (currentState == 2) {
            return;
        }

        state.put(wage.name(), 1);
        if (containsNestedSum(wage.expression(), false)) {
            throw new IllegalArgumentException(
                    "Unsupported nested sum aggregation in wage " + wage.name()
                            + ": sum(...) cannot contain another sum(...); aggregate day-level values once");
        }
        var references = new LinkedHashSet<String>();
        collect(wage.expression(), references);
        for (String reference : references) {
            Wage dependency = byName.get(reference);
            if (dependency == null) {
                throw new IllegalArgumentException(
                        "Unknown wage reference: " + reference + " (from " + wage.name() + ")");
            }
            if (wage.scope() == Scope.MONTH && dependency.scope() == Scope.WEEK) {
                throw new IllegalArgumentException(
                        "Ambiguous aggregation scope: MONTH wage " + wage.name()
                                + " cannot reference WEEK wage " + reference
                                + "; define an explicit month attribution policy");
            }
            if (rank(dependency.scope()) > rank(wage.scope())) {
                throw new IllegalArgumentException(
                        "Invalid aggregation scope: " + wage.name() + " cannot reference broader "
                                + dependency.scope() + " wage " + reference);
            }
            visit(dependency, state, out);
        }

        Type type = infer(wage.expression());
        if (type != Type.DURATION) {
            throw new IllegalArgumentException(
                    "Incompatible expression type for wage " + wage.name()
                            + ": expected DURATION, got " + type);
        }
        if (wage.scope() != Scope.DAY && hasUnaggregatedDayValue(wage.expression(), false)) {
            throw new IllegalArgumentException(
                    "Invalid aggregation scope: " + wage.scope() + " wage " + wage.name()
                            + " must wrap date-dependent values in sum(...)");
        }
        state.put(wage.name(), 2);
        out.add(wage);
    }

    private static int rank(Scope scope) {
        return switch (scope) {
            case DAY -> 0;
            case WEEK -> 1;
            case MONTH -> 2;
        };
    }

    private static boolean containsNestedSum(Expr expression, boolean insideSum) {
        if (!(expression instanceof Call call)) {
            return false;
        }
        boolean isSum = call.op().equals("sum");
        if (insideSum && isSum) {
            return true;
        }
        return call.args().stream().anyMatch(argument ->
                containsNestedSum(argument, insideSum || isSum));
    }

    private void collect(Expr expression, Set<String> refs) {
        if (expression instanceof Ref ref) {
            refs.add(ref.name());
        } else if (expression instanceof Call call) {
            call.args().forEach(arg -> collect(arg, refs));
        }
    }

    private boolean hasUnaggregatedDayValue(Expr expression, boolean insideSum) {
        if (expression instanceof Source) {
            return !insideSum;
        }
        if (expression instanceof Ref reference) {
            return byName.get(reference.name()).scope() == Scope.DAY && !insideSum;
        }
        if (!(expression instanceof Call call)) {
            return false;
        }
        if (!insideSum && Set.of("weekday", "publicHoliday").contains(call.op())) {
            return true;
        }
        boolean aggregate = insideSum || call.op().equals("sum");
        return call.args().stream()
                .anyMatch(argument -> hasUnaggregatedDayValue(argument, aggregate));
    }

    private Type infer(Expr e) {
        Type type = inferUncached(e);
        types.put(e, type);
        return type;
    }

    private Type inferUncached(Expr e) {
        if (e instanceof Ref ref) {
            var wage = byName.get(ref.name());
            if (wage == null) {
                throw new IllegalArgumentException("Unknown wage reference: " + ref.name());
            }
            return Type.DURATION;
        }
        if (e instanceof Literal literal) {
            if (literal.type() == Type.DURATION) {
                if (!(literal.value() instanceof Integer minutes)) {
                    throw new IllegalArgumentException("Duration literal must be an integer number of minutes");
                }
                if (minutes < 0) {
                    throw new IllegalArgumentException("Duration literal must be non-negative");
                }
            } else if (literal.type() != Type.BOOLEAN || !(literal.value() instanceof Boolean)) {
                throw new IllegalArgumentException("Unsupported literal type or value");
            }
            return literal.type();
        }
        if (e instanceof Source source) {
            return switch (source.name()) {
                case "attendance", "expectedWindow" -> Type.TIME_SET;
                case "expectedDuration" -> Type.DURATION;
                case "weekday", "publicHoliday" -> Type.BOOLEAN;
                default -> throw new IllegalArgumentException("Unknown source: " + source.name());
            };
        }

        var call = (Call) e;
        var argumentTypes = call.args().stream().map(this::infer).toList();
        if (call.op().equals("duration")) {
            arity(call, 1);
            require(argumentTypes.getFirst() == Type.TIME_SET, "duration argument must be TIME_SET");
            return Type.DURATION;
        }
        if (call.op().equals("weekday")) {
            if (argumentTypes.stream().anyMatch(type -> type != Type.DURATION)) {
                throw new IllegalArgumentException(
                        "Invalid expression type: weekday arguments must be ISO weekday numbers 1 through 7");
            }
            var seen = new HashSet<Integer>();
            for (Expr argument : call.args()) {
                if (!(argument instanceof Literal literal)
                        || !(literal.value() instanceof Integer day)
                        || day < 1 || day > 7 || !seen.add(day)) {
                    throw new IllegalArgumentException(
                            "Invalid weekday argument: use unique integer literals 1 through 7");
                }
            }
            return Type.BOOLEAN;
        }

        Type expected = switch (call.op()) {
            case "union", "intersect", "minus" -> Type.TIME_SET;
            case "add", "subtract", "max", "min", "sum" -> Type.DURATION;
            case "publicHoliday", "all", "any", "not" -> Type.BOOLEAN;
            case "when", "case" -> null;
            default -> throw new IllegalArgumentException("Unknown operation: " + call.op());
        };
        if (call.op().equals("when")) {
            arity(call, 2);
            require(argumentTypes.get(0) == Type.BOOLEAN, "when condition must be BOOLEAN");
            require(argumentTypes.get(1) == Type.DURATION, "when result must be DURATION");
            return Type.DURATION;
        }
        if (call.op().equals("case")) {
            if (argumentTypes.size() < 3 || argumentTypes.size() % 2 == 0) {
                throw new IllegalArgumentException("case requires condition/value pairs and a default");
            }
            for (int i = 0; i < argumentTypes.size() - 1; i += 2) {
                require(argumentTypes.get(i) == Type.BOOLEAN, "case condition must be BOOLEAN");
                require(argumentTypes.get(i + 1) == argumentTypes.getLast(), "case branch types differ");
            }
            return argumentTypes.getLast();
        }

        require(argumentTypes.stream().allMatch(type -> type == expected),
                "Operation " + call.op() + " expects " + expected);
        if (call.op().equals("publicHoliday")) {
            arity(call, 0);
        }
        if (Set.of("union", "intersect", "minus", "not").contains(call.op())) {
            arity(call, call.op().equals("not") ? 1 : 2);
        }
        if (Set.of("add", "subtract", "max", "min").contains(call.op())) {
            arity(call, 2);
        }
        if (Set.of("all", "any", "sum").contains(call.op()) && argumentTypes.isEmpty()) {
            throw new IllegalArgumentException(call.op() + " requires at least one argument");
        }
        return expected;
    }
    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException("Invalid expression type: " + message);
        }
    }

    private static void arity(Call call, int expected) {
        if (call.args().size() != expected) {
            throw new IllegalArgumentException(
                    "Operation " + call.op() + " expects " + expected + " arguments");
        }
    }

}
