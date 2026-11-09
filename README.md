# R4 Questionnaire live validator

Spring Boot application that validates **FHIR R4 `Questionnaire`** JSON with HAPI FHIR and shows the
problems live in a Monaco editor.

A document goes through four stages. A stage that finds errors stops the run, because the later
stages would only add knock-on errors.

1. **JSON syntax** (`JsonSyntaxChecker`): reports every syntax error, not only the first.
2. **FHIR parsing** (`CollectingParserErrorHandler`): unknown elements, wrong JSON types, invalid values.
3. **Instance validation** (HAPI `FhirInstanceValidator`): a `ValidationSupportChain` with the packaged
   IGs, `DefaultProfileValidationSupport`, `InMemoryTerminologyServerValidationSupport`,
   `CommonCodeSystemsTerminologyService`, and optionally `RemoteTerminologyServiceValidationSupport`.
4. **Authoring-time checks** that HAPI does not do, one class each:

   | Class | Checks |
   |---|---|
   | `ExpressionFhirPathValidator` | Embedded `text/fhirpath` (and implied-FHIRPath strings): `IFhirPath.parse`, variable self-reference, unknown `linkId` literals, undeclared `%` variables. `text/cql`, `application/x-fhir-query` and SDC-defined functions (`weight()`, `ordinal()`, `answers()`, `sum()`) are reported as informational skips, not compiled. |
   | `MonitoringExpressionUxValidator` | Scoring `calculatedExpression` on a non-numeric item, circular or impossible `enableWhen`, `enableWhen` on a display item, `readOnly` items without a value source. |
   | `ObservationExtractValidator` | Observation-extract items without a code, unit or category; `unitOption` / `unitValueSet` on non-quantity items; component/member panels without distinct codes. |
   | `RangeAndUnitSafetyValidator` | `minValue`/`maxValue`/slider consistency, unresolvable `unitValueSet` / `answerValueSet`, regex syntax, UCUM units, unit dimension and physiological bounds for vital signs (`clinical-safety/vitals-bounds.tsv`), hidden required items. |
   | `CodingTrendabilityValidator` | Requires a stable `item.code` on value-producing questions when monitoring intent is present (error with observation extract / link-period or scoring `calculatedExpression`, warning with `url`+`version` alone), rejects example / incomplete Codings when present, and requires `ordinalValue` / `itemWeight` on choice options referenced by a scoring `calculatedExpression`. |
   | `TypeConsistencyValidator` | `answerOption`, `initial`, `enableWhen` answers and `minValue`/`maxValue` agree with `item.type`; multiple `initialSelected` needs `repeats`. |

Pulls **published** HAPI artifacts from Maven Central — no full HAPI source build required. Set `hapi.fhir.version` in `pom.xml` to pin a release (currently 8.8.1, Java 21).

## Code layout

Everything is under `src/main/java/ca/uhn/fhir/questionnairevalidator/`.

| Where | What |
|---|---|
| `web/QuestionnaireValidationController` | The two REST endpoints. |
| `service/QuestionnaireValidationService` | Runs the four stages above; start reading here. |
| `service/*Validator` | The authoring-time checks. To add a check, add a rule method to the matching validator, or add a new validator and call it from `QuestionnaireValidationService.authoringIssues`. |
| `service/ValidatorSupport`, `ItemSite`, `ExtensionUrls` | Helpers the validators share: issue creation, the item walk, extension URLs. |
| `service/JsonElementLocator` | Turns a FHIRPath-like location into a line and column of the submitted JSON. |
| `service/InvariantLocationEnricher`, `IssueDeduplicator` | Post-processing of HAPI's issues: better positions, no duplicates. |
| `service/TerminologyServerService`, `config/` | Terminology server presets and allow-list, HAPI bean setup, IG package loading. |
| `src/main/resources/static/` | The UI: `index.html`, `styles.css`, `app.js` (editor and issue list), `issue-locator.js` (maps an issue to a range in the editor). |

## FHIR packages

SDC 4.0.0 and its declared dependencies live in `src/main/packages/*.tgz` and are copied to `classpath:packages/` at build time. Versions are pinned; see `src/main/packages/README.md` before changing them. Delete `target/` after changing packages, stale copies stay on the classpath.

## Run

```bash
mvn spring-boot:run
```

Open `http://localhost:8080/`.

Remote terminology is **opt-in** from the UI (default: local only). Presets and allowed hosts are configured in `application.properties` (`validator.terminology.*`). One validator is cached per terminology target.

## API

`GET /api/terminology-servers` — preset servers (`id`, `label`, `url`).

`POST /api/validate-questionnaire?terminologyServer=none|tx-fhir-org-r4&terminologyUrl=`

- **Body:** raw JSON for a `Questionnaire` resource (`Content-Type: application/json`).
- **Query:** `terminologyServer` (preset id) and/or `terminologyUrl` (custom https URL on an allowlisted host). Omit both / use `none` for local-only.
- **Response:** `{ "ok": boolean, "issues": [ { "severity", "message", "line", "column", "location" } ] }`

## UI

Monaco editor (CDN) with debounced validation, terminology server picker, `AbortController` cancellation, optional “validate on blur”, and a 2 MiB client-side size guard. JSON syntax errors are found on the server (`JsonSyntaxChecker`), not with `JSON.parse` in the browser, so that every syntax error is reported and not only the first.

## Tests

```bash
mvn test
```

Corpus tests: each directory under `src/test/resources/` holds fixtures plus an `expectations.tsv`. `valid/` is the negative control, `known-gaps/` lists flaws the validator deliberately accepts.

## Evaluation

```bash
mvn test -Dtest=EvaluationReportTest -Devaluation=true -Dsurefire.failIfNoSpecifiedTests=false
```

Replays every fixture and the 34 SDC 4.0.0 example Questionnaires, writes `target/evaluation-report.md` with coverage per category, false positives and latency.
