# Reading ranges you can trust (Phase 1) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every reading gets a sourced, situation-aware good/watch/bad verdict and a plain-English
explanation, with no AI.

**Architecture:** The range table moves out of Java into one JSON asset
(`app/src/main/assets/pid_ranges_7_3L.json`) that `PidToleranceEngine` loads at app start.
A new `Situation` (engine off, cranking, warming up, warm idle, driving, heavy load) is worked out
from live readings; ranges are looked up per situation. The dials, the alert line and the reading
detail dialog all use it. Phases 2 (training) and 3 (in-app model) get their own plans and reuse
this JSON file.

**Tech Stack:** Java 17, Android minSdk 24, JUnit 4, org.json (Android built-in; real jar for JVM tests).

**Spec:** `docs/superpowers/specs/2026-12-02-pid-explainer-design.md` (Phase 1 section).

## Global Constraints

- Clean-room: every range value comes from a public source recorded in its row, per
  `docs/PROVENANCE.md`. Never from another scan tool's files, code or screens.
- A reading with no sourced range shows "no range known", never a guessed one.
- Range units equal the `PidCatalog` display unit for that reading (US units).
- Readings that can't apply to the 7.3L (fuel rail pressure 0x23, coolant 0x05) are listed as
  not applicable with a reason; they get no verdict.
- The app must still start and draw dials if the asset is missing or broken (no ranges, one log line).
- Departures from the spec (Claude's calls): the spec's `cold_idle` is `warming_up` (cold oil
  while driving is also not a fault), `engine_off` is added, and `PidToleranceEngine`'s old
  methods are replaced rather than kept, with every caller updated.
- Test command: `bash ./gradlew :app:testDebugUnitTest --tests '<class>'` from the repo root
  (`gradlew` is not executable in a fresh clone; call it through `bash`).

## Review Focus

1. **Asset missing or malformed:** app starts, every reading shows "no range known", error in
   AppLog. Test: `PidRangesTest.malformedJsonLeavesTableEmptyAndReportsFailure` (Task 2).
2. **Missing live inputs** (truck doesn't answer oil temp, load or speed): situation still
   classifies without crashing; missing oil temp never means "warming up". Test:
   `SituationTest.missingInputsFallBackSafely` (Task 1).
3. **Situation flicker** near a threshold (rolling at 4–6 mph): dials must not redraw several
   times a second. Test: `SituationTest.trackerNeedsThreeSecondsBeforeSwitching` (Task 1).
4. **Unit drift** between the JSON and `PidCatalog`: a range in °C on a °F gauge silently gives
   wrong verdicts. Test: `PidRangesAssetTest.unitsMatchCatalog` (Task 3).
5. **Open-ended limits** (`null` critical end, e.g. no upper danger value): must read as
   unbounded, not as 0. Test: `PidRangesTest.nullCriticalEndIsUnbounded` (Task 2).

---

### Task 1: Situation

**Files:**
- Create: `app/src/main/java/com/autosentry/app/diagnostics/Situation.java`
- Test: `app/src/test/java/com/autosentry/app/diagnostics/SituationTest.java`

**Interfaces:**
- Produces:
  - `enum Situation { ANY, ENGINE_OFF, CRANKING, WARMING_UP, WARM_IDLE, DRIVING, HEAVY_LOAD }`,
    each with `public final String key` (JSON key: `any`, `engine_off`, `cranking`,
    `warming_up`, `warm_idle`, `driving`, `heavy_load`) and `public final String label`
    (shown to the owner: "any time", "key on, engine off", "cranking", "warming up",
    "warm idle", "driving", "heavy load").
  - `static Situation fromKey(String key)` → null for unknown keys.
  - `static Situation classify(EngineWatch.State state, Double speedMph, Double oilTempF, Double loadPct, Double boostPsi)`
  - `static final class Tracker { Situation update(long nowMs, Situation candidate); Situation current(); }`
    Starts at `ENGINE_OFF`; switches only after the same candidate has been seen continuously
    for `CONFIRM_MS = 3000`.
- Constants (Claude's call, adjustable): `WARM_OIL_F = 160`, `DRIVING_MPH = 5`,
  `HEAVY_LOAD_PCT = 70`, `HEAVY_BOOST_PSI = 10`.

Classification order: `KEY_OFF`/`KEY_ON` → `ENGINE_OFF`; `CRANKING` → `CRANKING`;
oil temp known and below `WARM_OIL_F` → `WARMING_UP`; load ≥ 70 % or boost ≥ 10 psi →
`HEAVY_LOAD`; speed > 5 mph → `DRIVING`; otherwise `WARM_IDLE`. Null inputs skip their rule.

- [ ] **Step 1: Write the failing tests**

```java
@Test public void engineStatesComeFirst() {
    assertEquals(Situation.ENGINE_OFF, Situation.classify(EngineWatch.State.KEY_ON, 0.0, 40.0, null, null));
    assertEquals(Situation.CRANKING, Situation.classify(EngineWatch.State.CRANKING, 0.0, 40.0, null, null));
}
@Test public void runningOrder() {
    assertEquals(Situation.WARMING_UP, Situation.classify(EngineWatch.State.RUNNING, 50.0, 120.0, 90.0, 15.0));
    assertEquals(Situation.HEAVY_LOAD, Situation.classify(EngineWatch.State.RUNNING, 50.0, 200.0, 75.0, null));
    assertEquals(Situation.HEAVY_LOAD, Situation.classify(EngineWatch.State.RUNNING, 50.0, 200.0, null, 12.0));
    assertEquals(Situation.DRIVING, Situation.classify(EngineWatch.State.RUNNING, 45.0, 200.0, 30.0, 3.0));
    assertEquals(Situation.WARM_IDLE, Situation.classify(EngineWatch.State.RUNNING, 0.0, 200.0, 10.0, 0.0));
}
@Test public void missingInputsFallBackSafely() {
    assertEquals(Situation.WARM_IDLE, Situation.classify(EngineWatch.State.RUNNING, null, null, null, null));
    assertEquals(Situation.DRIVING, Situation.classify(EngineWatch.State.RUNNING, 30.0, null, null, null));
}
@Test public void keysRoundTrip() {
    for (Situation s : Situation.values()) assertEquals(s, Situation.fromKey(s.key));
    assertNull(Situation.fromKey("nonsense"));
}
@Test public void trackerNeedsThreeSecondsBeforeSwitching() {
    Situation.Tracker t = new Situation.Tracker();
    assertEquals(Situation.ENGINE_OFF, t.update(0, Situation.DRIVING));
    assertEquals(Situation.ENGINE_OFF, t.update(2_000, Situation.DRIVING));
    assertEquals(Situation.ENGINE_OFF, t.update(2_500, Situation.WARM_IDLE)); // flicker resets
    assertEquals(Situation.ENGINE_OFF, t.update(5_000, Situation.WARM_IDLE));
    assertEquals(Situation.WARM_IDLE, t.update(5_500, Situation.WARM_IDLE));
}
```

- [ ] **Step 2: Run, expect FAIL** (`Situation` does not exist):
  `bash ./gradlew :app:testDebugUnitTest --tests 'com.autosentry.app.diagnostics.SituationTest'`
- [ ] **Step 3: Implement `Situation.java`** to the interface above.
- [ ] **Step 4: Run the same command, expect PASS.**
- [ ] **Step 5: Commit** — `git add` both files; message "Add driving situation for reading ranges".

---

### Task 2: Range table loader

**Files:**
- Modify: `app/src/main/java/com/autosentry/app/diagnostics/PidToleranceEngine.java` (replace the
  static table and `explainAnomaly`; keep the class name)
- Modify: `app/build.gradle.kts` (add `testImplementation("org.json:json:20240303")`; Android's
  `org.json` is a stub in JVM tests)
- Create: `app/src/test/resources/pid_ranges_fixture.json`
- Test: `app/src/test/java/com/autosentry/app/diagnostics/PidRangesTest.java`

**Interfaces:**
- Consumes: `Situation` (Task 1).
- Produces, all in `PidToleranceEngine`:
  - `enum Verdict { OK, WATCH, BAD, NO_RANGE, NOT_APPLICABLE }`
  - `static final class Range { Situation situation; double minNormal, maxNormal, minCritical, maxCritical; String source; String confidence; }`
    — a `null` critical end in JSON becomes `Double.NEGATIVE_INFINITY` / `POSITIVE_INFINITY`.
  - `static final class Reading { int pid; String unit; double dialMin, dialMax; String whatItIs, lowMeans, highMeans; List<Range> ranges; }`
    — `dialMin/dialMax` are NaN when the JSON has no `dial`.
  - `static boolean load(InputStream in)` → replaces the whole table; on any parse error leaves
    the table **empty** and returns false. Never throws.
  - `static Reading reading(int pid)` → null if not in the table.
  - `static Range range(int pid, Situation s)` → the row for `s`, else the `ANY` row, else null.
  - `static Verdict check(int pid, Situation s, double value)` → `NOT_APPLICABLE` if the pid is
    in `not_applicable`; `NO_RANGE` if `range()` is null; `OK` inside normal; `WATCH` inside
    critical; else `BAD`.
  - `static String notApplicableReason(int pid)` → null unless listed.

JSON shape (fixture and real asset use the same shape):

```json
{
  "version": 1,
  "readings": [
    {
      "pid": "0x2000", "unit": "psi", "dial": [0, 4000],
      "what_it_is": "…", "low_means": "…", "high_means": "…",
      "ranges": [
        {"situation": "cranking", "normal": [500, 1500], "critical": [300, null],
         "source": "…", "confidence": "published"}
      ]
    }
  ],
  "not_applicable": [{"pid": "0x23", "why": "…"}]
}
```

`confidence` is one of `published` (two or more independent public sources), `single_source`,
`owner_measured`. The fixture holds made-up numbers for tests only, not real specs.

- [ ] **Step 1: Write the fixture and failing tests.** Fixture: pid `0x2000` with a `cranking`
  row normal [500,1500] critical [300,null] and an `any` row normal [0,3500] critical [0,4000];
  pid `0x23` under `not_applicable`.

```java
@Before public void load() { assertTrue(PidToleranceEngine.load(getClass().getResourceAsStream("/pid_ranges_fixture.json"))); }
@Test public void situationRowWinsOverAny() {
    assertEquals(500, PidToleranceEngine.range(0x2000, Situation.CRANKING).minNormal, 0);
    assertEquals(Situation.ANY, PidToleranceEngine.range(0x2000, Situation.DRIVING).situation);
}
@Test public void verdicts() {
    assertEquals(Verdict.OK, PidToleranceEngine.check(0x2000, Situation.CRANKING, 800));
    assertEquals(Verdict.WATCH, PidToleranceEngine.check(0x2000, Situation.CRANKING, 400));
    assertEquals(Verdict.BAD, PidToleranceEngine.check(0x2000, Situation.CRANKING, 200));
    assertEquals(Verdict.NO_RANGE, PidToleranceEngine.check(0x0C, Situation.DRIVING, 1500));
    assertEquals(Verdict.NOT_APPLICABLE, PidToleranceEngine.check(0x23, Situation.DRIVING, 9000));
}
@Test public void nullCriticalEndIsUnbounded() {
    assertEquals(Verdict.WATCH, PidToleranceEngine.check(0x2000, Situation.CRANKING, 99_999));
}
@Test public void malformedJsonLeavesTableEmptyAndReportsFailure() {
    assertFalse(PidToleranceEngine.load(new ByteArrayInputStream("{ nope".getBytes(UTF_8))));
    assertNull(PidToleranceEngine.reading(0x2000));
    assertFalse(PidToleranceEngine.load(null));
}
```

- [ ] **Step 2: Run, expect FAIL:** `... --tests 'com.autosentry.app.diagnostics.PidRangesTest'`
- [ ] **Step 3: Implement** the interface in `PidToleranceEngine.java` with `org.json`, next to
  the old code. Leave the old `static {}` table, `Tolerance`, `get`, `checkTolerance` and
  `explainAnomaly` in place so the app still builds; Task 4 deletes the first four, Task 5
  deletes `explainAnomaly`.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — "Load reading ranges from a JSON table".

---

### Task 3: The sourced 7.3L range table

**Files:**
- Create: `app/src/main/assets/pid_ranges_7_3L.json`
- Create: `docs/PID_RANGES_7_3L.md` (one section per reading: values, situation, every source
  with link/title, and conflicts found)
- Test: `app/src/test/java/com/autosentry/app/diagnostics/PidRangesAssetTest.java`

**Interfaces:**
- Consumes: the JSON shape from Task 2.
- Produces: the real table that Tasks 4–5 and Phase 2 read.

Required coverage. A row may be left out only if no public source was found; the doc then says
"no source found" for it.
- ICP (0x2000): `engine_off`, `cranking`, `warm_idle`, `driving`.
- IPR duty (0x2001): `warm_idle`, `driving`.
- Engine oil temp (0x5C): `warming_up`, `any`. Resolve the conflict with
  `app/src/main/assets/oil_temp_spec_7_3L.md` (221–229 °F "acceptable") in the doc.
- Battery voltage (0x42): `engine_off`, `cranking`, `any` (running).
- Boost (0x1005), MAP (0x0B, 0x2002), BARO (0x33, 0x2003), EBP (0x2004): at least
  `engine_off` and `warm_idle`; note that 0x0B and 0x2002 are absolute pressure.
- RPM (0x0C): `warm_idle`, `any`. Speed (0x0D): `any` only if a source exists.
- `not_applicable`: 0x23 (HEUI, no rail sensor), 0x05 (PCM has no real coolant reading, see
  `docs/FORD_73_PIDS_AND_KOEO.md`).
- Fuel pressure (0x0A): the current 16–22 psi is wrong. Either source a 7.3L range or list it as
  not applicable because the 2001 capture shows the PCM doesn't answer it. Say which in the doc.
- Every reading has `what_it_is`, `low_means`, `high_means` in AutoSentry's own plain words
  (short sentences, no jargon without a few-word explanation).

- [ ] **Step 1: Write the failing asset test.**

```java
// load from file: new FileInputStream("src/main/assets/pid_ranges_7_3L.json") (tests run in app/)
@Test public void loads() { assertTrue(PidToleranceEngine.load(asset())); }
@Test public void everyRangeHasSourceAndKnownConfidence() { /* non-blank source; confidence in {published, single_source, owner_measured} */ }
@Test public void unitsMatchCatalog() { /* for each reading: PidCatalog.get(pid) != null && unit.equals(catalog.unit) */ }
@Test public void normalSitsInsideCritical() { /* minCritical <= minNormal <= maxNormal <= maxCritical */ }
@Test public void everyReadingHasAllThreeTexts() { /* what_it_is, low_means, high_means non-blank */ }
@Test public void requiredCoverage() {
    assertNotNull(PidToleranceEngine.range(PidCatalog.FORD_ICP, Situation.CRANKING));
    assertNotNull(PidToleranceEngine.range(PidCatalog.FORD_ICP, Situation.WARM_IDLE));
    assertEquals(Verdict.NOT_APPLICABLE, PidToleranceEngine.check(0x23, Situation.DRIVING, 1));
    assertEquals(Verdict.NOT_APPLICABLE, PidToleranceEngine.check(0x05, Situation.DRIVING, 1));
}
```

- [ ] **Step 2: Run, expect FAIL** (asset missing).
- [ ] **Step 3: Research.** Public sources only (Ford service publications, published 7.3L
  diagnostic guides, public forum posts with numbers, SAE docs). Write `docs/PID_RANGES_7_3L.md`
  first, then the JSON from it. Where sources disagree, take the more cautious band and say so.
  If ICP cranking or warm-idle can't be sourced, stop and report it: those two are the point of
  the feature.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — "Add sourced 7.3L reading ranges".

---

### Task 4: Dials and alert line use the situation

**Files:**
- Modify: `app/src/main/java/com/autosentry/app/ui/GaugeScale.java`
- Modify: `app/src/test/java/com/autosentry/app/ui/GaugeScaleTest.java` (load the Task 2
  fixture in `@Before`; replace hard-coded oil-temp/coolant/battery numbers with fixture-based
  cases)
- Modify: `app/src/main/java/com/autosentry/app/obd/LiveReadings.java` (add
  `public static volatile EngineWatch.State engineState = EngineWatch.State.KEY_OFF;`)
- Modify: `app/src/main/java/com/autosentry/app/service/TrackingService.java:1161` (after
  `engineWatch.update`, set `LiveReadings.engineState = engineWatch.state()`; also at :445)
- Modify: `app/src/main/java/com/autosentry/app/App.java` (load the asset in `onCreate`; on
  false, `AppLog.e(this, "Ranges", "pid_ranges_7_3L.json failed to load; no ranges shown")`)
- Modify: `app/src/main/java/com/autosentry/app/ui/MainActivity.java` (`updateTiles`,
  `rebuildTiles`)

**Interfaces:**
- Consumes: `Situation`, `Situation.Tracker`, `PidToleranceEngine.reading/range/check`.
- Produces:
  - `GaugeScale.forPid(int pidId, Situation s)` — dial from `Reading.dialMin/dialMax`, else the
    `PidCatalog` display range, else null; normal band from `range(pid, s)`, else NaN.
  - `GaugeScale.level(int pidId, Situation s, double value)` — `OK`/`NO_RANGE`/`NOT_APPLICABLE`
    → `Level.OK`, `WATCH` → `Level.WATCH`, `BAD` → `Level.CRITICAL`. `WARM_UP_PIDS` is removed
    (the `WARMING_UP` situation replaces it).
  - `MainActivity` holds one `Situation.Tracker`; each `updateTiles()` classifies from
    `LiveReadings.engineState` and the values for `SPEED`, `ENGINE_OIL_TEMP`, `0x04`,
    `COMPUTED_BOOST`, feeds the tracker, and when the tracked situation changes calls
    `rebuildTiles()` before drawing.

- [ ] **Step 1: Update `GaugeScaleTest`** to the new signatures, plus:
  `levelUsesTheSituationRow` (fixture ICP 400 → `WATCH` cranking, `OK` driving) and
  `notApplicableHasNoAlarm` (0x23 → `Level.OK`).
- [ ] **Step 2: Run, expect FAIL** (compile errors on new signatures).
- [ ] **Step 3: Implement** the GaugeScale, LiveReadings, TrackingService, App and MainActivity
  changes above, then delete the old `static {}` table, `Tolerance`, `get` and `checkTolerance`
  from `PidToleranceEngine`.
- [ ] **Step 4: Run** `bash ./gradlew :app:testDebugUnitTest` (all tests) **and**
  `bash ./gradlew :app:assembleDebug`; both must pass.
- [ ] **Step 5: Commit** (include Task 2's files if not yet committed) — "Judge readings by
  driving situation".

---

### Task 5: Plain-English explanation in the alert line and detail dialog

**Files:**
- Create: `app/src/main/java/com/autosentry/app/diagnostics/ReadingExplainer.java`
- Test: `app/src/test/java/com/autosentry/app/diagnostics/ReadingExplainerTest.java`
- Modify: `app/src/main/java/com/autosentry/app/ui/MainActivity.java` (`updateAlert` uses
  `alertLine`; `showReadingDetails` puts `details(...)` right after the "Now:" line)

**Interfaces:**
- Consumes: `PidToleranceEngine`, `Situation`, `PidCatalog.Pid`.
- Produces (Phase 3 uses `details` as its fallback text):
  - `static String verdictWord(Verdict v)` → `"Good"`, `"Watch"`, `"Bad"`,
    `"No range known"`, `"Doesn't apply to this truck"`.
  - `static String alertLine(PidCatalog.Pid def, Situation s, double value)` →
    `"<name>: <value> <unit> is <below|above> normal (<min>–<max> <unit> when <label>). <low_means|high_means>"`
  - `static String details(PidCatalog.Pid def, Situation s, Double value)` → lines, in order:
    1. `"<verdictWord> for <label>"` (or `"No live value"` when `value` is null)
    2. `"Normal when <label>: <min>–<max> <unit>"` (omitted when no range)
    3. `what_it_is`
    4. `low_means` if below normal, `high_means` if above (omitted when OK or no value)
    5. `"Range source: <source> (<confidence>)"` (omitted when no range)
    For `NOT_APPLICABLE`: `"Doesn't apply to this truck: <why>"` only.
  Numbers use `def.formatValue`.

- [ ] **Step 1: Write failing tests** against the Task 2 fixture: `alertLineBelowNormal`
  (ICP 400 cranking contains "below normal" and "500–1500 psi when cranking"),
  `detailsOkOmitsMeaning`, `detailsNoValueSaysSo`, `detailsNotApplicableShowsReasonOnly`,
  `detailsNoRangeSaysNoRangeKnown`.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement** `ReadingExplainer`, wire it into `MainActivity`, and delete
  `PidToleranceEngine.explainAnomaly`.
- [ ] **Step 4: Run** all unit tests and `assembleDebug`; both pass.
- [ ] **Step 5: Commit** — "Explain each reading in plain English".

---

## After Phase 1

Push, update PR #40's description, and let CI build the debug APK so the owner can try it on the
tablet. Then write the Phase 2 plan (training data and Unsloth notebook from
`pid_ranges_7_3L.json`) and the Phase 3 plan (in-app model).
