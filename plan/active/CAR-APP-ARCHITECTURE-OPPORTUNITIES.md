# Car app architecture opportunities

Status: foundations implemented in `drivemem` (`CarDb` v41), and the DriveSync Android client is built (`com.geely.drivemem.sync`: `DriveSyncEngine`, `DriveSyncManager`, `HttpDriveSyncTransport`, `AndroidDriveSyncStore`, with `TelemetryCompanionSection` in the UI). Checked against the code 2026-11-29. Still open: the `ComfortActivity` card/panel split (the file is still about 3,975 lines), and the pure-JVM extractions named `PeriodAggregator`, `TripEditOverlay` and `DiaryDeduplicator` (no such classes found; `CareScheduleEngine`, `TcoCalculator` and `DailyStatsCache` exist).  
Scope: structural and data-layer improvements inside `drivemem` identified while designing DriveSync v1 and the standalone `DriveCompanion` server.

This note complements (rather than duplicates) [the SQL and data-layer improvement plan](SQL-DATA-LAYER-IMPROVEMENT-PLAN.md), [the runtime efficiency review](RUNTIME-EFFICIENCY-REVIEW.md), and [the atomic sync and server roadmap](SYNC-PROTOCOL-ROADMAP.md). Each item below targets pain points on the head unit—such as manual SQLite row-ID shifting during backup restore, 90-day raw telemetry expiry erasing unmaterialized trip metadata, scattered write/cache invalidation paths, and multi-thousand-line UI/domain classes—while making two-way DriveSync v1 simpler and safer.

---

## Opportunities

### 1. First-class immutable `uid`s across all synced domain tables

- **Evidence:** In [`CarDb.java`](../../drivemem/src/main/java/com/geely/drivemem/car/CarDb.java), newer tables (`toll_booth`, `toll_passage`, `parking_cost`, `diary_event`) declare `uuid TEXT NOT NULL UNIQUE`, whereas core tables (`charge_session` at line 133, `trip` at line 172, `battery_health_reading` at line 193, `trip_edit` at line 373, `valet_session` at line 406, and `aux_12v_reading` at line 447) rely solely on auto-increment integer `id`. Because backups renumber integer primary keys on restore, [`AppBackup.java`](../../drivemem/src/main/java/com/geely/drivemem/util/AppBackup.java#L101) (`ID_PREFS`, lines 101–107) has to translate five `SharedPreferences` row-ID pointers manually, [`DbMerge.java`](../../drivemem/src/main/java/com/geely/drivemem/util/DbMerge.java#L113) (lines 41–71, 113–120) must negate and shift live IDs across 16 tables and rewrite foreign-key columns, and `DbMerge.overlaps()` (lines 84–94) must abort merging entirely whenever live and backup timelines overlap.
- **Improvement:** Add an immutable UUID `uid` generated at row creation time to every synced domain table (`trip`, `charge_session`, `valet_session`, `trip_edit`, `battery_health_reading`, `aux_12v_reading`) and reference parents by `uid` rather than mutable local integer `id`.
- **Benefits:**
  - Eliminates fragile `ID_PREFS` offset patching during backup restores.
  - Allows idempotent `INSERT OR IGNORE` / `uid`-based backup merges even when live data and a backup overlap.
  - Gives DriveSync v1 native, stable record keys without synthesizing surrogate IDs on export.

### 2. Materialized closed-trip summaries & permanent `charge_curve` snapshots

- **Evidence:** [`CarDb.java`](../../drivemem/src/main/java/com/geely/drivemem/car/CarDb.java#L152) (lines 152–180, 210–213) intentionally omits `distance_km`, `odo_start_km`/`odo_end_km`, `soc_start_pct`/`soc_end_pct`, `max_speed_kmh`, and duration columns from `trip`, joining against `telemetry_sample` instead—even though `telemetry_sample` is pruned after 90 days. Meanwhile, [`DailyStatsProvider.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/DailyStatsProvider.java#L39) (lines 39–46) compensates for expensive aggregation scans with an unbounded static `DAY_CACHE` cleared manually via `forgetDays()` whenever history changes.
- **Improvement:** Materialize summary columns (`distance_km`, `duration_s`, `moving_s`, `odo_start_km`, `odo_end_km`, `soc_start_pct`, `soc_end_pct`, `soc_raw_start_pct`, `soc_raw_end_pct`, `max_speed_kmh`, `avg_temp_c`) onto `trip` when a trip closes, and store compact downsampled `charge_curve` snapshots permanently per closed `charge_session`.
- **Benefits:**
  - Preserves trip metrics and charging curves indefinitely after `telemetry_sample` retention pruning runs.
  - Replaces multi-table `telemetry_sample` joins during DriveSync batch building and UI period views with flat row reads.
  - Cuts cold-open query latency on the MediaTek head unit without relying on process-lifetime static map caches.

### 3. Single transactional change-journal / outbox + `dirty_dates` recompute

- **Evidence:** [`CarDb.java`](../../drivemem/src/main/java/com/geely/drivemem/car/CarDb.java#L211) treats `daily_stat` as frozen past-day history (`never modified`), while [`DailyStatsProvider.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/DailyStatsProvider.java#L41) notes that late edits (charge cost changes, cross-midnight charges) invalidate frozen state. Furthermore, only some tables track `updated_ms`, `charge_stop_event` (`CarDb.java` lines 414–419) is an ad-hoc outbox for a single event type, and [`CarDiary.java`](../../drivemem/src/main/java/com/geely/drivemem/state/CarDiary.java#L46) publishes `EntityBus` change notifications alongside separate cache/rollup invalidations.
- **Improvement:** Route all syncable mutations—both local car writes and incoming DriveSync v1 Level 2 inbox mutations (`charge.set_cost`, `trip_edit.create`, `toll_passage.set_cost`, etc.)—through one repository transaction helper that:
  1. Appends an ordered `(seq, collection, uid, op, updated_ms)` entry to a unified `sync_change` journal.
  2. Marks touched calendar dates in a `dirty_dates` set so one shared rollup worker recomputes affected `daily_stat` rows cleanly.
- **Benefits:**
  - Eliminates cross-table `updated_ms` polling scans across 11 tables on every sync cycle.
  - Makes historical edits from either the car or `DriveCompanion` automatically consistent with `daily_stat` totals.
  - Consolidates crash-recovery outbox semantics cleanly (building on the atomicity fixes proposed in [the SQL plan](SQL-DATA-LAYER-IMPROVEMENT-PLAN.md)).

### 4. Decomposing monolithic classes along pure-JVM vs. Android/UI boundaries

- **Evidence:** A handful of files carry both UI/Android plumbing and heavy business logic: `ComfortActivity.java` (3,754 lines), `CarDiary.java` (2,291 lines), `DailyStatsView.java` (2,194 lines), `CarDiaryView.java` (1,827 lines), `DailyStatsProvider.java` (1,788 lines), `DiaryEntryDialog.java` (1,775 lines), and `MqttReporter.java` (1,709 lines). Notice [`CarDiary.java`](../../drivemem/src/main/java/com/geely/drivemem/state/CarDiary.java#L40) (lines 40–41) already demonstrates how productive pure-JVM calculation helpers (`computeDueStatuses`, `parseBundled`) are for fast unit tests.
- **Improvement:** Extract pure-Java/JVM domain modules with zero `android.*` or `R.*` dependencies—such as `CareScheduleEngine`, `TcoCalculator`, `PeriodAggregator`, `TripEditOverlay`, and `DiaryDeduplicator`—and split `ComfortActivity` into focused card/panel controllers.
- **Benefits:**
  - Lets `DriveCompanion` (Elixir) and `drivemem` (Java) share exact semantics verified against golden test vectors without needing an Android emulator to test business math.
  - Shrinks UI activity/view files to thin state bindings and canvas/widget layout code.

### 5. Separating durable domain configuration from ephemeral `SharedPreferences`

- **Evidence:** [`Prefs.java`](../../drivemem/src/main/java/com/geely/drivemem/util/Prefs.java#L70) stores watchdog heartbeats (`beat_*`, `restart_*` at lines 70–74), backup internal state, secret tokens, per-card UI flags, and structured domain settings (`service_km`, `tire_pressure_days`, currency, route-recording toggles) inside one `"drivemem"` `SharedPreferences` XML file, alongside live DB row-ID pointers documented in [`AppBackup.java`](../../drivemem/src/main/java/com/geely/drivemem/util/AppBackup.java#L101).
- **Improvement:** Move structured domain settings (`schedule_config`, currency, vehicle metadata/VIN suffix) into a versioned `domain_config` table in `car.db` with an explicit `updated_ms` timestamp, leaving `SharedPreferences` strictly for process-local/device-local state (watchdog beats, local secrets, local UI preferences).
- **Benefits:**
  - Prevents ephemeral heartbeat writes from racing or polluting domain configuration state.
  - Enables transactional backup/restore and lossless two-way `schedule_config.update` inbox syncing with `DriveCompanion`.

### 6. Conditional `PhoneServer` gating when `DriveCompanion` is enabled

- **Evidence:** [`PhoneServer.java`](../../drivemem/src/main/java/com/geely/drivemem/web/PhoneServer.java#L41) (483 lines) and `PhonePages.java` (490 lines) embed a custom raw-`ServerSocket` HTTP server inside the car process, constrained to `MAX_CLIENTS = 2` and no video streaming because the head unit runs with `dalvik.vm.usejit=false` ([runtime efficiency review](RUNTIME-EFFICIENCY-REVIEW.md)).
- **Improvement:** Keep the full on-car `PhoneServer` (`OFF` / `AUTO` / `ON`, QR download, backup restore, and web views) intact for standalone users who do not use `DriveCompanion`. Only when the user explicitly enables `DriveCompanion` (`sync_enabled` with a non-empty `sync_server_url`) should [`PhoneAccess.java`](../../drivemem/src/main/java/com/geely/drivemem/web/PhoneAccess.java#L62) suppress `AUTO` home-Wi-Fi background autostart on the car—leaving temporary QR `holding` and explicit `ON` override working for setup and offline recovery.
- **Benefits:**
  - Zero behavior regression for car-only deployments without `DriveCompanion`.
  - Avoids running redundant HTTP serving and background socket listeners on the head unit once `DriveCompanion` handles dashboard, export, and clip streaming traffic.

### 7. Explicit subsystem graph & shared bounded executors

- **Evidence:** [`DriveMemApplication.java`](../../drivemem/src/main/java/com/geely/drivemem/DriveMemApplication.java#L52) (lines 52–88) bootstraps ~25 static singletons imperatively (`CarActor.get`, `CarState.ensureSubscribed`, `ChargeSession.ensureSubscribed`, `CarDiary.ensureSubscribed`, etc.), while subsystems allocate private daemon threads individually (for example [`CarDiary.java`](../../drivemem/src/main/java/com/geely/drivemem/state/CarDiary.java#L50) `"diary-io"`, `CarDb` `"cardb"`, `TelemetryService` `"tele"`, and `PhoneServer` `"phone-server"`).
- **Improvement:** Group startup wiring into an explicit `AppGraph` (or small constructor-injected lifecycle container) sharing 3 named bounded executors (`dbWrite`, `ioRead`, `netSync`), with deterministic startup/teardown hooks for tests.
- **Benefits:**
  - Makes startup initialization order and cross-module dependencies explicit instead of relying on implicit static registration order.
  - Enables isolated unit/integration tests that spin up `CarDb` + sync/stats modules without touching real VHAL services or process-wide static singletons.

### 8. Typed `EntityBus` events & shared network/backoff scheduler

- **Evidence:** [`TelemetryService.java`](../../drivemem/src/main/java/com/geely/drivemem/services/TelemetryService.java#L118) polls `CarActor` and performs unchecked `@SuppressWarnings("unchecked")` map casts (lines 118–120), while `MqttReporter.java`, `AbrpUploader.java`, and `Updater.java` each duplicate network-reachability checks, wake/park gating, and retry timers.
- **Improvement:** Standardize high-frequency / lifecycle `EntityBus` topics on small immutable value classes instead of untyped stringly-keyed maps, and introduce a shared `NetGate` / `SyncScheduler` component that coordinates connectivity awareness, parked-vs-driving cadence, and exponential backoff across MQTT, ABRP, Updater, and the future DriveSync client.
- **Benefits:**
  - Eliminates unchecked map casts and typo-prone key lookups at event boundaries.
  - Prevents multiple network uploaders from stampeding independently when the head unit regains Wi-Fi/hotspot connectivity after suspend.

---

## Implementation status & remaining follow-ups

| Phase | Items | Status | Remaining follow-ups |
|---|---|---|---|
| **Phase A** (DriveSync prep) | #1 `uid`s, #2 materialized trips & curves, #3 `sync_change` + `dirty_date`, #5 `domain_config` table | Implemented in `CarDb` v41 (`SyncUids`, `SyncJournal`, `ChargeCurveCodec`, `DomainConfig`, `DbMerge`, `DailyStatsProvider`, `ChargeCurrentCurveDialog`, `TelemetryRollup`) | Completed Phase 2 Android `DriveSync` client (`com.geely.drivemem.sync`) + Config UI (`TelemetryCompanionSection`) + unit tests |
| **Phase B** (Clarity & testability) | #4 pure-JVM domain splits, #7 `AppGraph` + shared executors, #8 typed `EntityBus` & `NetGate` | Implemented (`CareScheduleEngine`, `TcoCalculator`, `DailyStatsCache`, `AppGraph`, `AppExecutors`, `EntityBus.Topic<T>`, `TelemetryTick`, `NetGate`) | `ComfortActivity` card/panel split during an on-car visual UI pass |
| **Phase C** (Conditional companion gating) | #6 gate `PhoneServer` `AUTO` mode only when `DriveCompanion` is enabled | Implemented (`Prefs.isDriveCompanionEnabled`, `PhoneAccess.shouldRun`) | Optional further slimming only after end-to-end on-car + `DriveCompanion` validation |
