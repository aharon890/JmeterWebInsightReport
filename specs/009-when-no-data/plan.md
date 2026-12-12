# Plan: `whenNoData`

1. Vectors first: cases in `server-parity-vectors.json` with a new expect key `decidedBy` (the whole sentence, or
   absent = must be null). All three runners (`ServerParityTest`, `js-unit/server-parity.test.js`,
   `playwright/tests/server-parity.spec.ts`) check it on every case; red on both sides.
2. Java: bean field, mapper read and refusal, `ServerKpi.whenNoData()`, `KpiResult.decidedBy()` and
   `readAsNoData(...)`, the evaluator's two NO DATA arms, the JSON declaration key and the page-only `decidedBy`, JUnit.
3. Page: `kpiFromJson` reads it (the key rides `extra`, so every Save writes it as the file wrote it), the
   mirror's two NO DATA arms (`verdictBeforePoints` for NO_MATCH, `evaluateOne` for NO_VALUE), `bakedOf`, `rowReason`.
4. Schema both copies; the onMissing sentence in Java, report.js and its vector.
5. Tests beside the vectors: `CiCdJsonSerializerTest` (declaration key, no reason), `JunitXmlWriterTest` (FAIL
   message, PASS), a js-unit round trip (Save keeps the key), a browser spec on E26 is not needed: no fixture changes.
6. Version 4.11.0. `mvn test`, js-unit, goldens (unchanged), sanity.
