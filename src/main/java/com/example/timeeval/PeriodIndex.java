package com.example.timeeval;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import static com.example.timeeval.Engine.*;

/** Builds complete calendar periods once for an already sorted, consecutive input. */
final class PeriodIndex {
    private final Map<Scope, List<List<Day>>> periods = new EnumMap<>(Scope.class);

    PeriodIndex(List<Day> sorted) {
        for (Scope scope : Scope.values()) {
            var complete = new ArrayList<List<Day>>();
            for (int i = 0; i < sorted.size();) {
                LocalDate date = sorted.get(i).date();
                int length = switch (scope) {
                    case DAY -> 1;
                    case WEEK -> 7;
                    case MONTH -> date.lengthOfMonth();
                };
                if (date.equals(start(date, scope)) && length <= sorted.size() - i) {
                    complete.add(List.copyOf(sorted.subList(i, i + length)));
                    i += length;
                } else {
                    i++;
                }
            }
            periods.put(scope, List.copyOf(complete));
        }
    }

    List<List<Day>> complete(Scope scope) { return periods.get(scope); }

    static LocalDate start(LocalDate date, Scope scope) {
        return switch (scope) {
            case DAY -> date;
            case WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case MONTH -> date.withDayOfMonth(1);
        };
    }
}
