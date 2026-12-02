# "What does this reading mean?" — design

Date: 2026-12-02. Status: approved by the owner 2026-12-02.

## Why

The owner could see every reading in a scan tool on the 7.3L but couldn't tell what a number
meant or whether it was good or bad. AutoSentry should answer both, in plain English, for any
reading it shows, and let the owner ask follow-up questions.

## Goals

- Tap any reading and get: what it is, the current value, whether it is good, watch, or bad
  *for the current situation* (cranking, warm idle, driving), and why.
- Ask a follow-up in plain words ("is 480 psi ICP bad when cranking?") and get an answer.
- Works in the truck with no signal: everything runs on the tablet.

## Non-goals

- No diagnosis of the whole truck from many readings at once. One reading (plus the situation)
  per answer.
- No commanded tests, no writes to the truck. This feature only reads what the app already reads.
- No cloud AI. No per-question cost, no account.

## Anti-goals (a failure even if it "works")

- **The model states a number it wasn't given.** A made-up spec on a maintenance app can damage
  a truck. Every number in an answer must come from the app.
- **The model disagrees with the verdict.** If the table says "watch", the words must say watch.
- **A healthy reading gets called bad** (or the reverse) because the range table is wrong.
- **An unverified reading is explained as if it were proven.** The trust level
  (`PidCatalog.Trust`) must show up in the answer.

## What exists today

- `PidCatalog.java`: every reading, its formula, and its trust level.
- `PidToleranceEngine.java`: one flat normal range and one critical range per reading;
  `checkTolerance` gives ok / warning / critical; `explainAnomaly` gives a one-line hint. The
  dials (`GaugeScale`) and the alert line (`MainActivity.updateAlert`) use it.
- `MainActivity` detail dialog (around line 860): shows trust, request, formula, source for a
  tapped reading. This is where "Explain" goes.
- `VehicleBaselineProfile.java`: already names situations (`idle`, `highway 60mph`, `wot`,
  `cold_start`).
- `assets/oil_temp_spec_7_3L.md`: oil-temperature bands with sources.

### Problems found in the range table

| Reading | Problem |
|---|---|
| Fuel pressure (0x0A) | Set to 16–22 psi. Commonly quoted 7.3L figures are roughly 45–65 psi (from memory; must be sourced). The 2001 capture says the 7.3 doesn't answer 0x0A at all. |
| Fuel rail pressure (0x23) | The 7.3L is HEUI and has no rail-pressure sensor. Range can never apply. |
| Coolant (0x05) | `FORD_73_PIDS_AND_KOEO.md` says this PCM has no real coolant reading (reads -40). |
| Manifold pressure (0x0B) | Absolute pressure, but the comments talk about vacuum and a wastegate; normal boost would read "warning". |
| Engine oil temp | Table: normal up to 220 °F. `oil_temp_spec_7_3L.md`: 221–229 °F is "acceptable". They disagree. |
| ICP, IPR, EBP, MAP, BARO, boost, FPW, MFDES, TFT | No range at all. ICP and IPR are the most useful readings on this engine. |
| All | One flat range. ICP is normal at a few hundred psi at idle and far higher under load; one band can't describe both. |

## Approaches considered

1. **Table plus small model (chosen by the owner).** The app decides good/bad from a fixed,
   sourced range table. A fine-tuned Qwen3-0.6B gets the facts and writes the explanation and
   answers follow-ups. The model can't invent a spec because it is handed the numbers.
2. **No AI.** Written explanation per reading, plus the verdict. Cheapest and most reliable;
   no free-form questions. (Phase 1 below delivers exactly this, so it is not wasted.)
3. **Model only.** Model answers from memory. Rejected: a 0.6B model confidently invents
   numbers.

## Design

### Phase 1 — a range table you can trust (ships alone, no AI)

- Ranges become **per situation**: `cranking`, `cold_idle`, `warm_idle`, `driving`,
  `heavy_load`, plus `any` for readings that don't depend on it. The app picks the situation
  from RPM, speed, oil temperature and load, all of which it already reads.
- Every range row carries a **source** and a **confidence**, the same rules as
  `docs/PROVENANCE.md` (public sources only; clean-room). A reading with no sourced range says
  "no range known" instead of guessing.
- Each reading gets a short written **what it is** line and, per verdict, a **what it could
  mean / what to check** line. These are AutoSentry's own words.
- Remove or mark not-applicable the ranges that can't apply to the 7.3L (rail pressure,
  coolant), fix fuel pressure and manifold pressure, settle the oil-temperature conflict.
- The table lives in one asset file (`assets/pid_ranges_7_3L.json`) so the app, the training
  script and the tests all read the same data. `PidToleranceEngine` loads from it; its public
  methods keep working for `GaugeScale` and the alert line.
- The detail dialog shows the verdict, the range for the current situation, and the written
  lines. This already answers "what does it mean, is it good or bad" with no model.

### Phase 2 — train the explainer

- **Base model:** Qwen3-0.6B (Apache 2.0). Thinking mode off for speed.
- **Training data**, generated by a script from the Phase 1 table:
  - Input: the facts block the app will send (below) plus a question.
  - Output: a plain-English answer that uses only those facts.
  - Cover every reading × situation × verdict × trust level, with varied questions
    ("good or bad?", "what is this?", "what should I check?", "what's normal?").
  - **Refusal-to-guess examples:** questions whose answer isn't in the facts ("what's the torque
    on the injector hold-down?") → "I don't have that number."
  - Answers drafted by a larger model and spot-checked by hand. Target ~2,000–3,000 examples.
- **Training:** Unsloth LoRA fine-tune on a free Google Colab GPU, from a notebook kept in
  `tools/llm/`. Export to GGUF, 4-bit (expected roughly 400–500 MB).
- **Automatic checks** on a held-out set before a model is accepted:
  - every number in an answer appears in its facts block;
  - the answer's verdict word matches the given verdict;
  - unverified readings mention that they're unverified.
  A model is shipped only if it invents a number in no more than 2 % of held-out answers and
  never states the wrong verdict (Claude's call; the in-app check below catches the rest).

### Phase 3 — in the app

- An **Explain** button in the reading's detail dialog, and an "Ask about this" text box for
  follow-ups.
- The app builds a **facts block** and sends it with the question:

  ```
  Reading: Injection Control Pressure
  Value: 480 psi
  Situation: cranking
  Normal for this situation: <from table>  Verdict: <ok|watch|bad>
  Trust: published, not yet confirmed on this truck
  What it is: <table line>
  If out of range: <table line>
  ```
- After the model answers, the app runs the same number check as training. If the answer
  contains a number not in the facts, or the wrong verdict, it shows the Phase 1 written text
  instead.
- Runtime: llama.cpp on the tablet (Unsloth exports GGUF directly). Runs on a background
  thread; the verdict and the written text show at once, the model's words fill in after.
- **Model download:** not inside the APK. The first time the owner taps Explain, the app offers
  to download the model (~0.5 GB) over Wi-Fi and checks its SHA-256 (built into the app).
  The file is an asset on its own GitHub release of this repo (public, so no login), under a
  fixed tag such as `model-explainer-v1`, giving a stable URL
  `https://github.com/AmResthtx/autosentry2/releases/download/<tag>/<file>.gguf`.
  That release must **not** be marked "latest": `site/index.html` links its Download buttons
  to `releases/latest`, which must keep pointing at the APK. Its tag must not end in
  `-buildN`, which `build.yml` reads as an app build number. A new model gets a new tag and a
  new hash in the app; the old release stays so older app versions keep working. Without the
  model, Explain shows the Phase 1 text. The APK size stays as it is.
- **Follow-ups:** each question is sent with a fresh facts block plus the last two questions and
  answers from the open dialog. Nothing is saved after the dialog closes.
- **No live value** (engine off, truck didn't answer): the facts block says so; the answer
  explains the reading and its ranges without a verdict.
- **Low memory:** if loading the model fails or the tablet reports too little free memory, the
  app shows the Phase 1 text and says why.

## Constraints

- Clean-room rule (`docs/PROVENANCE.md`) applies to range values and wording: public sources
  only, recorded per row.
- minSdk 24, Java app, release APKs from GitHub Actions (`docs/UPDATES.md`).
- Training can't run in this cloud container (no GPU). Colab or the owner's own GPU.
- The tablet's RAM is unknown; a 4-bit 0.6B model needs roughly 0.6–1 GB free while it runs.

## Decided by the owner

- Approach 1 (table plus small model).
- Qwen3-0.6B as the model.
- Unsloth for fine-tuning.
- Stock (not abliterated) base model.
- Model file hosted as a GitHub release asset of this repo.

## Calls made by Claude (owner can overrule)

- Three phases, Phase 1 shippable on its own.
- Per-situation ranges, table as one JSON asset shared by app, training and tests.
- Fallback to written text whenever the model's answer fails the number/verdict check.
- Model downloaded on first use, not bundled in the APK.
- llama.cpp as the on-device runtime.

## Left to the builder

- Exact situation thresholds (what RPM/speed/temperature counts as warm idle, etc.).
- How llama.cpp is packaged for the Java app (JNI module built with the NDK, or a maintained
  prebuilt library), as long as it works on minSdk 24.
- Prompt template wording, LoRA settings, number of training steps.
- Which larger model drafts the training answers.
