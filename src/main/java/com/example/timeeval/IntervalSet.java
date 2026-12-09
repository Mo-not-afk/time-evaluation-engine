package com.example.timeeval;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Immutable normalized set of half-open minute intervals. */
public final class IntervalSet {
    public record Interval(int start, int end) {
        public Interval {
            if (start < 0 || end > 1440 || start >= end) {
                throw new IllegalArgumentException(
                        "Invalid interval [" + start + "," + end + ")");
            }
        }
    }

    private final List<Interval> intervals;

    public IntervalSet(Collection<Interval> source) {
        Objects.requireNonNull(source, "source");
        var sorted = source.stream()
                .sorted(Comparator.comparingInt(Interval::start))
                .toList();
        var normalized = new ArrayList<Interval>();

        for (var interval : sorted) {
            if (!normalized.isEmpty() && interval.start() <= normalized.getLast().end()) {
                var previous = normalized.removeLast();
                normalized.add(new Interval(
                        previous.start(), Math.max(previous.end(), interval.end())));
            } else {
                normalized.add(interval);
            }
        }
        intervals = List.copyOf(normalized);
    }

    public static IntervalSet empty() {
        return new IntervalSet(List.of());
    }

    public List<Interval> intervals() {
        return intervals;
    }

    public int duration() {
        int total = 0;
        for (var interval : intervals) {
            total = Math.addExact(total, interval.end() - interval.start());
        }
        return total;
    }

    public IntervalSet union(IntervalSet other) {
        var all = new ArrayList<>(intervals);
        all.addAll(other.intervals);
        return new IntervalSet(all);
    }

    public IntervalSet intersect(IntervalSet other) {
        var result = new ArrayList<Interval>();
        int leftIndex = 0;
        int rightIndex = 0;

        while (leftIndex < intervals.size() && rightIndex < other.intervals.size()) {
            var left = intervals.get(leftIndex);
            var right = other.intervals.get(rightIndex);
            int start = Math.max(left.start(), right.start());
            int end = Math.min(left.end(), right.end());
            if (start < end) {
                result.add(new Interval(start, end));
            }

            if (left.end() < right.end()) {
                leftIndex++;
            } else {
                rightIndex++;
            }
        }
        return new IntervalSet(result);
    }

    public IntervalSet minus(IntervalSet other) {
        var result = new ArrayList<Interval>();
        for (var source : intervals) {
            int cursor = source.start();
            for (var exclusion : other.intervals) {
                if (exclusion.end() <= cursor) {
                    continue;
                }
                if (exclusion.start() >= source.end()) {
                    break;
                }
                if (exclusion.start() > cursor) {
                    result.add(new Interval(cursor, Math.min(exclusion.start(), source.end())));
                }
                cursor = Math.max(cursor, exclusion.end());
                if (cursor >= source.end()) {
                    break;
                }
            }
            if (cursor < source.end()) {
                result.add(new Interval(cursor, source.end()));
            }
        }
        return new IntervalSet(result);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof IntervalSet set && intervals.equals(set.intervals);
    }

    @Override
    public int hashCode() {
        return intervals.hashCode();
    }
}
