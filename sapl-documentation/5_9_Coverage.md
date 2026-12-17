---
layout: default
title: Coverage
parent: Testing SAPL Policies
nav_order: 309
---

## Coverage

Tests verify that policies behave correctly for specific scenarios, but they do not show which parts of a policy were actually exercised. Coverage analysis closes this gap. It tracks which branches of policy sets, policies, conditions, for-expressions, and enforced schemas the tests took and highlights what remains untested.

### Coverage Metrics

An enforced schema, condition, for-expression, policy or policy set is covered when the tests took each of its branches (see [What Is Counted](#what-is-counted)). A document is hit when it returned its own effect at least once.

| Metric                         | Description                                                                                                  |
|--------------------------------|--------------------------------------------------------------------------------------------------------------|
| Document Hit Ratio             | Percentage of policy documents, policies and policy sets alike, that were hit                                |
| Overall Coverage Ratio         | Percentage of all enforced schemas, conditions, for-expressions, policies and policy sets that are covered   |
| Schema Coverage Ratio          | Percentage of enforced schemas that are covered                                                              |
| Condition Coverage Ratio       | Percentage of conditions that are covered                                                                    |
| For-Expression Coverage Ratio  | Percentage of for-expressions that are covered                                                               |
| Policy Coverage Ratio          | Percentage of policy decisions that are covered                                                              |
| Policy Set Coverage Ratio      | Percentage of policy set decisions that are covered                                                          |
| Branch Coverage Ratio          | Percentage of all branches that the tests took                                                               |

A metric with nothing to count, such as the Schema Coverage Ratio of documents without enforced schemas, is `100`.

### What Is Counted

Every enforced schema, condition and for-expression, and the decision of every policy and policy set, has branches, the ways its evaluation can go. The tests have to take each branch at least once for it to be covered:

| Kind            | Branches                                                                                                                                                                                                                                                                                        |
|-----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Enforced schema | `true` (accepted) and `false` (refused)                                                                                                                                                                                                                                                         |
| Condition       | `true` and `false`. A condition known when compiling, such as `true;`, only its value                                                                                                                                                                                                           |
| For-expression  | `true` and `false`                                                                                                                                                                                                                                                                              |
| Policy          | Its effect, and `NOT_APPLICABLE` if it has conditions or an enforced schema                                                                                                                                                                                                                     |
| Policy set      | The effect of each of its policies, `NOT_APPLICABLE` if it has a for-expression or an enforced schema, and the result of its default decision (`NOT_APPLICABLE` for `abstain`) if each of its policies can be not applicable. A default decision that no subscription can reach is not required |

Errors of expressions and `INDETERMINATE` of documents are counted and shown in the reports, but no item has to produce them. A policy set with `errors abstain` that returns `NOT_APPLICABLE` only after an error does not have to produce `NOT_APPLICABLE` either.

The decision of a document counts the vote of the document itself, not the decision of the PDP. A policy that permits while another policy makes the PDP deny still returned its effect.

### CLI Coverage

The `sapl test` command collects coverage data, generates reports, and optionally enforces minimum thresholds. When a threshold is not met, the command exits with code `4`. This makes `sapl test` a quality gate for policy code in any CI pipeline.

Run tests with coverage thresholds:

```bash
sapl test --dir ./policies --document-hit-ratio 100 --overall-coverage-ratio 70
```

#### Options

| Option                            | Default            | Description                                     |
|-----------------------------------|--------------------|-------------------------------------------------|
| `--document-hit-ratio`            | `0`                | Required Document Hit Ratio (0-100)             |
| `--overall-coverage-ratio`        | `0`                | Required Overall Coverage Ratio (0-100)         |
| `--schema-coverage-ratio`         | `0`                | Required Schema Coverage Ratio (0-100)          |
| `--condition-coverage-ratio`      | `0`                | Required Condition Coverage Ratio (0-100)       |
| `--for-expression-coverage-ratio` | `0`                | Required For-Expression Coverage Ratio (0-100)  |
| `--policy-coverage-ratio`         | `0`                | Required Policy Coverage Ratio (0-100)          |
| `--policy-set-coverage-ratio`     | `0`                | Required Policy Set Coverage Ratio (0-100)      |
| `--branch-coverage-ratio`         | `0`                | Required Branch Coverage Ratio (0-100)          |
| `--html` / `--no-html`            | `--html`           | Generate an HTML coverage report                |
| `--sonar` / `--no-sonar`          | `--no-sonar`       | Generate a SonarQube-compatible XML report      |
| `--output`                        | `./sapl-coverage`  | Output directory for coverage data and reports  |

A threshold of `0` disables the check. Any value from `1` to `100` enforces that minimum.

#### Exit Codes

| Code | Meaning                                                   |
|------|-----------------------------------------------------------|
| `0`  | All tests passed and quality gate met (if configured)     |
| `1`  | Error during test execution (I/O, parse errors)           |
| `2`  | Invalid command line                                      |
| `3`  | One or more tests failed                                  |
| `4`  | Tests passed but coverage is below the required threshold |

#### Reports

Coverage data is written to `<output>/coverage.ndjson` during test execution. Depending on the report options, the command also produces:

- **HTML report** in `<output>/html/` with every metric on its overview page and line-level coverage highlighting per policy file. A line is green when the tests took each branch on it, yellow when they took some, and red when they took none. Hovering over a marked line shows each condition, for-expression, schema, policy or policy set on it with the branches taken and the count of each result, for example `Condition, 1 of 2 branches: true 3, false 0, error 2`
- **SonarQube report** in `<output>/sonar/sonar-generic-coverage.xml`

#### SonarQube Integration

Generate a SonarQube-compatible report and point SonarQube at the output:

```bash
sapl test --dir ./policies --sonar --output ./sapl-coverage
```

Add the report path to your SonarQube configuration:

```
sonar.coverageReportPaths=sapl-coverage/sonar/sonar-generic-coverage.xml
```

The generated report uses SonarQube's generic test coverage format, which is supported by all SonarQube editions. Each branch counts as one branch of its line.

### Maven Plugin

For Java projects, the SAPL Maven plugin integrates coverage into the build lifecycle. It collects coverage data during test execution, generates reports, and optionally enforces minimum thresholds. When a threshold is not met, the build fails. This makes the plugin a quality gate alongside `mvn verify`.

```xml
<plugin>
    <groupId>io.sapl</groupId>
    <artifactId>sapl-maven-plugin</artifactId>
    <version>${sapl.version}</version>
    <configuration>
        <documentHitRatio>100</documentHitRatio>
        <overallCoverageRatio>70</overallCoverageRatio>
        <enableHtmlReport>true</enableHtmlReport>
        <enableSonarReport>false</enableSonarReport>
        <failOnDisabledTests>true</failOnDisabledTests>
    </configuration>
    <executions>
        <execution>
            <id>coverage</id>
            <goals>
                <goal>enable-coverage-collection</goal>
                <goal>report-coverage-information</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

#### Configuration Parameters

| Parameter                    | Default | Description                                       |
|------------------------------|---------|---------------------------------------------------|
| `documentHitRatio`           | `0`     | Required Document Hit Ratio (0-100)               |
| `overallCoverageRatio`       | `0`     | Required Overall Coverage Ratio (0-100)           |
| `schemaCoverageRatio`        | `0`     | Required Schema Coverage Ratio (0-100)            |
| `conditionCoverageRatio`     | `0`     | Required Condition Coverage Ratio (0-100)         |
| `forExpressionCoverageRatio` | `0`     | Required For-Expression Coverage Ratio (0-100)    |
| `policyCoverageRatio`        | `0`     | Required Policy Coverage Ratio (0-100)            |
| `policySetCoverageRatio`     | `0`     | Required Policy Set Coverage Ratio (0-100)        |
| `branchCoverageRatio`        | `0`     | Required Branch Coverage Ratio (0-100)            |
| `enableHtmlReport`           | `true`  | Generate an HTML coverage report                  |
| `enableSonarReport`          | `false` | Generate a SonarQube-compatible XML report        |
| `failOnDisabledTests`        | `true`  | Fail the build if tests are skipped               |
| `coverageEnabled`            | `true`  | Enable or disable coverage collection             |

The parameters `policyHitRatio` and `policySetHitRatio` are replaced by `documentHitRatio`, and `policyConditionHitRatio` by `overallCoverageRatio`. A build that still sets one of them fails with a hint to its replacement.

#### Plugin Goals

The plugin provides two goals that should be executed together:

| Goal                          | Phase                  | Description                                                  |
|-------------------------------|------------------------|--------------------------------------------------------------|
| `enable-coverage-collection`  | `process-test-classes` | Cleans the coverage output directory before tests run        |
| `report-coverage-information` | `verify`               | Reads coverage data, generates reports, validates thresholds |

#### Coverage Output

Coverage data is written to `target/sapl-coverage/coverage.ndjson` during test execution. The report goal reads this data and produces:

- **HTML report** in `target/sapl-coverage/html/` with line-level coverage highlighting per policy file, as described for the CLI
- **SonarQube report** in `target/sapl-coverage/sonar/sonar-generic-coverage.xml` (when enabled)

#### SonarQube Integration

To import SAPL coverage into SonarQube, enable the SonarQube report and configure the import path:

```xml
<configuration>
    <enableSonarReport>true</enableSonarReport>
</configuration>
```

Add the report path to your SonarQube configuration:

```
sonar.coverageReportPaths=target/sapl-coverage/sonar/sonar-generic-coverage.xml
```
