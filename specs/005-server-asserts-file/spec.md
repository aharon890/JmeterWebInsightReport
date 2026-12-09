# Feature Specification: The server asserts in a file of their own

**Feature Branch**: `feat/005-server-asserts-file`

**Created**: 2026-12-08

**Status**: Approved by the owner on 2026-12-08 ("Go: build 1a"), as iteration 1a of the workspace's one-convention
plan (`tmp/project-convention/plan.md` in the jPlugins workbook, decisions C2, C3 and C9). The setting's name,
`serverasserts`, is the owner's choice of the same day.

Iteration 1b (User Story 3, FR-007 to FR-012), approved by the owner on 2026-12-08 ("Go: build 1b"): each tab saves its
own file, under fixed names ("Fixed names": `report-annotations.json` and `server-asserts.json`; the message after a
save names the run's own file to replace). Not in 1b: "Open file..." on the Server tab.

**Input**: the owner's decisions of 2026-12-08: client and server metrics stay separate, "each gets their own flow and
development cycle and should not affect one another" (C2); each runner names its client asserts file and its server
asserts file (C3); the work goes in small iterations, tested and shown before the next one (C9).

## Why

A run's asserts are one document today: the client `assertions` and the `serverMetrics` block, through
`webinsight.report.annotations`. A project that keeps its client and server asserts in two files has to merge them
before every run, with a script of its own (both test beds do, with `server-metrics.mjs merge`). WIR should read the
two files itself.

## User Story 1 - A run is judged from a client file and a server file (Priority: P1)

**Independent Test**: golden G14, G4's `gate-server.json` given as two files, writes G4's `.json`, `.xml` and server
chart data.

**Acceptance Scenarios**:

1. **Given** `webinsight.report.annotations` names a file with client asserts and `webinsight.report.serverasserts`
   names a file whose `serverMetrics` block declares server asserts, **When** a report is built on any path (the
   listener, `jmeter -g`, the panel's Rebuild button, `build-report --serverasserts`), **Then** the run is judged
   exactly as if the block were in the annotations file, `requiresLoad` and `divideBy` across the two files included.
2. **Given** the server data is a CSV collected in-process (`jmeter -g`, the Rebuild button, `build-report`),
   **Then** the collection reads the server asserts file.
3. **Given** only `webinsight.report.annotations`, with or without a `serverMetrics` block, **Then** nothing changes.
4. **Given** the listener panel, **Then** a "Server Asserts File:" field under "Annotations File:" names the file;
   `-Jwebinsight.report.serverasserts` overrides it.

## User Story 2 - A wrong server file costs the server side only, and says so (Priority: P1)

**Acceptance Scenarios**:

1. **Given** the server asserts file is missing, is not JSON, is not an object, has no `serverMetrics` block, or has
   a block that does not bind, **Then** the server side is not judged and one server finding says which file and
   why; the client asserts are judged as usual; the exit code changes only under
   `webinsight.report.server.failonerror` (decision B).
2. **Given** the annotations file also declares a non-empty `serverMetrics` block, **Then** the server side is not
   judged, in a sentence naming both files. WIR does not choose between two definitions. *Amended 2026-12-09 (perf
   hub's owner, A29: client and server managed apart): the server asserts file wins. The annotations file's block is
   not read, a warning names it, and the server side is judged from the server file only (golden G16).*
3. **Given** the server asserts file holds keys besides `serverMetrics` (`$schema`, `version` and `_comment` aside),
   **Then** they are not read, and a console warning names them.
4. **Given** the client file cannot be read, **Then** the server asserts file is still read and judged (C2).
5. The server asserts file is never auto-detected.

## User Story 3 - Each tab saves its own file (Priority: P1, iteration 1b)

**Acceptance Scenarios**:

1. **Given** a report of a run that read a server asserts file, **When** the Asserts tab's Download (or *Download to
   apply*, *Copy file*, the Notes tab's *Save Annotations*) is used, **Then** it writes `report-annotations.json`: every
   key of the document but `serverMetrics`.
2. **Given** the same report, **When** the Server tab's Download is used, **Then** its button reads "Download
   server-asserts.json" and it writes `server-asserts.json`: `$schema` first, the server file's own keys in its order,
   then the `serverMetrics` block, drafts included.
3. **Given** either save, **Then** the message after it names the file to replace by its bare name (the file this run
   read) and the property that reads it.
4. **Given** an edit, **Then** it counts on its own tab's unsaved pill only, and the Asserts tab's draft banner says a
   server edit is saved from the Server tab.
5. **Given** Open file... on the Asserts tab, **Then** the opened file replaces the client part only: its `serverMetrics`
   block, if any, is left out and the message says so; the server asserts stay what the page holds.
6. **Given** the server file could not be read or is not one object, **Then** the Server tab's Download is off and
   says why; **given** both files declared server asserts, **Then** both Downloads are off. *Amended 2026-12-09 (A29):
   only the Asserts tab's Download is off, since saving the annotations file would drop the block the run did not
   read; the Server tab's saves the server file.*
7. **Given** a report of a run that read one file, **Then** every save writes the one combined file, as before.
8. **Given** the two files saved from the page, **When** the next run reads them, **Then** it judges as the page showed
   (C46).

## Requirements

- **FR-001**: One reading point: `AnnotationLoader.read(annotations, serverAsserts)`, used by the generator. The
  result is one document, so everything downstream (gate, page, JSON, JUnit) is unchanged.
- **FR-002**: `ReportConfiguration.serverAssertsFile`, set on every path: the listener (property, then the panel
  field), the exporter (property, then the listener's resolved one in the same JVM,
  `webinsight.report.resolved.serverasserts`), the Rebuild button (property, then the field, as the run read it when
  unchanged), `build-report --serverasserts`.
- **FR-003**: The in-process CSV collection hands `wir-collect` the server asserts file when one is named, else the
  annotations file, as today.
- **FR-004**: `PropertyCheck` knows `webinsight.report.serverasserts` (and checks it as a path) and the resolved
  name; the NEXT line names the property when it is set.
- **FR-005**: (1a) The page is unchanged: it edits and downloads one combined document. Superseded for two-file runs
  by FR-007 to FR-012.
- **FR-006**: No published local path: a server-file problem names the path as it was given.
- **FR-007**: Java tells the page a run read two files, `chartData.assertsFiles`: both files' bare names, the server
  file's own top-level keys verbatim, and a refusal per file. A one-file run gets no key. The page takes the mode from
  that key only.
- **FR-008**: The page keeps one document (`WIR.document.text()` is the whole); each Download cuts its own file from
  it. The client file never holds `serverMetrics`; the server file holds only its own keys and `serverMetrics`.
- **FR-009**: Each tab's unsaved pill, the draft banner and the Open file conflict count their own file's changes.
- **FR-010**: Open file... on a two-file page takes the opened file's client part, and checks only that part.
- **FR-011**: The Server tab's Download is refused where the server file was unreadable or not an object, and both
  where both files declared server asserts (amended 2026-12-09, A29: only the Asserts tab's, where the annotations
  file still holds a `serverMetrics` block the run did not read). A missing server file, or one with no block, can be saved.
- **FR-012**: The Edit document... title names both files; the interim page's route to a report with server data names
  `webinsight.report.serverasserts` (or `--serverasserts`).

## Success Criteria

- **SC-001**: G14 equals G4 (R06), with no re-accepted golden other than G14's own.
- **SC-002**: Unit tests for each path and each case of User Story 2; one config scenario (C45) runs a real JMeter
  with the property on the listener path and on `-g`.
- **SC-003**: `mvn test`, sanity and the full regression green.
- **SC-004**: The docs name the property where `webinsight.report.annotations` is documented.
- **SC-005** (1b): Java unit tests for `assertsFiles`; js-unit for the two file texts, counts, refusals and route; a
  browser spec over E26's two-file page; C46, the round trip; the existing save specs green on one-file pages.
