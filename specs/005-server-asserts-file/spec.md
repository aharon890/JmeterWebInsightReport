# Feature Specification: The server asserts in a file of their own

**Feature Branch**: `feat/005-server-asserts-file`

**Created**: 2026-12-08

**Status**: Approved by the owner on 2026-12-08 ("Go: build 1a"), as iteration 1a of the workspace's one-convention
plan (`tmp/project-convention/plan.md` in the jPlugins workbook, decisions C2, C3 and C9). The setting's name,
`serverasserts`, is the owner's choice of the same day.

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
   judged, in a sentence naming both files. WIR does not choose between two definitions.
3. **Given** the server asserts file holds keys besides `serverMetrics` (`$schema`, `version` and `_comment` aside),
   **Then** they are not read, and a console warning names them.
4. **Given** the client file cannot be read, **Then** the server asserts file is still read and judged (C2).
5. The server asserts file is never auto-detected.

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
- **FR-005**: The page is unchanged: it edits and downloads one combined document (iteration 1b gives each file its
  own download).
- **FR-006**: No published local path: a server-file problem names the path as it was given.

## Success Criteria

- **SC-001**: G14 equals G4 (R06), with no re-accepted golden other than G14's own.
- **SC-002**: Unit tests for each path and each case of User Story 2; one config scenario (C45) runs a real JMeter
  with the property on the listener path and on `-g`.
- **SC-003**: `mvn test`, sanity and the full regression green.
- **SC-004**: The docs name the property where `webinsight.report.annotations` is documented.
