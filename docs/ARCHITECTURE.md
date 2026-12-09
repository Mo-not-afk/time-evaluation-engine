# Architecture and evaluation flow

The engine separates parsing, configuration validation, calendar indexing and evaluation. The diagrams describe the current implementation and can be rendered directly on GitHub.

## 1. Component architecture

```mermaid
flowchart LR
    U[CLI user] --> M[Main: CLI and file adapter]
    S[Scenario YAML] --> SM[ScenarioMenu]
    M --> SM
    SM -->|selected paths| M
    R[Rule YAML] --> M
    D[Attendance JSON] --> M
    M -->|wages and days| E[Engine: evaluation and orchestration]
    E --> P[ExpressionParser]
    E --> V[RuleValidator: types and dependency order]
    E --> PI[PeriodIndex: complete periods]
    E -->|interval operations| I[IntervalSet]
    E -->|result rows and traces| M
    M --> O[JSON output]
    M -->|scenario results| SM
    SM --> C[Expected-value check]
```

## 2. Runtime sequence

```mermaid
sequenceDiagram
    actor User
    participant Main
    participant Menu as ScenarioMenu
    participant Engine
    participant Validator as RuleValidator
    participant Periods as PeriodIndex
    participant Intervals as IntervalSet
    User->>Main: Select scenario or provide file paths
    opt Scenario mode
        Main->>Menu: Load and select scenario
        Menu-->>Main: Config and input paths
    end
    Main->>Main: Read YAML rules and parse expressions via ExpressionParser
    Main->>Engine: Construct with wages
    Engine->>Validator: Validate types, scopes and dependency graph
    Validator-->>Engine: Ordered wages and expression types
    Main->>Main: Read and validate JSON days
    Main->>Intervals: Normalize attendance and expected window
    Main->>Engine: evaluate(days)
    Engine->>Periods: Index complete calendar periods
    loop Wages and complete periods in dependency order
        Engine->>Periods: Retrieve eligible periods
        Engine->>Intervals: Apply interval operations as needed
        Engine->>Engine: Compute duration and explanation once
    end
    Engine-->>Main: Result rows
    Main-->>User: JSON output
    opt Scenario mode
        Main->>Menu: checkExpected(scenario, results)
        Menu-->>User: Expected-value status
    end
```

## 3. Business rule dependency graph

The arrows show which values feed each calculation in `config/all-scenarios.yaml`.
Weekly attendance is calculated directly from the attendance source, rather than referencing the daily attendance wage.

```mermaid
flowchart TD
    A[Attendance intervals] --> B[Daily attendance minutes]
    A --> C[Outside expected window]
    W[Expected window] --> C
    B --> D[Daily overtime]
    T[Expected duration and weekday] --> D
    B --> S[Sunday work]
    H[Holiday flag and weekday] --> S
    B --> P[Public holiday work]
    H --> P
    A --> G[Gross weekly overtime]
    WT[Weekly threshold: 2400 min] --> G
    D --> Q[Daily overtime already accounted]
    G --> R[Remaining weekly overtime]
    Q --> R
```

Daily overtime = max(attendance − expected duration, 0) on configured weekdays.
Gross weekly overtime = max(total weekly attendance − threshold, 0).
Remaining weekly overtime = max(gross weekly overtime − accounted daily overtime, 0).

## Example B — reconciliation

| Value | Minutes |
|---|---:|
| Weekly attendance | 2760 |
| Weekly threshold | 2400 |
| Gross weekly overtime | 360 |
| Daily overtime already accounted | 120 |
| Remaining weekly overtime | 240 |

Source: `config/test-threshold.yaml`, `config/scenarios.yaml`, `README.md`.

## Reference and execution semantics

DAY wages produce one row per supplied date; WEEK and MONTH wages produce rows for complete Monday–Sunday weeks and calendar months. Incomplete edge periods are skipped; a configured period wage with no complete period fails explicitly. DAY references resolve at the current date. WEEK and MONTH references resolve at their period start; inside `sum`, a same-scope reference contributes on that start date only. Missing expected reference values raise an error instead of silently becoming zero. MONTH-to-WEEK and narrower-to-broader references remain unsupported.

`when`, `case`, `all` and `any` short-circuit at runtime, but all branches are statically validated. Explanations mark unevaluated arguments as `<skipped>`. The engine computes values and traces together, caches validated expression types, and indexes calendar periods once per evaluation.

## Supporting class diagram

```mermaid
classDiagram
    class Main {
      +main(args)
      +run(args, input, output, error, workingDirectory)
      +readWages(root)
      +readDays(root)
    }
    class ScenarioMenu {
      +load(file)
      +select(scenarios, input, output)
      +findByName(scenarios, name)
      +checkExpected(scenario, results, output)
    }
    class Engine {
      -types
      -byName
      -order
      +evaluate(days) List~Result~
    }
    class ExpressionParser {
      +parse(node) Expr
    }
    class RuleValidator {
      +validateAndSort() List~Wage~
    }
    class PeriodIndex {
      +complete(scope)
    }
    class Wage {
      +name
      +scope
      +expression
    }
    class Day {
      +date
      +attendance
      +expectedWindow
      +expectedMinutes
      +holiday
    }
    class Expr {
      <<sealed interface>>
    }
    class Source
    class Ref
    class Literal
    class Call
    class IntervalSet {
      +intervals()
      +duration()
      +union(other)
      +intersect(other)
      +minus(other)
    }
    class Result {
      +name
      +scope
      +start
      +end
      +minutes
      +explanation
    }
    Main --> ScenarioMenu : selects named run
    Main --> Engine : loads rules and evaluates days
    Engine ..> ExpressionParser : parses
    Engine ..> RuleValidator : validates
    Engine ..> PeriodIndex : indexes periods
    Engine o-- Wage
    Engine o-- Day
    Wage --> Expr
    Expr <|.. Source
    Expr <|.. Ref
    Expr <|.. Literal
    Expr <|.. Call
    Day --> IntervalSet
    Engine --> Result : returns
    ScenarioMenu ..> Result : checks totals
```

## Runtime assumptions

Attendance intervals use integer minutes from `00:00` through `24:00`, are half-open, and cannot cross midnight. Dates have no time-zone conversion. Input must contain consecutive calendar dates. Jackson JSON and YAML parsers reject duplicate keys; schema readers reject unknown fields.
