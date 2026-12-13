# AutoSentry

built for the 7.3L Power Stroke.**

Pair an OBDLink adapter once. From then on, every time the key turns and the
wait-to-start light comes on, AutoSentry wakes up and records the truck.
It tracks mileage and engine hours and warns you before maintenance is due.
When a service comes due, it shows you the parts for that job. It also keeps
a service history, backed by receipts, that you can show a buyer when you
sell the truck.

## MPG and PID availability

**MPG is calculated by AutoSentry; it is not a value read directly from the
truck.** Instant MPG is calculated from vehicle speed and mass airflow (MAF),
using diesel air/fuel-ratio and fuel-density assumptions. Trip MPG is distance
divided by estimated fuel used. These values depend on the readings and
assumptions available to the app, so they are estimates rather than a direct
measurement of fuel economy by the truck computer.

Trip MPG shows only when the truck reports MAF or fuel rate, so it doesn't
show on the target truck yet. Real MPG for the target 2000
F-250 7.3L is still in progress: this engine has no MAF sensor, and it may not
answer the standard fuel-rate PID. Ford's fuel-quantity PID (MFDES) is
experimental and must be validated on the truck before it can be used.

AutoSentry discovers standard supported PIDs when the truck answers at
connection time; it does not assume every vehicle supports every OBD-II
reading. A reading marked **not available** or **truck didn't answer** means
the truck or the module that provides it did not return a usable response. The
computer may be asleep (for example, with the key off), the bus may not be
ready, or that vehicle/module may not support or answer that PID. It does not
necessarily mean the adapter is broken. The Checks tab's Truck Systems scan
reports responding modules and readings; it can also probe Ford enhanced
readings, which are separate from standard OBD-II PIDs.

Readings are labeled by what they represent:

- **Measured:** reported by the truck, adapter, or GPS.
- **Recorded:** saved by AutoSentry over time, such as trip distance and
  service history.
- **Calculated:** derived by the app, including Instant MPG and trip MPG.
- **Recommended:** maintenance or parts guidance, not a truck measurement.
- **Unavailable:** no usable response was received for that reading.

---

## The problem

- 7.3L trucks are 20+ years old and sell for close to what they cost new.
  Owners keep them running with strict, disciplined maintenance.
- Service records live in memory, shoeboxes, and spreadsheets. CARFAX only
  sees work done by dealers and shops, so driveway maintenance and upgrades
  never show up.
- OBD apps get opened once and forgotten. When the truck acts up, nobody
  was recording.

## The solution

### Zero friction
- Connect the adapter once. After that, key on means monitoring on.
  There's no app to open and no trip to start.
- Recording starts at key-on, so cranking and hard-start data is already
  saved when a crank/no-start happens.
- When something sounds off, the owner opens the app and nothing is missing.

### Dashboard
- Live readings the owner chooses as important to them.
- Engine hour and mileage tracking.

### Maintenance tracking
- On first setup, the owner estimates when each item was last serviced.
  Every item is tracked from day one, and the estimates are labeled as estimates.
- Every maintenance category tracks its own miles, engine hours, and time
  since last service. Whichever limit comes first sets the due date.
- Oil is the most frequent item, not a special case.
- Fuel filter: every other oil change while running the stock filter.
- Alerts fire before service is due, early enough to order parts and have
  them arrive in time.

### Verified history
- Log maintenance and upgrades with receipts and photos.
- Each record shows how it was verified:
  - Bought through AutoSentry: confirmed by order data
  - Receipt matched to the owner (e.g., last 4 of the card)
  - Receipt plus photo of the installed part
  - Receipt attached, not matched (gifted parts)
  - Estimated / self-reported
- Resale report: a CARFAX-style report for your truck, including DIY work,
  backed by miles and hours the app recorded itself.

## Business model

AutoSentry is focused on the 2000 F-250 7.3L and the owners who keep these
trucks running. Supplier and sponsor support is intended to help fund that
vehicle-specific maintenance and history software; paid placements will be
labeled and won't change diagnostic readings or maintenance guidance.

- **Supplier placement (primary):** parts suppliers pay to be in front of
  owners at the moment a service comes due. These are high-intent buyers:
  maintenance is a necessity to keep the truck on the road, not an
  impulse buy.
- **Affiliate commission** on parts bought through the app.
- **Resale report:** a one-time purchase when the owner sells.
- **Trust rule:** the trust is in what the app says about the truck.
  AutoSentry is the observer, not the supplier. Readings, codes, due dates,
  alerts and the resale report are never for sale. Offers stay on the Deals
  tab under scheduled maintenance, are labeled, and come from sellers who
  stand behind their own parts.

## Why the 7.3L first

- Owners are loyal to proper maintenance and keep these trucks for life.
- They already think in engine hours and miles, and already keep records.
- The community is tight: forums, Facebook groups, and YouTube channels,
  where word of mouth moves fast.
- There's no good software for them. FORScan diagnoses but doesn't track
  maintenance. CARFAX doesn't know engine hours or DIY work.
- It's a rebellion against new vehicles: keep the truck you trust running
  forever.

## Why it wins

1. **Zero friction:** it fits into starting the truck. There's nothing to
   remember.
2. **It owns the service history:** months of verified records mean owners
   don't switch.
3. **Nobody else has this data:** miles and engine hours the app measured,
   tied to verified service records.

## Principles

- Label data clearly as measured, recorded, calculated, recommended, or
  unavailable.
- Alerts must be accurate. The community forgives nothing.

## What we're adding

**Already working:** auto-start at key-on, live dashboard,
mileage and engine-hour tracking, oil
life, service schedule with due-soon alerts, a maintenance log with photos,
a setup wizard, and a key-on check with crank timing on every start.

**In progress, in priority order:**

1. **Last-service estimates at setup.** Ask the owner when each item was
   last done. Today an item with no record counts from the day AutoSentry
   started tracking, so its first alert can come long after it was really due.
2. **One system for every item.** Oil moves into the general schedule
   instead of running on its own.
3. **Engine hours for every item.** Items are checked by miles and by
   months, whichever comes first. Engine hours are tracked for oil only,
   and oil life still counts miles only, so idling adds no oil wear.
4. **Fuel filter rule.** Every other oil change on the stock filter, with
   a stock vs. aftermarket filter setting.
5. **Verification level on every record.** From "bought through
   AutoSentry" down to "self-reported."
6. **OBDLink recommendation in setup.** MX+ or LX. The app uses classic
   Bluetooth, and the CX is Bluetooth Low Energy only, so it won't connect.
7. **Fault codes on the Checks tab.** Built, not yet tested on the truck:
   stored and pending codes read at every connect, a clear-codes button
   (key on, engine off only), and 206 7.3L codes, each with its severity
   and what to check shown right under it. A read that gets no real
   answer is retried, up to 3 tries per mode, and if it still fails the
   tab says "Couldn't read trouble codes" with the reason and a Try Again
   button, never "no codes". Clear Codes only works after a read that
   succeeded, and the codes from just before each clear are kept on the
   tab. The Truck Systems scan (Checks tab) reports every module and PID
   this truck answers.
8. **Deals tied to each service alert.** The right parts for the job
   that's coming due.
9. **Resale report export.** A PDF of the verified service history.
10. **Opt-in anonymous data sharing.** Needed to show suppliers how many
    trucks are coming due for each part. The app keeps all data on the
    phone today.
11. **Real MPG on the 7.3L.** The truck has no MAF sensor and likely doesn't
    answer the standard fuel-rate PID, so MPG needs Ford's fuel-quantity
    PID (MFDES, experimental in the PID catalog) instead.

## Roadmap

- Other makes, models, and engines through configurable vehicle profiles.
- Direct supplier partnerships once the numbers show demand.

---

## How it works

Landing page: https://amresthtx.github.io/autosentry2/ (source in `site/`, published by `.github/workflows/pages.yml`).

- **Automatic key-on tracking** — full-power monitoring (CPU awake, 4 polls a second, GPS, 1-second reconnects) runs only while the engine is turning and a trip is open. With the truck off the monitor drops to low power: adapter link closed so it can sleep, no GPS, no wake lock, and an exact alarm wakes the tablet every 15 seconds for one quick key-on check (unlocking the tablet or plugging in power checks at once). A trip starts within seconds of key-on even if the app was never opened. It restarts itself after a reboot, an app update, or a system kill (15-minute watchdog). A dropped link mid-drive is retried immediately and the gap is filled from GPS when location is allowed; the trip closes once the truck has been off (or the adapter silent) for 2 minutes. Only typing STOP or turning auto-tracking off keeps it down.
- **Connection test** — Account > Test OBD Connection checks background-start permission, location, Bluetooth, the adapter link, adapter ID, OBD-port voltage, whether the truck computer answers, and live RPM/speed/oil temp, and says which step failed.
- **Key-on check (KOEO)** — every key cycle, before cranking, AutoSentry snapshots battery voltage at the OBD port, every standard reading the truck answers (plus the 7.3L's Ford oil temp), and stored and pending trouble codes. It then times the crank (RPM above 0 but under 500), counts tries, and records the lowest cranking voltage and whether the engine started. Reports are on the Checks tab; **Run Key-On Check** takes one on demand with the key ON and the engine off. Ford's commanded self-tests (on-demand KOEO self-test, injector buzz test, glow plug test) are not sent: their 7.3L request bytes aren't verified here, and the buzz test energizes injectors.
- **Injection Pressure Check** — engine running, in park: tap the button on the Checks tab and rev slowly for 40 seconds. AutoSentry reads RPM, ICP and IPR duty together and calls the pattern: healthy, IPR working hard (leak, weak pump or IPR stuck open), pressure not keeping up, IPR barely driven (IPR stuck closed or ICP sensor reading high, like P1210), or ICP jumpy (suspect the sensor). Reads only; the truck doesn't report desired ICP, so it reads the pattern, not Ford's own test.
- **Cylinder Balance by Sound (experimental)** — at a steady idle, the phone records 12 seconds of engine sound and, using live RPM, folds it over one engine cycle to compare the 8 firings. It flags a slot that stands out the same way all the way through, and whether the loud slots follow one bank (a sign of an exhaust leak on one side). It can't name the cylinder (no timing mark), and its thresholds aren't validated yet. The recording isn't saved.
- **Deep sweep** — an opt-in checkbox on the Truck Systems screen sweeps the rest of the PCM's 1000-1FFF reading space (reads only) to look for per-cylinder data, and flags runs of 8 same-length readings as possible per-cylinder sets.
- **Pick your readings** — the list button in the Dashboard toolbar lists every supported reading (about 35, including coolant, load, EGR, torque, injection timing and, on the 7.3L, Ford ICP and IPR); ones the truck hasn't confirmed are labeled instead of hidden. The dashboard has a left menu, a light toolbar, and a grid of dial tiles with a white needle, round-number scale, colored value and the name underneath (the colors are per gauge and don't mean anything; an out-of-range gauge gets an amber or red border). The zoom buttons change how many tiles fit across, and holding a tile moves or removes it.
- **Ford PID discovery** — `tools/obd_probe.py --pids <file>` tries every 4-digit Mode 22 PID in a list you wrote from public sources, and `--sweep 1000 1500` tries a hex range. Answers, refusals and silence are reported separately, with raw bytes. `--catalog` prints a ready-to-paste catalog line and a provenance row for each PID that answered. Clean-room rule: never feed it another scan tool's PID or configuration files (see `docs/PROVENANCE.md`).
- **Graphs and recording** — Dashboard > Graphs and recording draws the dashboard's readings over the last 1, 5 or 20 minutes (the line breaks where the truck gave no answer) and records them once a second to a CSV file in `Downloads/AutoSentry`.
- **Honest labels** — every reading carries a trust level: standard (SAE J1979), published (several public sources), unverified (one source), calculated, or confirmed (captured on this truck; none yet). Hold a gauge and pick About this reading to see the request, formula and source. A reading the truck doesn't answer is labeled "truck didn't answer", dropped to a slow retry so it doesn't slow the others, and never filled in.
- **Updates keep your data** — every release APK is signed with one persistent key, so a new release installs over the old one. Pull-request and debug builds install as a separate **AutoSentry Debug** app and never touch the real install. Account > Back up everything saves trips, maintenance, photos and settings to one zip for the cases an update can't cover (uninstalling, a new tablet). See `docs/UPDATES.md`.
- **Trouble codes** — stored and pending codes and the check engine light are read every time the truck starts answering (by the key-on check when the engine is off), and on demand from the Checks tab. On J1850 PWM (the 7.3L) AutoSentry also asks the PCM directly for Ford's continuous-memory codes (service 13 on header C4 10 F1), because generic Mode 03 only returns codes that light the check engine light and the 7.3L keeps most of its faults in memory instead. That request is from published Ford notes and not yet confirmed on a 7.3L: if the truck stays silent it shows as "Couldn't read Ford memory codes", never as none, and the raw reply goes to the debug log. Each code shows its 7.3L meaning, a severity and what to check. A read only says "no codes" when the truck really answered that way: each reply is sorted into codes, none, NO DATA, refused (7F) or failed (timeout, adapter or bus error, garbage), and NO DATA and failures are retried up to 3 times, 500 ms apart. NO DATA counts as none only when the same read proved the PCM is answering: Mode 01 PID 01 reporting zero stored codes and the light off for stored codes, or any real PID 01 or Mode 03 reply for pending. Fewer codes than PID 01's count is an incomplete read. A read that still fails shows "Couldn't read trouble codes after 3 tries" with the reason and a Try Again button, is saved that way across restarts, and is recorded as failed on the key-on report. Retries check RPM between tries, so a crank is never held up: if the starter turns mid-read, the read stops, is recorded as "the engine started before codes could be read", and codes are read again once the engine is running. **Clear Codes** (Mode 04) only runs key on, engine off, after a read that succeeded; it reads the codes once more first and keeps that list (and the light state) on the Checks tab, so a clear never loses the evidence.
- **Truck Systems scan** — Checks > Scan Truck Systems reports the adapter, the bus, every module that answers, every standard reading with its live value, and a Mode 22 sweep of the PCM, as a text report you can share. It only reads.

## Setup wizard

First launch (and Account > Setup Wizard) walks through setup in phases. Phase 1 gets the app talking to the truck: permissions and background start, choosing the paired OBD adapter, running the truck connection test, choosing duty cycle and odometer, and picking the dashboard readings. Each step saves as you go. Later phases ship as further wizards; `AppSettings.getSetupPhaseDone` records how far you got.

## Architecture

```
obd/            ELM327Adapter, DTCReader, DtcDictionary, VINDetector, TruckProbe
                — adapter communication, vehicle responses, code decoding,
                the 7.3L trouble-code list, and the Truck Systems scan
engine/         OilLifeEngine — mileage, engine-hour, idle, and oil-temperature logic
maintenance/    ServiceInterval, ServiceStatus, MaintenanceScheduleEngine,
                ServiceAlertPolicy
                — vehicle service intervals and due-soon/overdue tracking
fuel/           MpgCalculator — MAF + GPS speed -> instantaneous/interval MPG
gps/            GpsTracker — LocationManager wrapper, no Play Services dependency
service/        TrackingService — foreground OBD + GPS persistence and notifications
service/        TrackingWatchdogWorker — restarts tracking if the system killed it
receiver/       BluetoothConnectionReceiver, BootReceiver — restart tracking on adapter
                connect, reboot, and app update
data/           Room entities/DAOs for PIDs, sessions, trip points, vehicle profile,
                maintenance events, and photo attachments
ui/             MainActivity, DebugLogActivity, LogMaintenanceActivity,
                MaintenanceHistoryActivity
```

All storage is local (Room + SharedPreferences). No account or cloud dependency is required for the monitoring workflow.

## Truck Systems scan (read-only)

Open **Truck Systems** in the app and tap Run Scan. By default the scan only listens for 30 seconds and sends the truck nothing. Tick *Send read requests* to also ask the truck (a few minutes). A read-only lock (`ReadOnlyGuard`) sits on the adapter's single write point for the whole scan, and the report lists every request that went out. Each report is saved to Downloads/AutoSentry as text and JSON. The VIN is hidden unless *Show the VIN* is ticked.

## Building

```bash
./gradlew assembleRelease
```

Outputs to `app/build/outputs/apk/release/app-release.apk`. Local and pull-request builds use the debug key unless persistent signing credentials are configured; published GitHub release builds require the persistent key described below.

The version and build number show in the title bar (e.g. `v0.1.0 (build 41)`). CI builds use the GitHub Actions run number; local builds are build 1.

### Installing updates without losing data

Android keeps AutoSentry's local data when an APK is installed as an update. Keep the application ID (`com.autosentry.app`) unchanged, install a build with a higher version code, and sign every update with the same key. Do not uninstall AutoSentry or clear its storage.

**On the truck tablet, install only the APKs from GitHub Releases.** Every release since build 97 is signed with the persistent key (certificate SHA-256 `791d256b…a48183a7`), so each one installs over the last with trips, service history, photos and settings intact. Anything else is built so it can't collide with that install:

- Debug builds (Android Studio, `assembleDebug`, pull-request CI) install as a separate **AutoSentry Debug** app, `com.autosentry.app.debug`, with their own data.
- A release built without the persistent key gets `com.autosentry.app.local` and a `-local` version, instead of a debug-signed APK that Android would refuse as an update.

The database survives updates through Room migrations, never a destructive fallback. Each version's schema is exported to `app/schemas`. CI fails if a released version's schema changes, and `DatabaseMigrationsTest` fails if a new version has no Migration in `AppDatabase.MIGRATIONS`. To change an entity: bump `version` in `AppDatabase`, add the Migration, and commit the new schema file.

Published GitHub release APKs use a persistent signing keystore. Create a keystore once and store it securely; add its Base64-encoded contents and credentials as repository Actions secrets named `AUTOSENTRY_RELEASE_KEYSTORE_BASE64`, `AUTOSENTRY_RELEASE_STORE_PASSWORD`, `AUTOSENTRY_RELEASE_KEY_ALIAS`, and `AUTOSENTRY_RELEASE_KEY_PASSWORD`. The workflow requires these secrets for branch-push releases. Pull-request builds may use the debug key and should not be used as release updates.

For example, create a new keystore with `keytool -genkeypair -v -keystore autosentry-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias autosentry`, then Base64-encode the file when adding the secret. Never commit the keystore or its passwords. **If the installed app was signed with a different key, the first update signed by this keystore will be rejected by Android.** Use the same original signing key for the transition; if it is unavailable, back up data before uninstalling because the signing key cannot be changed while preserving Android's app data.
