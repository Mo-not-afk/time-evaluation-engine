# Configurable Time Evaluation Engine

[![Build](https://github.com/Mo-not-afk/time-evaluation-engine/actions/workflows/maven.yml/badge.svg)](https://github.com/Mo-not-afk/time-evaluation-engine/actions/workflows/maven.yml)

A small Java backend that evaluates attendance data against **rules written in YAML** and returns **wages**: named durations (in minutes), not money. New rules, thresholds, weekdays and scopes (day, week, month) are added by editing configuration. No application code changes are needed.

Built for the *Configurable Time Evaluation Engine* coding assignment.

## Contents

- [Quick start](#quick-start)
- [Architecture](#architecture)
- [What it does](#what-it-does)
- [How a rule looks](#how-a-rule-looks)
- [Running it](#running-it)
- [Outpt](#Screenshots)
- [Input format](#input-format)
- [Rule language reference](#rule-language-reference)
- [Scenario coverage](#scenario-coverage)
- [Worked example: daily vs. weekly overtime](#worked-example-daily-vs-weekly-overtime)
- [Adding your own scenario](#adding-your-own-scenario)
- [Project layout](#project-layout)
- [Design, assumptions and trade-offs](#design-assumptions-and-trade-offs)
- [Limitations](#limitations)
- [Tests and CI](#tests-and-ci)

## Quick start

Requirements: **JDK 21** and **Apache Maven 3.x** (`java -version`, `mvn -version`).

```bash
mvn clean package
java -jar target/time-evaluation-engine-1.0.0.jar
```

The program opens a menu of scenarios. Pick one by number, or run one directly:

```bash
java -jar target/time-evaluation-engine-1.0.0.jar --scenario "Example A"
```

Each scenario run prints the evaluated wages as JSON and then compares the totals with the expected values stored in `config/scenarios.yaml`:

```
OK - attendance: expected 2520 minutes, actual 2520 minutes
OK - weekly_overtime_remaining: expected 0 minutes, actual 0 minutes
```

## Architecture

### Processing pipeline

```mermaid
flowchart LR
    R[Rule YAML] --> P[ExpressionParser]
    P --> V[RuleValidator<br/>references, cycles, types, scopes]
    V --> E[Engine]
    D[Attendance JSON] --> M[Main<br/>load and validate days]
    M --> X[PeriodIndex<br/>complete weeks and months]
    X --> E
    E <--> I[IntervalSet<br/>minute intervals]
    E --> O[Result rows<br/>minutes, duration, trace]
    S[scenarios.yaml] --> SM[ScenarioMenu]
    SM -->|paths| M
    O --> SM
    SM --> C[Expected-value check<br/>exit code 0 / 1 / 2]
```

### Runtime sequence

```mermaid
sequenceDiagram
    actor User
    participant Main
    participant Menu as ScenarioMenu
    participant Engine
    participant Intervals as IntervalSet
    User->>Main: Select scenario or provide file paths
    opt Scenario mode
        Main->>Menu: Load and select scenario
        Menu-->>Main: Config and input paths
    end
    Main->>Main: Read YAML rules and parse expressions
    Main->>Engine: Construct with wages
    Engine->>Engine: Validate types, scopes and dependency graph
    Main->>Main: Read and validate JSON days
    Main->>Engine: evaluate(days)
    loop Wages in dependency order
        Engine->>Engine: Select eligible day / week / month
        Engine->>Intervals: Apply interval operations as needed
        Engine->>Engine: Compute duration and explanation
    end
    Engine-->>Main: Result rows
    Main-->>User: JSON output
    opt Scenario mode
        Main->>Menu: checkExpected(scenario, results)
        Menu-->>User: OK / MISMATCH per wage
    end
```

### How the shipped rules depend on each other

```mermaid
flowchart TD
    A[attendance intervals] --> B[attendance - DAY]
    A --> C[outside_window - DAY]
    W[expectedWindow] --> C
    B --> D[daily_overtime - DAY]
    T[expectedDuration + weekday] --> D
    B --> S[sunday_work - DAY]
    H[publicHoliday + Sunday] --> S
    B --> PH[public_holiday_work - DAY]
    H --> PH
    A --> G[weekly_gross_overtime - WEEK]
    TH[threshold 2400 min] --> G
    D --> Q[weekly_daily_overtime_accounted - WEEK]
    G --> R[weekly_overtime_remaining - WEEK]
    Q --> R
    B -. sum .-> MA[monthly_attendance - MONTH]
    D -. sum .-> MO[monthly_daily_overtime - MONTH]
```

The monthly wages come from [`config/monthly.yaml`](config/monthly.yaml). Details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## What it does

| Input | Output |
|---|---|
| Per day: date, weekday, public-holiday flag, expected duration, expected time window, attendance intervals | Named wages, each with a date or period, minutes, `H:mm` text and an **explanation trace** showing how it was calculated |

Features:

- **Rules as data.** Wages are expressions in a YAML file. A small typed expression language combines interval, duration and boolean operations.
- **Real interval maths.** Attendance is handled as half-open minute intervals, so overlaps are merged, gaps are excluded, and "time outside the window" is true set subtraction rather than an approximation.
- **Daily, weekly and monthly scopes.** Weeks run Monday–Sunday. Months are calendar months. Only complete periods are evaluated.
- **Validation before evaluation.** Unknown operations, bad references, dependency cycles, type errors and scope mistakes are reported before any numbers are computed.
- **Explainable results.** Every result row carries a trace such as `max(subtract(sum(...) = 2520, 2400) = 120, 0) = 120`.
- **Interactive and scriptable.** A scenario menu for exploring, plus a plain two-file mode for automation, with exit codes.

## How a rule looks

Daily overtime means attendance above the expected duration, never below zero, on Monday–Friday only:

```yaml
wages:
  - name: attendance
    scope: DAY
    expression: { op: duration, args: [{ source: attendance }] }

  - name: daily_overtime
    scope: DAY
    expression:
      op: when
      args:
        - op: weekday                # no arguments = Monday–Friday
        - op: max
          args:
            - op: subtract
              args: [{ ref: attendance }, { source: expectedDuration }]
            - literal: 0
```

A weekly threshold is just another wage:

```yaml
  - name: weekly_gross_overtime
    scope: WEEK
    expression:
      op: max
      args:
        - op: subtract
          args:
            - op: sum                # add up the daily values of the week
              args: [{ op: duration, args: [{ source: attendance }] }]
            - literal: 2400          # 40 h in minutes, change it here
        - literal: 0
```

All five assignment scenarios are in [`config/all-scenarios.yaml`](config/all-scenarios.yaml).

## Running it

```bash
# Interactive menu
java -jar target/time-evaluation-engine-1.0.0.jar

# A named scenario from config/scenarios.yaml
java -jar target/time-evaluation-engine-1.0.0.jar --scenario "Example B"

# Any rule file with any input file (no expected-value check)
java -jar target/time-evaluation-engine-1.0.0.jar config/all-scenarios.yaml examples/input-week.json
```

Paths are resolved relative to the current directory, so run from the project root.

| Exit code | Meaning |
|---:|---|
| `0` | Evaluation succeeded and all expected values matched (or the menu was quit). |
| `1` | Evaluation succeeded, but at least one expected value did not match. |
| `2` | Invalid command, unknown scenario, unreadable or malformed input, invalid rules, or an evaluation error. |
## Screenshots

### Interactive Scenario Menu
![Interactive menu](screenshots/01-interactive-menu.png)

### Example A — Daily and Weekly Overtime
![Example A](screenshots/02-example-a.png)

### Example B — Weekly Overtime Reconciliation
![Example B](screenshots/03-example-b.png)

### Sunday and Public Holiday Precedence
![Holiday precedence](screenshots/04-holiday-precedence.png)

## Input format

```json
{
  "days": [
    {
      "date": "2026-11-02",
      "weekday": "MONDAY",
      "attendance": [{ "start": "08:00", "end": "18:00" }],
      "expectedDuration": "PT8H",
      "expectedWindow": { "start": "09:00", "end": "17:00" },
      "publicHoliday": false
    }
  ]
}
```

| Field | Rule |
|---|---|
| `date` | ISO date, unique and consecutive across the file. |
| `weekday` | Must match the date. |
| `attendance` | List of `start`/`end` intervals (may be empty). Times are `HH:mm`. `24:00` is allowed as an end. |
| `expectedDuration` | Non-negative ISO-8601 duration in whole minutes, e.g. `PT8H`, `PT7H30M`. |
| `expectedWindow` | One `start`/`end` interval. |
| `publicHoliday` | Boolean. |

Unknown fields and duplicate keys (JSON or YAML) are rejected instead of silently ignored.

## Rule language reference

Every wage has a unique `name`, a `scope` (`DAY`, `WEEK` or `MONTH`) and an `expression`.

| Type | Sources / values | Operations |
|---|---|---|
| `TIME_SET` | `attendance`, `expectedWindow` | `union`, `intersect`, `minus` |
| `DURATION` | `expectedDuration`, wage references, integer-minute literals | `duration`, `add`, `subtract`, `max`, `min`, `sum` |
| `BOOLEAN` | `weekday`, `publicHoliday` | `weekday`, `publicHoliday`, `all`, `any`, `not` |
| Selection | | `when(condition, value)` returns the value or zero. `case(cond1, val1, ..., default)` returns the first matching branch. |

Syntax: `{ source: x }`, `{ ref: wageName }`, `{ literal: 2400 }`, `{ op: name, args: [...] }`. An optional `label` appears in the trace. `weekday` accepts ISO day numbers 1–7 (`{ op: weekday, args: [{ literal: 7 }] }` is Sunday).

Scope rules:

- A `sum` adds up its argument for every day of the wage's complete period. Nested `sum` is rejected.
- Day-dependent values (`attendance`, `weekday`, `publicHoliday`, and so on) in WEEK/MONTH wages must be inside a `sum`.
- A wider scope may reference a narrower one. The reverse is rejected. A MONTH wage cannot reference a WEEK wage, because a week can straddle two months and there is no attribution policy.
- Partial weeks and months at the edges of the input are skipped. A period wage with no complete period is an error.
- Arithmetic is overflow-checked. Intermediate values may be negative, but final wage values must not be.

A monthly total, for example, is one more wage (full file: [`config/monthly.yaml`](config/monthly.yaml)):

```yaml
  - name: monthly_attendance
    scope: MONTH
    expression:
      op: sum
      args: [{ op: duration, args: [{ source: attendance }] }]
```

## Scenario coverage

| # | Requirement | How it is configured |
|---|---|---|
| 1 | Attendance duration, gaps excluded | `attendance`: `duration(attendance)`. Intervals are merged, so gaps and overlaps behave correctly. |
| 2 | Daily overtime, minimum zero | `daily_overtime`: `when(weekday(), max(attendance − expectedDuration, 0))` |
| 3 | Time outside the expected window | `outside_window`: `duration(attendance minus expectedWindow)` |
| 4 | Sunday and public holiday, holiday wins | `sunday_work` is gated by `Sunday AND NOT publicHoliday`. `public_holiday_work` is gated by `publicHoliday`. A Sunday holiday yields only the holiday wage. |
| 5 | Weekly overtime reconciled with daily overtime | `weekly_gross_overtime`, `weekly_daily_overtime_accounted`, `weekly_overtime_remaining` (see below) |
| 6 | Daily, weekly, monthly configurable | `scope: DAY \| WEEK \| MONTH` on every wage; monthly example in `config/monthly.yaml` |

Try the monthly example (February 2027, exactly four complete weeks):

```bash
java -jar target/time-evaluation-engine-1.0.0.jar --scenario "Monthly example"
```

## Worked example: daily vs. weekly overtime

Daily overtime above 8 h on Monday–Friday only; weekly overtime above 40 h counting all seven days.

| Hours | Mon | Tue | Wed | Thu | Fri | Sat | Sun | Total |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Example A | 10 | 10 | 8 | 8 | 6 | 0 | 0 | 42 |
| Example B | 9 | 9 | 8 | 8 | 8 | 4 | 0 | 46 |

Formula:

```
weekly_gross_overtime            = max(0, week_total − 2400)
weekly_daily_overtime_accounted  = Σ daily_overtime over the week
weekly_overtime_remaining        = max(0, weekly_gross − accounted)
```

| Minutes | A | B |
|---|---:|---:|
| Attendance (week) | 2520 | 2760 |
| Daily overtime (unchanged) | 240 | 120 |
| Gross weekly overtime | 120 | 360 |
| Already accounted daily | 240 | 120 |
| **Weekly overtime remaining** | **0** | **240** |

This matches the assignment: A has 4 h daily and 0 h weekly remaining; B has 2 h daily and 4 h weekly remaining.

## Adding your own scenario

1. Add an input JSON file, for example `examples/my-input.json`.
2. Add or reuse a YAML rule file, for example `config/my-rules.yaml`.
3. Add an entry to [`config/scenarios.yaml`](config/scenarios.yaml):

```yaml
- name: My scenario
  config: config/my-rules.yaml
  input: examples/my-input.json
  expected:            # optional, totals in minutes per wage name
    attendance: 480
```

It appears in the menu on the next start. No Java changes are needed.

## Project layout

```
config/       rule files and the scenario list (all-scenarios.yaml, test-threshold.yaml, monthly.yaml, scenarios.yaml)
examples/     input files (Example A, Example B, gap-and-holiday, one full month)
docs/         ARCHITECTURE.md (diagrams), sample output
src/main/java/com/example/timeeval/
  Main.java              CLI and file loading, input validation
  ScenarioMenu.java      scenario list, menu, expected-value check
  ExpressionParser.java  YAML/JSON node -> expression tree
  RuleValidator.java     references, cycles, types, scopes
  PeriodIndex.java       complete weeks and months from the input days
  Engine.java            evaluation and explanation traces
  IntervalSet.java       immutable half-open minute intervals
src/test/java/           unit, regression and menu tests
DESIGN.md                design decisions
```


## Design, assumptions and trade-offs

- **Typed expression tree instead of hard-coded scenarios.** The five scenarios are configuration, not Java code. The cost is a small language to learn and validate.
- **Intervals as a first-class type.** "Outside the window" needs set subtraction. Doing it with plain durations would fail for gaps or partial overlaps.
- **Explicit aggregation.** `sum` makes period scope visible in the rule, so weekly and monthly results are never guesswork.
- **Fail early.** Configuration problems are rejected at load time with a message, rather than producing a wrong number.
- **Assumptions from the brief.** One employee, valid non-overlapping intervals inside one day, minute precision, complete evaluation periods, weeks Monday–Sunday.
- **Time budget.** The assignment suggests roughly four hours. The core calculations and validation came first. The scenario menu and further hardening were added afterwards.

More detail: [DESIGN.md](DESIGN.md).

## Limitations

- Single employee. No money, rates, persistence or UI.
- Intervals must stay within one local day. No overnight shifts, time zones or daylight-saving handling.
- Monthly wages may reference DAY wages only, not WEEK wages (a week can straddle two months and no attribution policy is defined).
- Legal and statutory rules are not modelled. The business rules are the simplified ones from the brief.

## Tests and CI

```bash
mvn clean test
```

The suite (61 tests) covers interval operations, each of the five scenarios, Examples A and B, weekly/monthly scoping, rejected configurations (cycles, type errors, nested `sum`, negative literals, overflow), input validation (duplicate keys, unknown fields) and the scenario menu.

GitHub Actions runs `mvn --batch-mode verify` on Java 21 for every push and pull request ([workflow](.github/workflows/maven.yml)).

## AI assistance

The assignment encourages AI assistance. AI tools were used for parts of the implementation, review and documentation. The design, behaviour and test results were reviewed and checked by the author.
