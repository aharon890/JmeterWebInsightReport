import { test, expect, type Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';

/*
 * The verdict states no file reaches (M-WIR-BEHAVIOUR-01): the docs' decision table, one row a case.
 *
 * Each row is what a run declared and what was judged, and the docs say for each what the header's badge and server
 * chip read, the CI/CD JSON's status and serverStatus, the JUnit file's suites and outcomes, the exit code and the
 * console's markers. The table below is written by hand from the docs (each entry names its lines) and from the
 * inputs' own limits against plain.jtl's figures, worked out from the file and not by WIR: products p95 182, checkout
 * p95 608, search mean 211.4, the whole run's error rate 2.08 % and throughput 24.76/s over 1200 samples; the server
 * payload's `up` reads 1 to 50, 48 points judged. Nothing here is read from WIR's output to decide what is right.
 *
 * E34 (run-all-tests.sh) builds every row's page from committed inputs under the DEFAULT flags, so its exit code is a
 * pipeline's; the committed goldens (run-goldens.sh, R06) of the same inputs are held to the same JSON and JUnit.
 * The browser reads each page's badge and chip as a reader is shown them.
 *
 * Where the docs disagree, the newer text is the oracle: FEATURES and spec 011 say a client gate that judged nothing
 * reads ASSERTS NOT JUDGED beside judged server asserts (Tutorial 01:127 and 13:314-316 say SERVER ASSERTS ONLY), and
 * FEATURES says a LOW_COVERAGE is a JUnit <skipped> (Tutorial 11:924 says <failure>). Both are a candidate, not a test.
 *
 * Every check is a pure function returning a list of differences, and passes on an empty one. The planted faults at
 * the end hand each check a copy with one word, status, outcome or exit code changed, and demand it is found.
 */

const ROOT = path.resolve(__dirname, '..', '..', '..');
const E34 = path.join(ROOT, 'test-results', 'E34');
const EXPECTED = path.join(ROOT, 'test-plans', 'goldens', 'expected');

type Outcome = 'pass' | 'failure' | 'skipped' | 'out' | 'not-failure';
type Suites = Record<string, Record<string, Outcome>>;

type Row = {
  id: string;                          // the E34 case: E34/<id>/E34-<id>.html; r01 is E34's own page
  row: number;                         // the decision table's row (inventory 5b: WIR-R-020 is row 1)
  what: string;
  docs: string;                        // where the expected words come from
  golden?: string;                     // the committed golden of the same inputs
  badge: string;
  chip: string | null;                 // null: no chip
  chipState?: string;
  status: string;
  serverStatus: string | null;         // null: the key is absent
  serverData: string | null;           // serverData.state; null: no serverData
  gate: string | null;                 // gate.status; null: no gate block
  samples: number;
  tool?: string;
  rules?: Record<string, string>;      // client rule id: STATUS, NOT_JUDGED or NOT_JUDGED/<reason>
  components?: Record<string, string>; // component id: status
  asserts?: Record<string, string>;    // server assert id: as rules
  reasons?: Record<string, string>;    // server assert id: text its reason holds
  labels?: Record<string, string>;     // component id: label
  untyped?: string[];                  // components with no type
  noNumber?: string[];                 // server asserts whose actual is null
  errorFinding?: boolean;              // an ERROR finding; undefined: not checked
  junit: Suites;                       // '' the sampler suite, else '<testName> - <key>'
  exit: number;
  has: string[];                       // console text it prints
  hasNot: string[];
};

const OK = 'WEB-INSIGHT-REPORT: OK';
const CONFIG = 'WEB-INSIGHT-REPORT: CONFIG ERROR';
const SNJ = 'WEB-INSIGHT-REPORT: SERVER NOT JUDGED';
const NEXT = 'WEB-INSIGHT-REPORT: NEXT';
const AF = 'WEB-INSIGHT-REPORT: ASSERT FAIL';
const EXIT1 = 'WEB-INSIGHT-REPORT: exiting 1 because';
const EXIT_ERROR = EXIT1 + ' webinsight.report.failonerror=true';
const EXIT_ASSERT = EXIT1 + ' webinsight.report.failonassert=true';
const EXIT_SERVER = EXIT1 + ' webinsight.report.server.failonerror=true';
const CLEAN = [CONFIG, SNJ, AF, EXIT1];

const SAMPLERS: Record<string, Outcome> = {
  'GET /api/products': 'not-failure', 'POST /api/checkout': 'not-failure', 'GET /api/search': 'not-failure',
};
const CHECKOUT_FAILS: Record<string, Outcome> = { ...SAMPLERS, 'POST /api/checkout': 'failure' };

/* ================================================================== the decision table, from the docs */

const ROWS: Row[] = [
  {
    id: 'r01', row: 1, what: 'no client rule, no server assert', golden: 'G1',
    docs: 'FEATURES:500-503 (NO ASSERTS DECLARED, UNKNOWN), 510-512, 1155, 1211; Tutorial 01:122',
    badge: 'NO ASSERTS DECLARED', chip: null, status: 'UNKNOWN', serverStatus: null, serverData: null, gate: null,
    samples: 1200, errorFinding: false, junit: { '': SAMPLERS }, exit: 0, has: [OK], hasNot: CLEAN,
  },
  {
    id: 'r02', row: 2, what: 'client rules all PASS', golden: 'G20',
    docs: 'FEATURES:510-512, 1154-1155, 1211-1212; Tutorial 11:794-821; README:202',
    badge: 'ASSERTS PASS', chip: null, status: 'PASS', serverStatus: null, serverData: null, gate: 'PASS', samples: 1200,
    rules: { 'products-p95-passes': 'PASS', 'checkout-p95-passes': 'PASS', 'search-mean-passes': 'PASS', 'run-error-rate-passes': 'PASS' },
    errorFinding: false,
    junit: { '': SAMPLERS, assertions: { 'products-p95-passes': 'pass', 'checkout-p95-passes': 'pass', 'search-mean-passes': 'pass', 'run-error-rate-passes': 'pass' } },
    exit: 0, has: [OK, 'Asserts: PASS -'], hasNot: CLEAN,
  },
  {
    id: 'r03', row: 3, what: 'client rules, the worst a WARN', golden: 'G21',
    docs: 'FEATURES:510-512, 1155; Tutorial 11:879-880 (a warning is <system-out>)',
    badge: 'ASSERTS WARNING', chip: null, status: 'WARN', serverStatus: null, serverData: null, gate: 'WARN', samples: 1200,
    rules: { 'products-p95-warns': 'WARN', 'checkout-p95-passes': 'PASS', 'search-mean-passes': 'PASS', 'run-error-rate-warns': 'WARN' },
    errorFinding: false,
    junit: { '': SAMPLERS, assertions: { 'products-p95-warns': 'out', 'checkout-p95-passes': 'pass', 'search-mean-passes': 'pass', 'run-error-rate-warns': 'out' } },
    exit: 0, has: [OK, 'Asserts: WARN -'], hasNot: CLEAN,
  },
  {
    id: 'r04', row: 4, what: 'a client FAIL', golden: 'G22',
    docs: 'FEATURES:1148-1150 and 1154 (a FAIL exits 0 unless failonassert), 1201-1203; Tutorial 11:917-918',
    badge: 'ASSERTS FAIL', chip: null, status: 'FAIL', serverStatus: null, serverData: null, gate: 'FAIL', samples: 1200,
    rules: { 'products-p95-passes': 'PASS', 'checkout-p95-fails': 'FAIL', 'run-error-rate-passes': 'PASS' },
    errorFinding: false,
    junit: { '': CHECKOUT_FAILS, assertions: { 'products-p95-passes': 'pass', 'checkout-p95-fails': 'failure', 'run-error-rate-passes': 'pass' } },
    exit: 0, has: [OK, 'Asserts: FAIL -'], hasNot: CLEAN,
  },
  {
    id: 'r04-failonassert', row: 4, what: 'a client FAIL under failonassert=true',
    docs: 'FEATURES:1154, 1184-1185',
    badge: 'ASSERTS FAIL', chip: null, status: 'FAIL', serverStatus: null, serverData: null, gate: 'FAIL', samples: 1200,
    rules: { 'products-p95-passes': 'PASS', 'checkout-p95-fails': 'FAIL', 'run-error-rate-passes': 'PASS' },
    errorFinding: false,
    junit: { '': CHECKOUT_FAILS, assertions: { 'products-p95-passes': 'pass', 'checkout-p95-fails': 'failure', 'run-error-rate-passes': 'pass' } },
    exit: 1, has: [OK, 'Asserts: FAIL -', AF, EXIT_ASSERT], hasNot: [CONFIG, SNJ],
  },
  {
    id: 'r05', row: 5, what: 'client rules declared, none judged (no match, disabled)', golden: 'G19',
    docs: 'FEATURES:500-501, 510-512, 1155; Tutorial 01:123-126; Tutorial 11:882-884 (a rule that decided nothing is <skipped>)',
    badge: 'ASSERTS NOT JUDGED', chip: null, status: 'NOT_EVALUATED', serverStatus: null, serverData: null, gate: 'NOT_EVALUATED', samples: 1200,
    rules: { 'not-in-this-run': 'NOT_JUDGED/NO_MATCH', 'switched-off': 'NOT_JUDGED/DISABLED' },
    errorFinding: false,
    junit: { '': SAMPLERS, assertions: { 'not-in-this-run': 'skipped', 'switched-off': 'skipped' } },
    exit: 0, has: [OK, 'Asserts: NOT JUDGED -'], hasNot: CLEAN,
  },
  {
    id: 'r05v', row: 5, what: 'a client rule this run cannot answer (connect time, the column not saved)', golden: 'G23',
    docs: 'Tutorial 10:298 (NO_VALUE: a JTL column the test did not write); Tutorial 11:882-884; FEATURES:1155',
    badge: 'ASSERTS NOT JUDGED', chip: null, status: 'NOT_EVALUATED', serverStatus: null, serverData: null, gate: 'NOT_EVALUATED', samples: 1200,
    rules: { 'products-connect-time': 'NOT_JUDGED/NO_VALUE' },
    errorFinding: false,
    junit: { '': SAMPLERS, assertions: { 'products-connect-time': 'skipped' } },
    exit: 0, has: [OK, 'Asserts: NOT JUDGED -'], hasNot: CLEAN,
  },
  {
    id: 'r05s', row: 5, what: 'client rules that judged nothing beside judged server asserts', golden: 'G24',
    docs: 'FEATURES:510-512 and spec 011:106-107 (ASSERTS NOT JUDGED, also beside judged server asserts); FEATURES:514-516',
    badge: 'ASSERTS NOT JUDGED', chip: 'Server PASS', status: 'NOT_EVALUATED', serverStatus: 'PASS', serverData: 'COLLECTED', gate: 'NOT_EVALUATED', samples: 1200,
    rules: { 'not-in-this-run': 'NOT_JUDGED/NO_MATCH', 'switched-off': 'NOT_JUDGED/DISABLED' },
    components: { kafka: 'PASS' }, asserts: { 'kafka-up-max-passes': 'PASS' },
    errorFinding: false,
    junit: { '': SAMPLERS, assertions: { 'not-in-this-run': 'skipped', 'switched-off': 'skipped' }, kafka: { 'kafka-up-max-passes': 'pass' } },
    exit: 0, has: [OK, 'Asserts: NOT JUDGED -', 'Server kafka: PASS -'], hasNot: CLEAN,
  },
  {
    id: 'r06', row: 6, what: 'a client PASS beside six INVALID_RULE', golden: 'G3',
    docs: 'FEATURES:1131-1150 and 1156 (INVALID_RULE exits 1, a config error is not a verdict), 1180, 1185; Tutorial 11:882-884',
    badge: 'ASSERTS PASS', chip: null, status: 'PASS', serverStatus: null, serverData: null, gate: 'PASS', samples: 1200,
    rules: {
      'half-readable-band': 'NOT_JUDGED/INVALID_RULE', 'unreachable-band': 'NOT_JUDGED/INVALID_RULE', 'retired-observe': 'NOT_JUDGED/INVALID_RULE',
      'retired-onmissing': 'NOT_JUDGED/INVALID_RULE', 'retired-outside-operator': 'NOT_JUDGED/INVALID_RULE', 'unreadable-target': 'NOT_JUDGED/INVALID_RULE',
      'healthy-control': 'PASS',
    },
    junit: {
      '': SAMPLERS,
      assertions: {
        'half-readable-band': 'failure', 'unreachable-band': 'failure', 'retired-observe': 'failure', 'retired-onmissing': 'failure',
        'retired-outside-operator': 'failure', 'unreadable-target': 'failure', 'healthy-control': 'pass',
      },
    },
    exit: 1, has: [OK, CONFIG, 'Asserts: PASS -', EXIT_ERROR], hasNot: [SNJ, AF],
  },
  {
    id: 'r07', row: 7, what: 'every client rule INVALID_RULE', golden: 'G25',
    docs: 'FEATURES:1156, 1180; Tutorial 11:824-829 and 882-898 (a rule that could not run is a <failure>)',
    badge: 'ASSERTS NOT JUDGED', chip: null, status: 'NOT_EVALUATED', serverStatus: null, serverData: null, gate: 'NOT_EVALUATED', samples: 1200,
    rules: { 'typo-metric': 'NOT_JUDGED/INVALID_RULE', 'two-operators': 'NOT_JUDGED/INVALID_RULE', 'cannot-breach': 'NOT_JUDGED/INVALID_RULE', 'retired-key': 'NOT_JUDGED/INVALID_RULE' },
    junit: { '': SAMPLERS, assertions: { 'typo-metric': 'failure', 'two-operators': 'failure', 'cannot-breach': 'failure', 'retired-key': 'failure' } },
    exit: 1, has: [OK, CONFIG, 'Asserts: NOT JUDGED -', EXIT_ERROR], hasNot: [SNJ, AF],
  },
  {
    id: 'r08', row: 8, what: 'an annotations file that is not JSON', golden: 'G26',
    docs: 'FEATURES:1156 (not JSON exits 1), 1094 (an ERROR finding), 1180; Tutorial 01:122; inventory 5b row 8',
    badge: 'NO ASSERTS DECLARED', chip: null, status: 'UNKNOWN', serverStatus: null, serverData: null, gate: null, samples: 1200,
    errorFinding: true, junit: { '': SAMPLERS }, exit: 1, has: [OK, CONFIG, EXIT_ERROR], hasNot: [SNJ, AF],
  },
  {
    id: 'r09', row: 9, what: 'no client rule, server asserts declared, no payload given (the interim report)', golden: 'G27',
    docs: 'Tutorial 01:123-126; Tutorial 13:303, 312-316; FEATURES:518-520, 1181, 1215; Tutorial 11:730-731, 965-971',
    badge: 'ASSERTS NOT JUDGED', chip: 'Server NOT JUDGED', chipState: 'NOT_COLLECTED',
    status: 'UNKNOWN', serverStatus: null, serverData: 'NOT_COLLECTED', gate: null, samples: 1200, errorFinding: false,
    junit: { '': SAMPLERS, serverMetrics: { 'serverMetrics.payload': 'skipped' } },
    exit: 0, has: [OK, NEXT, 'Server: NOT JUDGED -'], hasNot: CLEAN,
  },
  {
    id: 'r10', row: 10, what: 'no client rule, the payload given is missing (refused)', golden: 'G8',
    docs: 'FEATURES:1157, 1182, 1215; Tutorial 13:303, 316; Tutorial 11:730-731, 965-970',
    badge: 'ASSERTS NOT JUDGED', chip: 'Server NOT JUDGED', chipState: 'REFUSED',
    status: 'UNKNOWN', serverStatus: null, serverData: 'REFUSED', gate: null, samples: 1200, errorFinding: true,
    junit: { '': SAMPLERS, serverMetrics: { 'serverMetrics.payload': 'failure' } },
    exit: 0, has: [OK, SNJ, 'Server: NOT JUDGED -'], hasNot: [CONFIG, AF, EXIT1],
  },
  {
    id: 'r10-server-failonerror', row: 10, what: 'the missing payload under server.failonerror=true',
    docs: 'FEATURES:1157, 1182 (printed as CONFIG ERROR instead), 1185',
    badge: 'ASSERTS NOT JUDGED', chip: 'Server NOT JUDGED', chipState: 'REFUSED',
    status: 'UNKNOWN', serverStatus: null, serverData: 'REFUSED', gate: null, samples: 1200, errorFinding: true,
    junit: { '': SAMPLERS, serverMetrics: { 'serverMetrics.payload': 'failure' } },
    exit: 1, has: [OK, CONFIG, EXIT_SERVER], hasNot: [SNJ, AF],
  },
  {
    id: 'r11', row: 11, what: 'no client rule, server asserts all PASS', golden: 'G28',
    docs: 'FEATURES:510-516; Tutorial 01:127, 134; Tutorial 13:302, 314-316; FEATURES:1213',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server PASS', status: 'UNKNOWN', serverStatus: 'PASS', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'PASS', db: 'PASS' }, asserts: { 'kafka-up-max-passes': 'PASS', 'db-up-p50-passes': 'PASS' },
    errorFinding: false,
    junit: { '': SAMPLERS, kafka: { 'kafka-up-max-passes': 'pass' }, db: { 'db-up-p50-passes': 'pass' } },
    exit: 0, has: [OK, 'Server kafka: PASS -', 'Server db: PASS -'], hasNot: CLEAN,
  },
  {
    id: 'r12', row: 12, what: 'no client rule, server asserts, the worst a WARN', golden: 'G29',
    docs: 'FEATURES:514-516, 1155, 1221-1222 (a WARN is a <system-out>); Tutorial 13:302',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server WARN', status: 'UNKNOWN', serverStatus: 'WARN', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'WARN', db: 'PASS' }, asserts: { 'kafka-up-max-warns': 'WARN', 'db-up-max-passes': 'PASS' },
    errorFinding: false,
    junit: { '': SAMPLERS, kafka: { 'kafka-up-max-warns': 'out' }, db: { 'db-up-max-passes': 'pass' } },
    exit: 0, has: [OK, 'Server kafka: WARN -', 'Server db: PASS -'], hasNot: CLEAN,
  },
  {
    id: 'r13', row: 13, what: 'no client rule, a server FAIL', golden: 'G5',
    docs: 'FEATURES:514-516, 1154, 1217-1219; Tutorial 13:302, 312',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server FAIL', status: 'UNKNOWN', serverStatus: 'FAIL', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'FAIL', db: 'WARN' }, asserts: { 'up-passes': 'PASS', 'up-fails': 'FAIL', 'up-p50-warns': 'WARN' },
    errorFinding: false,
    junit: { '': SAMPLERS, kafka: { 'up-passes': 'pass', 'up-fails': 'failure' }, db: { 'up-p50-warns': 'out' } },
    exit: 0, has: [OK, 'Server kafka: FAIL -', 'Server db: WARN -'], hasNot: CLEAN,
  },
  {
    id: 'r14', row: 14, what: 'every server component judged nothing (too few points)', golden: 'G15',
    docs: 'FEATURES:514-516 (FAIL > NOT JUDGED > WARN > PASS), 1155, 1219-1222; Tutorial 13:302-303, 312-316',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server NOT JUDGED', status: 'UNKNOWN', serverStatus: 'NOT_EVALUATED', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'NOT_EVALUATED', db: 'NOT_EVALUATED' },
    asserts: { 'up-passes': 'NOT_JUDGED/TOO_FEW_POINTS', 'up-fails': 'NOT_JUDGED/TOO_FEW_POINTS', 'up-p50-warns': 'NOT_JUDGED/TOO_FEW_POINTS' },
    reasons: { 'up-fails': 'webinsight.report.server.minimumpoints asks for 49' },
    errorFinding: false,
    junit: { '': SAMPLERS, kafka: { 'up-passes': 'skipped', 'up-fails': 'skipped' }, db: { 'up-p50-warns': 'skipped' } },
    exit: 0, has: [OK, 'Server kafka: NOT JUDGED -', 'Server db: NOT JUDGED -'], hasNot: CLEAN,
  },
  {
    id: 'r15', row: 15, what: 'a server PASS beside an INVALID_RULE', golden: 'G30',
    docs: 'FEATURES:1157, 1182, 1217-1219 (INVALID_RULE a <failure>); Tutorial 11:922-925',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server PASS', status: 'UNKNOWN', serverStatus: 'PASS', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'PASS' }, asserts: { 'kafka-up-max-passes': 'PASS', 'typo-reducer': 'NOT_JUDGED/INVALID_RULE' },
    junit: { '': SAMPLERS, kafka: { 'kafka-up-max-passes': 'pass', 'typo-reducer': 'failure' } },
    exit: 0, has: [OK, SNJ, 'Server kafka: PASS -'], hasNot: [CONFIG, AF, EXIT1],
  },
  {
    id: 'r16', row: 16, what: 'a server LOW_COVERAGE beside a PASS', golden: 'G7',
    docs: 'FEATURES:1157, 1182, 1219-1221 (LOW_COVERAGE a <skipped> since 2026-12-09)',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server PASS', status: 'UNKNOWN', serverStatus: 'PASS', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { db: 'PASS' }, asserts: { 'up-passes': 'PASS', 'sparse-low-coverage': 'NOT_JUDGED/LOW_COVERAGE' },
    junit: { '': SAMPLERS, db: { 'up-passes': 'pass', 'sparse-low-coverage': 'skipped' } },
    exit: 0, has: [OK, SNJ, 'Server db: PASS -'], hasNot: [CONFIG, AF, EXIT1],
  },
  {
    id: 'r17', row: 17, what: 'whenNoData over an empty series: a verdict with no number', golden: 'G18',
    docs: 'Tutorial 13:549-552; FEATURES:1154-1155, 1217-1219',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server FAIL', status: 'UNKNOWN', serverStatus: 'FAIL', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'PASS', db: 'FAIL' },
    asserts: { 'nothing-rejected-pass': 'PASS', 'nothing-rejected-fail': 'FAIL', 'nothing-rejected-default': 'NOT_JUDGED/NO_MATCH', 'up-with-data': 'PASS' },
    noNumber: ['nothing-rejected-pass', 'nothing-rejected-fail'],
    errorFinding: false,
    junit: {
      '': SAMPLERS, kafka: { 'up-with-data': 'pass' },
      db: { 'nothing-rejected-pass': 'pass', 'nothing-rejected-fail': 'failure', 'nothing-rejected-default': 'skipped' },
    },
    exit: 0, has: [OK, 'Server kafka: PASS -', 'Server db: FAIL -'], hasNot: CLEAN,
  },
  {
    id: 'r18', row: 18, what: 'a server assert whose requiresLoad was not met', golden: 'G31',
    docs: 'Tutorial 11:852-855 (the LOAD_NOT_ACHIEVED sentence); FEATURES:1155, 1219-1222',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server PASS', status: 'UNKNOWN', serverStatus: 'PASS', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'PASS' }, asserts: { 'kafka-up-max-passes': 'PASS', 'kafka-up-needs-load': 'NOT_JUDGED/LOAD_NOT_ACHIEVED' },
    reasons: { 'kafka-up-needs-load': 'requiresLoad not met: throughput 24.76/s on the whole run, where it asks for ≥ 100000 /s' },
    errorFinding: false,
    junit: { '': SAMPLERS, kafka: { 'kafka-up-max-passes': 'pass', 'kafka-up-needs-load': 'skipped' } },
    exit: 0, has: [OK, 'Server kafka: PASS -'], hasNot: CLEAN,
  },
  {
    id: 'r19', row: 19, what: 'a client PASS beside a server FAIL, no rollup', golden: 'G32',
    docs: 'FEATURES:510-516 (never moved by a server assert), 1154; Tutorial 11:725-729; README:202',
    badge: 'ASSERTS PASS', chip: 'Server FAIL', status: 'PASS', serverStatus: 'FAIL', serverData: 'COLLECTED', gate: 'PASS', samples: 1200,
    rules: { 'products-p95-passes': 'PASS', 'run-error-rate-passes': 'PASS' },
    components: { kafka: 'FAIL', db: 'PASS' }, asserts: { 'kafka-up-max-fails': 'FAIL', 'db-up-max-passes': 'PASS' },
    errorFinding: false,
    junit: {
      '': SAMPLERS, assertions: { 'products-p95-passes': 'pass', 'run-error-rate-passes': 'pass' },
      kafka: { 'kafka-up-max-fails': 'failure' }, db: { 'db-up-max-passes': 'pass' },
    },
    exit: 0, has: [OK, 'Asserts: PASS -', 'Server kafka: FAIL -', 'Server db: PASS -'], hasNot: CLEAN,
  },
  {
    id: 'r19-failonassert', row: 19, what: 'the server FAIL under failonassert=true',
    docs: 'FEATURES:1154 (FAIL on any server component, failonassert=true exits 1), 1184-1185',
    badge: 'ASSERTS PASS', chip: 'Server FAIL', status: 'PASS', serverStatus: 'FAIL', serverData: 'COLLECTED', gate: 'PASS', samples: 1200,
    rules: { 'products-p95-passes': 'PASS', 'run-error-rate-passes': 'PASS' },
    components: { kafka: 'FAIL', db: 'PASS' }, asserts: { 'kafka-up-max-fails': 'FAIL', 'db-up-max-passes': 'PASS' },
    errorFinding: false,
    junit: {
      '': SAMPLERS, assertions: { 'products-p95-passes': 'pass', 'run-error-rate-passes': 'pass' },
      kafka: { 'kafka-up-max-fails': 'failure' }, db: { 'db-up-max-passes': 'pass' },
    },
    exit: 1, has: [OK, 'Asserts: PASS -', AF, EXIT_ASSERT], hasNot: [CONFIG, SNJ],
  },
  {
    id: 'r20', row: 20, what: 'a server assert naming no declared component', golden: 'G33',
    docs: 'FEATURES:514-516, 1157, 1182, 1214; WIR CLAUDE.md (the (no gate) id, shown as (no component), with no type)',
    badge: 'SERVER ASSERTS ONLY', chip: 'Server NOT JUDGED', status: 'UNKNOWN', serverStatus: 'NOT_EVALUATED', serverData: 'COLLECTED', gate: null, samples: 1200,
    components: { kafka: 'PASS', '(no gate)': 'NOT_EVALUATED' },
    asserts: { 'kafka-up-max-passes': 'PASS', 'names-no-component': 'NOT_JUDGED/INVALID_RULE' },
    labels: { '(no gate)': '(no component)' }, untyped: ['(no gate)'],
    junit: { '': SAMPLERS, kafka: { 'kafka-up-max-passes': 'pass' }, '(no gate)': { 'names-no-component': 'failure' } },
    exit: 0, has: [OK, SNJ, 'Server kafka: PASS -', 'Server (no component): NOT JUDGED -'], hasNot: [CONFIG, AF, EXIT1],
  },
  {
    id: 'r21', row: 21, what: 'client rules over a run with no sample (a listener run of zero threads)',
    docs: 'Tutorial 01:123-126 (asserts declared and none judged); FEATURES:500-501, 1155; Tutorial 11:882-884',
    badge: 'ASSERTS NOT JUDGED', chip: null, status: 'NOT_EVALUATED', serverStatus: null, serverData: null, gate: 'NOT_EVALUATED', samples: 0,
    rules: { 'products-p95-passes': 'NOT_JUDGED', 'checkout-p95-passes': 'NOT_JUDGED', 'search-mean-passes': 'NOT_JUDGED', 'run-error-rate-passes': 'NOT_JUDGED' },
    errorFinding: false,
    junit: { '': {}, assertions: { 'products-p95-passes': 'skipped', 'checkout-p95-passes': 'skipped', 'search-mean-passes': 'skipped', 'run-error-rate-passes': 'skipped' } },
    exit: 0, has: [OK, 'Asserts: NOT JUDGED -'], hasNot: CLEAN,
  },
  {
    id: 'r22', row: 22, what: 'another tool\'s run (k6 run data), the same rules', golden: 'G13',
    docs: 'Tutorial 18:56-63 (the run record names the tool); WIR-R-055 (build-report exits by the policy -g applies); FEATURES:1154-1157, 1211-1222',
    badge: 'ASSERTS FAIL', chip: 'Server FAIL', status: 'FAIL', serverStatus: 'FAIL', serverData: 'COLLECTED', gate: 'FAIL', samples: 1200, tool: 'k6',
    rules: { 'load:throughput': 'PASS', 'load:unreachable': 'FAIL', 'checkout-p95-fails': 'FAIL' },
    components: { kafka: 'FAIL', db: 'WARN' },
    asserts: {
      'up-passes': 'PASS', 'up-fails': 'FAIL', 'up-needs-load': 'NOT_JUDGED/LOAD_NOT_ACHIEVED', parked: 'NOT_JUDGED/DISABLED',
      'up-p50-warns': 'WARN', 'up-sustained': 'PASS', 'up-load-met': 'PASS', 'sparse-low-coverage': 'NOT_JUDGED/LOW_COVERAGE',
      'nothing-recorded': 'NOT_JUDGED/NO_MATCH', 'typo-reducer': 'NOT_JUDGED/INVALID_RULE',
    },
    junit: {
      '': CHECKOUT_FAILS,
      assertions: { 'load:throughput': 'pass', 'load:unreachable': 'failure', 'checkout-p95-fails': 'failure' },
      kafka: { 'up-passes': 'pass', 'up-fails': 'failure', 'up-needs-load': 'skipped', parked: 'skipped' },
      db: {
        'up-p50-warns': 'out', 'up-sustained': 'pass', 'up-load-met': 'pass', 'sparse-low-coverage': 'skipped',
        'nothing-recorded': 'skipped', 'typo-reducer': 'failure',
      },
    },
    exit: 0, has: [], hasNot: [CONFIG, EXIT1],
  },
];

/* ================================================================== the checks: pure, a list of differences each */

const quote = (v: unknown) => (v === undefined ? 'absent' : JSON.stringify(v));

function judged(e: any): string {
  return e.status === 'NOT_JUDGED' ? `NOT_JUDGED/${e.notJudged}` : e.status;
}

function sameEntries(what: string, list: any[] | undefined, want: Record<string, string> | undefined, d: string[]): void {
  if (!want) return;
  const got = list || [];
  for (const [id, w] of Object.entries(want)) {
    const hits = got.filter((e) => e.id === id);
    if (hits.length !== 1) { d.push(`${what} '${id}': ${hits.length} entries, the docs give one`); continue; }
    const g = w.includes('/') ? judged(hits[0]) : hits[0].status;
    if (g !== w) d.push(`${what} '${id}': ${g}, the docs say ${w}`);
  }
  for (const e of got) if (!(e.id in want)) d.push(`${what} '${e.id}': not declared by the file`);
}

/** The CI/CD JSON against the row. */
function jsonDifferences(r: Row, doc: any): string[] {
  const d: string[] = [];
  const eq = (what: string, got: unknown, want: unknown) => {
    if (got !== want) d.push(`${what}: ${quote(got)}, the docs say ${quote(want)}`);
  };
  eq('status', doc.status, r.status);
  eq('serverStatus', 'serverStatus' in doc ? doc.serverStatus : null, r.serverStatus);
  eq('serverData.state', doc.serverData ? doc.serverData.state : null, r.serverData);
  eq('gate.status', doc.gate ? doc.gate.status : null, r.gate);
  eq('totalSamples', doc.totalSamples, r.samples);
  eq('tool.name', doc.tool ? doc.tool.name : null, r.tool || null);
  if (!r.rules && doc.assertions && doc.assertions.length) d.push(`assertions: ${doc.assertions.length}, the file declares none`);
  sameEntries('client rule', doc.assertions, r.rules, d);
  if (!r.components && doc.serverComponents) d.push('serverComponents: present on a run that judged no server assert');
  sameEntries('component', doc.serverComponents, r.components, d);
  sameEntries('server assert', doc.serverAsserts, r.asserts, d);
  for (const [id, text] of Object.entries(r.reasons || {})) {
    const a = (doc.serverAsserts || []).find((e: any) => e.id === id);
    if (!a || typeof a.reason !== 'string' || !a.reason.includes(text)) d.push(`server assert '${id}': reason ${quote(a && a.reason)}, the docs say it holds "${text}"`);
  }
  for (const [id, label] of Object.entries(r.labels || {})) {
    const c = (doc.serverComponents || []).find((e: any) => e.id === id);
    eq(`component '${id}' label`, c ? c.label : undefined, label);
  }
  for (const id of r.untyped || []) {
    const c = (doc.serverComponents || []).find((e: any) => e.id === id);
    if (!c || 'type' in c) d.push(`component '${id}': ${c ? 'has a type' : 'absent'}, the docs give it none`);
  }
  for (const id of r.noNumber || []) {
    const a = (doc.serverAsserts || []).find((e: any) => e.id === id);
    if (!a || a.actual !== null) d.push(`server assert '${id}': actual ${quote(a && a.actual)}, a whenNoData verdict has no number`);
  }
  if (r.errorFinding !== undefined) {
    const has = (doc.findings || []).some((f: any) => f.severity === 'error');
    if (has !== r.errorFinding) d.push(`an ERROR finding: ${has ? 'present' : 'absent'}, the docs say ${r.errorFinding ? 'present' : 'absent'}`);
  }
  return d;
}

const unescapeXml = (s: string) => s.replace(/&apos;/g, "'").replace(/&quot;/g, '"').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');

/** The JUnit file's suites, each testcase's outcome: pass (no child), failure, skipped or out (<system-out>). */
function readJunit(xml: string): { testName: string | null; suites: Record<string, Record<string, Outcome>> } {
  const root = xml.match(/<testsuites\b[^>]*\bname="([^"]*)"/);
  const suites: Record<string, Record<string, Outcome>> = {};
  const suiteRe = /<testsuite\b([^>]*?)(\/>|>([\s\S]*?)<\/testsuite>)/g;
  let m: RegExpExecArray | null;
  while ((m = suiteRe.exec(xml))) {
    const name = unescapeXml((m[1].match(/\bname="([^"]*)"/) || [])[1] || '');
    const cases: Record<string, Outcome> = {};
    const caseRe = /<testcase\b([^>]*?)(\/>|>([\s\S]*?)<\/testcase>)/g;
    let c: RegExpExecArray | null;
    while ((c = caseRe.exec(m[3] || ''))) {
      const body = c[3] || '';
      const cn = unescapeXml((c[1].match(/\bname="([^"]*)"/) || [])[1] || '');
      cases[cn] = /<failure\b/.test(body) ? 'failure' : /<skipped\b/.test(body) ? 'skipped' : /<system-out\b/.test(body) ? 'out' : 'pass';
    }
    suites[name] = cases;
  }
  return { testName: root ? unescapeXml(root[1]) : null, suites };
}

/** The JUnit file against the row: the same suites, the same testcases, each with its outcome. */
function junitDifferences(r: Row, xml: string): string[] {
  const d: string[] = [];
  const { testName, suites } = readJunit(xml);
  if (!testName) return ['the JUnit file has no <testsuites name>'];
  const want: Record<string, Record<string, Outcome>> = {};
  for (const [k, v] of Object.entries(r.junit)) want[k === '' ? testName : `${testName} - ${k}`] = v;
  for (const name of Object.keys(want)) if (!(name in suites)) d.push(`suite '${name}': absent, the docs give it`);
  for (const name of Object.keys(suites)) if (!(name in want)) d.push(`suite '${name}': present, the docs give none`);
  for (const [name, cases] of Object.entries(want)) {
    const got = suites[name];
    if (!got) continue;
    for (const [cn, w] of Object.entries(cases)) {
      const g = got[cn];
      if (g === undefined) d.push(`'${name}' testcase '${cn}': absent`);
      else if (w === 'not-failure' ? g === 'failure' : g !== w) d.push(`'${name}' testcase '${cn}': ${g}, the docs say ${w}`);
    }
    for (const cn of Object.keys(got)) if (!(cn in cases)) d.push(`'${name}' testcase '${cn}': present, the docs give none`);
  }
  return d;
}

function exitDifferences(r: Row, text: string): string[] {
  const code = /^\s*(\d+)\s*$/.test(text) ? Number(text.trim()) : NaN;
  return code === r.exit ? [] : [`exit code ${quote(text.trim())}, the docs say ${r.exit}`];
}

function consoleDifferences(r: Row, text: string): string[] {
  const d: string[] = [];
  for (const s of r.has) if (!text.includes(s)) d.push(`console: no "${s}"`);
  for (const s of r.hasNot) if (text.includes(s)) d.push(`console: "${s}", which the docs do not print here`);
  return d;
}

// text: the words the page writes (textContent); seen: what the reader is shown (innerText). Every .status-badge is
// styled uppercase (report.css), so a reader sees "SERVER FAIL" for the docs' `Server FAIL`: the words are held exactly,
// what is seen to the same words in any case, and both must be there.
// style: the badge class of the word. A verdict reads in its colour (badge-pass, badge-warn, badge-fail: the classes the
// browser specs key on, WIR CLAUDE.md); every other word in the neutral style (badge-none), the chip's NOT JUDGED included
// (FEATURES:518-520, "in the neutral style").
type Shown = { text: string; seen: string; shown: boolean; classes: string[] };
function styleOf(word: string): string {
  const last = word.split(' ').pop() as string;
  if (/^ASSERTS (PASS|WARNING|FAIL)$/.test(word) || /^Server (PASS|WARN|FAIL)$/.test(word)) {
    return last === 'PASS' ? 'badge-pass' : last === 'FAIL' ? 'badge-fail' : 'badge-warn';
  }
  return 'badge-none';
}
type Header = { badges: Shown[]; chips: (Shown & { state: string | null })[]; errors: string[] };

function wordDifferences(what: string, got: Shown, want: string): string[] {
  const d: string[] = [];
  if (got.text !== want) d.push(`${what} ${quote(got.text)}, the docs say "${want}"`);
  if (got.seen.toUpperCase() !== want.toUpperCase()) d.push(`${what} shown as ${quote(got.seen)}, the docs say "${want}"`);
  if (!got.shown) d.push(`${what}: not shown`);
  const styles = got.classes.filter((c) => /^badge-/.test(c));
  if (styles.length !== 1 || styles[0] !== styleOf(want)) d.push(`${what} style ${quote(styles)}, the docs' word "${want}" reads ${styleOf(want)}`);
  return d;
}

function headerDifferences(r: Row, h: Header): string[] {
  const d: string[] = [];
  if (h.badges.length !== 1) d.push(`${h.badges.length} badges ${quote(h.badges.map((b) => b.text))}, the docs say one, "${r.badge}"`);
  else d.push(...wordDifferences('badge', h.badges[0], r.badge));
  if (r.chip === null) {
    if (h.chips.length) d.push(`chip ${quote(h.chips.map((c) => c.text))}, the docs give no chip`);
  } else if (h.chips.length !== 1) {
    d.push(`${h.chips.length} chips ${quote(h.chips.map((c) => c.text))}, the docs say one, "${r.chip}"`);
  } else {
    d.push(...wordDifferences('chip', h.chips[0], r.chip));
    if (r.chipState && h.chips[0].state !== r.chipState) d.push(`chip state ${quote(h.chips[0].state)}, the docs say ${r.chipState}`);
  }
  for (const e of h.errors) d.push(`the page threw: ${e}`);
  return d;
}

/* ================================================================== the files and the page */

const dirOf = (r: Row) => (r.id === 'r01' ? E34 : path.join(E34, r.id));
const base = (r: Row) => (r.id === 'r01' ? 'E34-report' : `E34-${r.id}`);
const fileOf = (r: Row, ext: string) => path.join(dirOf(r), `${base(r)}.${ext}`);
const read = (file: string) => fs.readFileSync(file, 'utf8');

async function readHeader(page: Page, file: string): Promise<Header> {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(String(e && e.message)));
  await page.goto('file://' + file, { waitUntil: 'load' });
  await page.waitForFunction(() => (window as any).globalChartData != null, null, { timeout: 15000 }).catch(() => {});
  const h = await page.evaluate(() => {
    const hb = document.querySelector('.header-badge');
    const shown = (e: Element) => { const r = (e as HTMLElement).getBoundingClientRect(); return r.width > 0 && r.height > 0; };
    const read = (e: Element) => ({ text: (e.textContent || '').trim(), seen: ((e as HTMLElement).innerText || '').trim(), shown: shown(e), classes: Array.from(e.classList) });
    return {
      badges: hb ? Array.from(hb.querySelectorAll('.status-badge:not(.wir-server-chip)')).map(read) : [],
      chips: hb ? Array.from(hb.querySelectorAll('.wir-server-chip')).map((e) => ({ ...read(e), state: e.getAttribute('data-wir-chip-state') })) : [],
    };
  });
  return { ...h, errors };
}

function mutant(r: Row, anchor: string, replacement: string, dir: string, name: string): string {
  const html = read(fileOf(r, 'html'));
  const parts = html.split(anchor);
  if (parts.length !== 2) throw new Error(`planted fault "${name}": its anchor occurs ${parts.length - 1} times in ${r.id}'s page`);
  const file = path.join(dir, `${r.id}-${name}.html`);
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(file, parts.join(replacement));
  return file;
}

const show = (d: string[]) => (d.length ? `${d.length} differences:\n  ` + d.join('\n  ') : 'none');
const rowOf = (id: string) => { const r = ROWS.find((x) => x.id === id); if (!r) throw new Error(`no row ${id}`); return r; };

/* ================================================================== every row */

test.describe.configure({ timeout: 60000 });

test.describe('The decision table: every verdict state reads as the docs say (E34)', () => {
  test('[B] each of the 22 rows has a case, and every case a page', () => {
    // The hand table, as the run's record (the result lines read it from this test's output)
    console.log('[table] ' + JSON.stringify(ROWS.map((r) => ({
      id: r.id, row: r.row, what: r.what, docs: r.docs, golden: r.golden || null, badge: r.badge, chip: r.chip,
      chipState: r.chipState || null, status: r.status, serverStatus: r.serverStatus, exit: r.exit,
    }))));
    const rows = new Set(ROWS.map((r) => r.row));
    const missing = Array.from({ length: 22 }, (_, i) => i + 1).filter((n) => !rows.has(n));
    expect(missing, 'rows of the decision table with no case').toEqual([]);
    const noPage = ROWS.filter((r) => !fs.existsSync(fileOf(r, 'html'))).map((r) => r.id);
    expect(noPage, 'cases whose page E34 did not write').toEqual([]);
  });

  for (const r of ROWS) {
    test(`[B] row ${r.row}, ${r.what} (${r.id}): badge, chip, JSON, JUnit, exit code, console`, async ({ page }) => {
      const d: string[] = [];
      const doc = JSON.parse(read(fileOf(r, 'json')));
      const header = await readHeader(page, fileOf(r, 'html'));
      const exitText = read(path.join(dirOf(r), 'exit-code.txt')).trim();
      // What was read, as the run's record (the result lines read it from this test's output)
      console.log('[read] ' + JSON.stringify({
        id: r.id, badge: header.badges.map((b) => b.text).join(' | '), chip: header.chips.map((c) => c.text).join(' | ') || null,
        chipState: header.chips.map((c) => c.state).join(' | ') || null, status: doc.status,
        serverStatus: 'serverStatus' in doc ? doc.serverStatus : null, exit: exitText,
      }));
      d.push(...jsonDifferences(r, doc).map((x) => 'JSON ' + x));
      d.push(...junitDifferences(r, read(fileOf(r, 'xml'))).map((x) => 'JUnit ' + x));
      d.push(...exitDifferences(r, exitText));
      d.push(...consoleDifferences(r, read(path.join(dirOf(r), 'console.txt'))));
      d.push(...headerDifferences(r, header).map((x) => 'page ' + x));
      expect(d, `row ${r.row} (${r.id}) against ${r.docs}: ${show(d)}`).toEqual([]);
    });
  }

  test('[B] the committed goldens of the same inputs hold the same statuses and JUnit (R06\'s baselines)', () => {
    const d: string[] = [];
    for (const r of ROWS.filter((x) => x.golden)) {
      const g = r.golden as string;
      d.push(...jsonDifferences(r, JSON.parse(read(path.join(EXPECTED, `${g}.json`)))).map((x) => `${g} JSON ${x}`));
      d.push(...junitDifferences(r, read(path.join(EXPECTED, `${g}.xml`))).map((x) => `${g} JUnit ${x}`));
    }
    expect(d, show(d)).toEqual([]);
  });
});

/* ================================================================== planted faults: every check must see its own */

test.describe('The decision table checks see a planted fault', () => {
  const pages = [
    { id: 'r03', name: 'warning-read-as-pass', anchor: '>ASSERTS WARNING</button>', replacement: '>ASSERTS PASS</button>', finds: 'badge "ASSERTS PASS"' },
    { id: 'r05s', name: 'the-tutorials-word', anchor: '>ASSERTS NOT JUDGED</span>', replacement: '>SERVER ASSERTS ONLY</span>', finds: 'badge "SERVER ASSERTS ONLY"' },
    { id: 'r12', name: 'server-warn-read-as-pass', anchor: '>Server WARN</button>', replacement: '>Server PASS</button>', finds: 'chip "Server PASS"' },
    { id: 'r09', name: 'interim-read-as-refused', anchor: 'data-wir-chip-state="NOT_COLLECTED"', replacement: 'data-wir-chip-state="REFUSED"', finds: 'chip state "REFUSED"' },
    { id: 'r10', name: 'refused-chip-in-a-verdict-colour', anchor: 'wir-server-chip badge-none', replacement: 'wir-server-chip badge-fail', finds: 'chip style ["badge-fail"]' },
    { id: 'r11', name: 'chip-gone', anchor: 'class="status-badge wir-server-chip', replacement: 'class="status-badge wir-server-chip-gone', finds: '0 chips' },
  ];
  for (const f of pages) {
    test(`[B] planted on the page: ${f.id} ${f.name}`, async ({ page }, testInfo) => {
      const r = rowOf(f.id);
      const file = mutant(r, f.anchor, f.replacement, testInfo.outputPath('planted'), f.name);
      const d = headerDifferences(r, await readHeader(page, file));
      console.log(`[planted] ${f.id} ${f.name}: ${show(d)}`);
      expect(d.some((x) => x.includes(f.finds)), `planted fault ${f.name}: no difference names '${f.finds}': ${show(d)}`).toBe(true);
    });
  }

  // Every row's own red proof: its first case's page with the badge reading another word, and its JSON with another
  // status. Both must be found, by the row's own expectations.
  const BADGES = ['ASSERTS PASS', 'ASSERTS WARNING', 'ASSERTS FAIL', 'ASSERTS NOT JUDGED', 'NO ASSERTS DECLARED', 'SERVER ASSERTS ONLY'];
  const STATUSES = ['PASS', 'WARN', 'FAIL', 'NOT_EVALUATED', 'UNKNOWN'];
  const firstOfRow = Array.from(new Set(ROWS.map((r) => r.row))).map((n) => ROWS.find((r) => r.row === n) as Row);
  for (const r of firstOfRow) {
    test(`[B] planted in row ${r.row} (${r.id}): another badge word, another status`, async ({ page }, testInfo) => {
      const word = BADGES[(BADGES.indexOf(r.badge) + 1) % BADGES.length];
      const close = r.badge === 'ASSERTS PASS' || r.badge === 'ASSERTS WARNING' || r.badge === 'ASSERTS FAIL' ? '</button>' : '</span>';
      const file = mutant(r, `>${r.badge}${close}`, `>${word}${close}`, testInfo.outputPath('planted'), 'badge');
      const onPage = headerDifferences(r, await readHeader(page, file));
      const doc = JSON.parse(read(fileOf(r, 'json')));
      const status = STATUSES[(STATUSES.indexOf(r.status) + 1) % STATUSES.length];
      doc.status = status;
      const inJson = jsonDifferences(r, doc);
      console.log(`[planted] row ${r.row} ${r.id}: page ${show(onPage)}; JSON ${show(inJson)}`);
      expect(onPage.some((x) => x.includes(`badge "${word}"`)), `row ${r.row}: the badge read "${word}" went unseen: ${show(onPage)}`).toBe(true);
      expect(inJson.some((x) => x.includes(`status: "${status}"`)), `row ${r.row}: status "${status}" went unseen: ${show(inJson)}`).toBe(true);
    });
  }

  test('[B] planted in the JSON, the JUnit file, the exit code and the console', () => {
    const json = (id: string) => JSON.parse(read(fileOf(rowOf(id), 'json')));
    const xml = (id: string) => read(fileOf(rowOf(id), 'xml'));
    const misses: string[] = [];
    const must = (name: string, d: string[], finds: string) => {
      console.log(`[planted] ${name}: ${show(d)}`);
      if (!d.some((x) => x.includes(finds))) misses.push(`${name} (no difference names '${finds}': ${show(d)})`);
    };

    const r04 = json('r04'); r04.status = 'PASS';
    must('a client FAIL written PASS', jsonDifferences(rowOf('r04'), r04), 'status: "PASS"');
    const r19 = json('r19'); delete r19.serverStatus;
    must('serverStatus left out beside a server FAIL', jsonDifferences(rowOf('r19'), r19), 'serverStatus: null');
    const r09 = json('r09'); r09.serverStatus = 'PASS';
    must('a serverStatus on the interim report', jsonDifferences(rowOf('r09'), r09), 'serverStatus: "PASS"');
    const r05v = json('r05v'); r05v.assertions[0].notJudged = 'NO_MATCH';
    must('NO_VALUE written NO_MATCH', jsonDifferences(rowOf('r05v'), r05v), 'NOT_JUDGED/NO_MATCH, the docs say NOT_JUDGED/NO_VALUE');
    const r20 = json('r20'); r20.serverComponents.forEach((c: any) => { if (c.id === '(no gate)') c.label = '(no gate)'; });
    must('the reserved entry shown by its id', jsonDifferences(rowOf('r20'), r20), "component '(no gate)' label");
    const r17 = json('r17'); r17.serverAsserts.forEach((a: any) => { if (a.id === 'nothing-rejected-fail') a.actual = 0; });
    must('a whenNoData verdict given a number', jsonDifferences(rowOf('r17'), r17), 'actual 0');
    const r08 = json('r08'); r08.findings = [];
    must('the unreadable file with no ERROR finding', jsonDifferences(rowOf('r08'), r08), 'an ERROR finding: absent');
    const g21 = JSON.parse(read(path.join(EXPECTED, 'G21.json'))); g21.status = 'PASS';
    must('the WARN golden written PASS', jsonDifferences(rowOf('r03'), g21), 'status: "PASS"');

    const swap = (text: string, after: string, from: string, to: string) => {
      const at = text.indexOf(after);
      const i = text.indexOf(from, at);
      if (at < 0 || i < 0) throw new Error(`no "${from}" after "${after}"`);
      return text.slice(0, i) + to + text.slice(i + from.length);
    };
    must('the failing rule written skipped', junitDifferences(rowOf('r04'), swap(xml('r04'), 'name="checkout-p95-fails"', '<failure', '<skipped')), "'checkout-p95-fails': skipped");
    must('LOW_COVERAGE written a failure (the stale tutorial)', junitDifferences(rowOf('r16'), swap(xml('r16'), 'name="sparse-low-coverage"', '<skipped', '<failure')), "'sparse-low-coverage': failure");
    must('the refused payload written skipped', junitDifferences(rowOf('r10'), swap(xml('r10'), 'name="serverMetrics.payload"', '<failure', '<skipped')), "'serverMetrics.payload': skipped");
    must('a WARN written as a pass', junitDifferences(rowOf('r12'), swap(xml('r12'), 'name="kafka-up-max-warns"', '<system-out', '<system-err')), "'kafka-up-max-warns': pass");
    must('the (no gate) suite gone', junitDifferences(rowOf('r20'), xml('r20').replace(/ - \(no gate\)"/, ' - nogate"')), "(no gate)': absent");

    must('a config error exiting 0', exitDifferences(rowOf('r07'), '0\n'), 'exit code "0"');
    must('a FAIL exiting 1 without failonassert', exitDifferences(rowOf('r04'), '1\n'), 'exit code "1"');
    const r08c = read(path.join(dirOf(rowOf('r08')), 'console.txt')).split('\n').filter((l) => !l.includes(CONFIG)).join('\n');
    must('CONFIG ERROR not printed', consoleDifferences(rowOf('r08'), r08c), 'no "WEB-INSIGHT-REPORT: CONFIG ERROR"');
    must('SERVER NOT JUDGED on the interim report', consoleDifferences(rowOf('r09'), read(path.join(dirOf(rowOf('r09')), 'console.txt')) + '\n' + SNJ + ' - planted\n'), '"WEB-INSIGHT-REPORT: SERVER NOT JUDGED", which');

    expect(misses, 'planted faults no check found').toEqual([]);
  });
});

// made with love for performance testing
