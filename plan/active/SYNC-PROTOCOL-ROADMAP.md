# Atomic Vehicle Sync Protocol ("DriveSync v1") & Elixir Hub Architecture

**Status: Phase 1 (`DriveCompanion` server + `protocol/v1/`) and Phase 2 (Android `DriveSync` client in `com.geely.drivemem.sync`, `TelemetryCompanionSection`, and pure-JVM unit tests) implemented.** Implementation spans two repositories: `drive_assist` (this repository — open protocol specification, shared `protocol/v1/` contract, `CarDb` v41 UUIDs & `sync_change` journal, `DriveSyncEngine` / `AndroidDriveSyncStore` / `DriveSyncManager`, and Integrations UI) and a separate reference server repository (`drive_companion` at `drive_companion` — Elixir/OTP + Phoenix LiveView + SQLite WAL).

Checked against the code 2026-11-29: the status above is right for the Android side (all of the `sync` classes named above exist, the inbox applier handles `charge.set_cost`, `toll_passage.set_cost`, `trip_edit.create` and `schedule_config.update` in `AndroidDriveSyncStore`, and `DriveSyncProtocolTest` / `DriveSyncEngineTest` exist). A `drive_companion` project exists next to this repo with `sync`, `inbox_mutation`, and LiveView pages for garage, stats, charges, maintenance and trips; its completeness against Phases 1, 3 and 4 was not checked. Section 6 and the Phase 2 text still use older names (`net/SyncClient.java`, `sync_outbox`, `TelemetrySyncSection`); the code uses `sync/DriveSync*`, the `sync_change` journal and `TelemetryCompanionSection`. Still open: an on-car end-to-end run with a real server (not tested on the car), and Phase 3 / 4 server work (not checked).

---

## 1. Product Goal & Design Principles

Drive Assist records rich vehicle telemetry, trip routes, charging sessions, road/driver scores, tolls, parking costs, 12V battery health, HV state-of-health (SoH), and the Car Diary inside the head unit's local SQLite database ([`CarDb.java`](../../drivemem/src/main/java/com/geely/drivemem/car/CarDb.java)). Existing integrations ([`MqttReporter.java`](../../drivemem/src/main/java/com/geely/drivemem/net/MqttReporter.java) and [`AbrpUploader.java`](../../drivemem/src/main/java/com/geely/drivemem/net/AbrpUploader.java)) are live telemetry streams: if connectivity drops, or if a user prices a charge, joins/splits two trips, or edits a maintenance entry days later, a live stream drifts permanently from the car's truth.

Meanwhile, [`PhoneServer.java`](../../drivemem/src/main/java/com/geely/drivemem/web/PhoneServer.java) only serves a local Web UI while the car is in Park on private Wi-Fi/hotspot.

This specification defines:

1. **DriveSync v1**: An open, vendor-neutral, network-agnostic atomic HTTP/JSON state-replication protocol designed so *any* Drive Assist user can build or self-host their own server in any language (Elixir, Go, Python, Rust, Node, etc.).
2. **Elixir Reference Companion (`drive_companion` / `DriveCompanion`)**: A self-hosted Elixir/OTP + Phoenix LiveView application running inside the owner's controlled/private network, giving phones and desktop browsers an always-available statistics, route, charging, maintenance, and Workshop Handoff dashboard.

### Settled Product Principles

- **Controlled-network trust assumption (Zero user auth)**: The system is designed to run inside a private/controlled network (such as a private overlay VPN or home LAN) where the transport already bounds access. Consequently, **there are no user login flows, user accounts, session cookies, or pairing ceremonies**.
- **Single Server URL**: The car configures **one single base URL** (`sync_server_url`, e.g., `http://<server-host>:4060` or `https://<server-host>`). No multi-URL lists or failover probing are needed.
- **All-or-nothing payload ("Send all")**: Unlike third-party SaaS integrations, the user owns this server. There are no per-field privacy toggles (such as "send location" or "send clips"): if the integration is enabled and configured, Drive Assist replicates the complete dataset (live state, daily stats, trips, GPS routes, trip edits, charges + charge curves, valet stays, tolls, parking costs, diary entries + 5-second incident clips, maintenance schedule, HV SoH, and 12V health). Users who do not want a server keep the integration Off.
- **Two protocol conformance levels**:
  - **Level 1 (Core Ingest — Mandatory)**: Car → Server atomic Compare-and-Swap (`base_seq → next_seq`) batch replication and content-addressed blob upload.
  - **Level 2 (Two-Way Inbox — Optional `"inbox.v1"` capability)**: Piggybacked Server → Car mutation queue so mobile/web edits (maintenance entries, costs, trip edits, schedule changes) sync back into `car.db` on the next handshake.

---

## 2. Network & Trust Model

```mermaid
flowchart LR
    subgraph NET["Controlled Private Network (VPN / Home LAN)"]
        CAR["Geely Head Unit<br/>Drive Assist (SyncClient)"]
        HUB["Self-Hosted Server<br/>Elixir / Phoenix (drive_companion)"]
        PHONE["Mobile & Desktop Browsers<br/>LiveView / PWA Dashboard"]
    end

    CAR -->|"HTTP(S) POST /v1/vehicles/{id}/batches<br/>X-Payload-SHA256"| HUB
    HUB -->|"Level 2 Inbox mutations<br/>(in GET /sync response)"| CAR
    PHONE -->|"Direct HTTP(S) browser access<br/>(no login required)"| HUB
```

### Transport & Offline Resilience

**DriveSync v1 is plain HTTP/1.1 or HTTP/2 over whatever private or TLS transport the operator chooses**:

- **Single base URL (`sync_server_url`)**: Drive Assist sends all protocol calls (`GET /v1/vehicles/{vehicle_id}/sync`, `HEAD`/`PUT .../blobs/{sha256}`, `POST .../batches`) directly to the single configured base URL. Standard Android system TLS trust roots work automatically when using `https://`.
- **Offline-first durability**: Because all durable history lives in `car.db` backed by the monotonic outbox journal, drives through dead zones need no fragile in-memory retry queue. Whenever the car reaches the server again, the next handshake automatically reconciles from `committed_seq`.

### Zero-Ceremony Access Model

1. **Web & Mobile UI (`/*`)**:
   - **Zero user authentication**: Anyone inside the controlled network opens `http://<server-host>:4060` (or `https://<server-host>`) directly in a mobile or desktop browser with no login screen, password prompt, or session cookies.
2. **Car Ingest API (`/v1/*`)**:
   - **Self-registration on first contact**: No pre-provisioning or pairing ceremony is required in the normal controlled-network setup. When Drive Assist sends its first `GET /v1/vehicles/{vehicle_id}/sync`, the server creates the vehicle record for `{vehicle_id}` (derived from the partial VIN suffix or configured vehicle ID) with `committed_seq: 0`.
   - **Payload integrity**: Every `POST /batches` and `PUT /blobs/{sha256}` carries `X-Payload-SHA256` verified by the server before committing.
   - **Optional Bearer token**: An optional `sync_token` setting is kept blank by default for controlled-network use; when non-empty, the car includes `Authorization: Bearer <TOKEN>`, allowing third-party or exposed deployments to enforce shared-secret auth if desired.

---

## 3. Data-Model Constraints from `CarDb` & `DbMerge`

Designing a reliable sync protocol for Drive Assist requires accounting for three structural facts in [`CarDb.java`](../../drivemem/src/main/java/com/geely/drivemem/car/CarDb.java), [`DbMerge.java`](../../drivemem/src/main/java/com/geely/drivemem/util/DbMerge.java), and [`TelemetryRollup.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/TelemetryRollup.java):

### Pitfall 1: SQLite Integer `id`s Shift During Backup Restores

During a `.dabackup` restore, [`DbMerge.java`](../../drivemem/src/main/java/com/geely/drivemem/util/DbMerge.java) executes `UPDATE main.<t> SET id = id + off` on every table in `ID_TABLES` (`telemetry_sample`, `trip`, `charge_session`, `park_session`, `comfort_event`, `battery_health_reading`, `charge_stop_event`, `valet_session`, `trip_energy_segment`, `trip_point`, `diary_event`, `aux_12v_reading`, `toll_booth`, `toll_passage`, `parking_cost`, `trip_edit`). Local auto-increment `id`s are therefore **ephemeral**.

**Protocol Rule:** Local integer `id`s **never** cross the wire as entity identifiers. Every synced entity carries an immutable string `uid`:

| SQLite Table | Existing / Planned Identity | Canonical Wire `uid` |
|---|---|---|
| `diary_event` | Already has `uuid TEXT NOT NULL UNIQUE` | `uuid` |
| `toll_booth` | Already has `uuid TEXT NOT NULL UNIQUE` | `uuid` |
| `toll_passage` | Already has `uuid TEXT NOT NULL UNIQUE` | `uuid` |
| `parking_cost` | Already has `uuid TEXT NOT NULL UNIQUE` | `uuid` |
| `trip` | Add `uuid TEXT NOT NULL UNIQUE` in `CarDb` v41 | `uuid` |
| `charge_session` | Add `uuid TEXT NOT NULL UNIQUE` in `CarDb` v41 | `uuid` |
| `valet_session` | Add `uuid TEXT NOT NULL UNIQUE` in `CarDb` v41 | `uuid` |
| `trip_edit` | Add `uuid TEXT NOT NULL UNIQUE` in `CarDb` v41 | `uuid` |
| `daily_stat` | Already keyed by `date TEXT PRIMARY KEY` | `YYYY-MM-DD` |
| `battery_health_reading` | Natural immutable event key | `hv:<ts_ms>:<source>` |
| `aux_12v_reading` | Natural immutable event key | `aux12v:<ts_ms>:<phase>` |

**Historical Backfill Guarantee (`CarDb` v41):** Existing rows in `trip`, `charge_session`, `valet_session`, and `trip_edit` are backfilled deterministically with UUIDv5 seeded from `<vin_suffix>:<table>:<start_ms>:<end_ms_or_kind>` (falling back to row `id` only if timestamps collide). Thus, restoring the same backup on two devices generates identical `uid`s. Newly created rows use random UUIDv4 and are persisted via `DbMerge` (`INSERT OR IGNORE` / `uuid`-aware dedupe).

### Pitfall 2: Retroactive Mutations & Deletions

History is not append-only:
- [`ChargeSession.java`](../../drivemem/src/main/java/com/geely/drivemem/state/ChargeSession.java) updates `charge_session.cost` and re-sums `daily_stat.charge_cost` (`RESUM_DAY_CHARGES_SQL`) days after a charge ends.
- [`TelemetryRollup.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/TelemetryRollup.java), `BatteryHeat`, and `MovingTime` retroactively freeze or backfill `daily_stat` columns (`heat_done`, `moving_ms`, temperature stats).
- [`CarDiary.java`](../../drivemem/src/main/java/com/geely/drivemem/state/CarDiary.java) resolves open symptoms, appends `+1 Happened again` recurrence rows (`parent_id`), or deletes entries.
- [`TripEditStore.java`](../../drivemem/src/main/java/com/geely/drivemem/state/TripEditStore.java) merges overlapping joins (`joinWindow`), cuts trips, and deletes `trip_edit` rows on undo.
- [`TollTracker.java`](../../drivemem/src/main/java/com/geely/drivemem/state/TollTracker.java) backfills historical trips when OSM tiles arrive later, and [`ParkingCost.java`](../../drivemem/src/main/java/com/geely/drivemem/state/ParkingCost.java) edits or clears rows.

**Protocol Rule:** Instead of polling `WHERE id > last_id`, `CarDb` v41 maintains a **monotonic coalescing outbox table** written inside the same SQLite transaction as every domain mutation on `CarDb`'s single writer thread:

```sql
CREATE TABLE sync_outbox (
  seq        INTEGER PRIMARY KEY AUTOINCREMENT,
  collection TEXT NOT NULL,
  uid        TEXT NOT NULL,
  op         TEXT NOT NULL,      -- 'upsert' | 'delete'
  updated_ms INTEGER NOT NULL,
  UNIQUE(collection, uid)
);
CREATE INDEX idx_sync_outbox_seq ON sync_outbox(seq);
```

Whenever a row in any synced table is inserted, modified, or deleted, `CarDb` upserts `(collection, uid, op, updated_ms)` into `sync_outbox`, bumping `seq` monotonically (via `ON CONFLICT(collection, uid) DO UPDATE` + reassigning `seq` from a sequence counter or `DELETE` + `INSERT`, preserving strictly increasing `seq` per change while coalescing repeated edits to the same entity).

### Pitfall 3: Session Boundaries & 90-Day Raw Telemetry Pruning

- **Do not sync half-claimed sessions**: In [`TripSession.java`](../../drivemem/src/main/java/com/geely/drivemem/state/TripSession.java), `finalizeTrip()` inserts the `trip` row and immediately runs `CarDb.CLAIM_TRIP_POINTS_SQL`, `DROP_LOOSE_TRIP_POINTS_SQL`, and `TollTracker.onTripFinalized()`. A `trip` enters `sync_outbox` **only after** those claims complete. While a trip, charge, or valet stay is in progress, its transient state travels in `vehicle_state.live` rather than `sync_outbox`.
- **Self-contained domain materialization**: In `CarDb`, `trip` does not directly store `distance_km`, `soc_start`, or `soc_end` — [`DailyStatsProvider.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/DailyStatsProvider.java) computes them from `telemetry_sample` using Geely predicates (`DRIVING_ROW_SQL`, `MEASURED_ROW_SQL`), [`EnergySplit.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/EnergySplit.java), and [`SpeedBuckets.java`](../../drivemem/src/main/java/com/geely/drivemem/sensors/SpeedBuckets.java). The car materializes all derived metrics into canonical JSON at batch build time so external servers never need to ingest or interpret 500k raw 30-second `telemetry_sample` rows.
- **Preserving charge curves past 90 days**: [`ChargeDetailActivity.java`](../../drivemem/src/main/java/com/geely/drivemem/ui/ChargeDetailActivity.java) reads power/voltage/temperature/SoC curves from `telemetry_sample`, which `TelemetryRollup.PRUNE_SQL` trims outside retained windows. `CarDb` v41 adds `charge_curve_json TEXT` to `charge_session`, populated when the session closes (and backfilled for existing sessions whose raw samples still exist) so the server stores full charging curves permanently.

---

## 4. DriveSync v1 Wire Protocol Specification

### Wire Format & Contract Testing (`gzip` JSON + JSON Schema)

All requests and responses use UTF-8 JSON (`application/json`), optionally `gzip`-compressed on batch uploads (`Content-Encoding: gzip`).

- **Why JSON over Protobuf for v1**: [`drivemem/build.gradle`](../../drivemem/build.gradle) keeps the APK intentionally minimal (`minifyEnabled false`, built-in `org.json`, only `paho.jar` and `MPAndroidChart`). DriveSync syncs domain records a few times a day rather than 10 Hz CAN streams; with columnar route arrays plus `gzip`, a 1-hour drive compresses to ~8–15 KB (dwarfed by a single ~4 MB `.mp4` clip). Keeping plain JSON lets third-party implementers write servers in Python, Go, Rust, or Node (or inspect traffic with `curl`/`jq`) with zero codegen toolchain, and gives a future browser E2EE client free `JSON.parse()` decoding after Web Crypto decryption.
- **Single Machine-Checkable Contract**: Instead of Protobuf `.proto` files, `drive_assist` defines shared **JSON Schema definitions and golden test fixtures** under `protocol/v1/` (schemas and sample payloads for batches, all 11 collections, and Level 2 inbox mutations). Both Drive Assist's JVM unit tests and the Elixir server's ExUnit suite validate against these exact fixtures so Java and Elixir cannot drift.

### Forward-Compatible E2EE Hooks in v1

DriveSync v1 runs in plaintext inside the owner's controlled network today, with three lightweight structural hooks so a future hosted **E2EE vault extension** (`"e2ee.v1"`) can wrap the exact same protocol without changing `CarDb` or the CAS state machine:

1. **Opaque `{vehicle_id}` slug**: Servers treat `{vehicle_id}` as an arbitrary opaque identifier string (VIN suffix or owner label in plaintext mode; an HKDF-derived `vault_id` in E2EE mode), never assuming VIN length or syntax.
2. **Explicit `"encoding"` envelope field**: `GET /sync`, `POST /batches`, and `inbox` items declare `"encoding": "plain"` in v1 (future `"aead.v1"` negotiated via `capabilities`).
3. **Self-contained, independently keyed records**: Each change item carries its own `(collection, uid)` identity (future `slot_id = HMAC(K_index, collection + ":" + uid)`) with no cross-batch state assumptions.

### Standard Headers

| Header | Direction | Requirement | Meaning |
|---|---|---|---|
| `DriveSync-Version` | Both | Required | `1` |
| `Content-Type` | Both | Required | `application/json; charset=utf-8` (or `video/mp4` / `application/octet-stream` for blobs) |
| `Content-Encoding` | Car → Server | Optional | `gzip` on batch POSTs |
| `X-Payload-SHA256` | Car → Server | Required | Lowercase hex SHA-256 of the **uncompressed** JSON payload (or raw blob bytes), verified by server before commit |
| `Idempotency-Key` | Car → Server | Required on POST | Batch UUID (`batch_id`) |
| `Authorization` | Car → Server | Optional | `Bearer <TOKEN>`; omitted when `sync_token` is blank on a controlled network |

---

### Endpoint 1: `GET /v1/vehicles/{vehicle_id}/sync` (Handshake & Cursor Discovery)

Called before uploading batches (on startup, after network restore, on schedule, or after a `409 Conflict`). If the opaque `{vehicle_id}` has not been seen before, the server auto-registers it with `committed_seq: 0` and `dataset_epoch: null`.

#### Response (`200 OK`)

```json
{
  "protocol_version": 1,
  "encoding": "plain",
  "server_id": "hub-home-01",
  "server_time_ms": 1795914120000,
  "capabilities": ["blobs.v1", "inbox.v1"],
  "dataset_epoch": "e7f2a8c1-44b0-4d91-9b0d-8e5210c19d44",
  "committed_seq": 1042,
  "max_batch_records": 250,
  "max_batch_bytes": 2097152,
  "inbox": [
    {
      "mutation_id": "mut-9b4a8c12-11de-4a2b-8c1f-900123456789",
      "encoding": "plain",
      "type": "charge.set_cost",
      "created_ms": 1795914005000,
      "payload": {
        "charge_uid": "8f21b1e4-6b3e-5a12-8b91-1f8e2b3c4d5e",
        "cost": 42.80
      }
    }
  ]
}
```

#### Fresh-Server Auto-Backfill Behavior

A brand-new or wiped server returns:

```json
{
  "protocol_version": 1,
  "encoding": "plain",
  "server_id": "new-server",
  "server_time_ms": 1795914120000,
  "capabilities": ["blobs.v1"],
  "dataset_epoch": null,
  "committed_seq": 0,
  "max_batch_records": 250,
  "max_batch_bytes": 2097152,
  "inbox": []
}
```

When `committed_seq == 0` (or `dataset_epoch == null`), the car sets its `sync_outbox` watermark back to `0` and streams all closed history in bounded pages (`has_more: true` until caught up). No manual `.dabackup` import is required to populate a new server.

---

### Endpoint 2: `HEAD` & `PUT /v1/vehicles/{vehicle_id}/blobs/{sha256}` (Content-Addressed Media)

Used for 5-second diary incident clips (`diary_clips/<uuid>.mp4`, ~3–5 MB each) and any future binary attachments. Required when the server advertises `"blobs.v1"`.

1. **Check existence (`HEAD`)**:
   - Returns `200 OK` (with `Content-Length`) if the blob is already stored, or `404 Not Found` if missing.
2. **Upload (`PUT`)**:
   - Body is raw bytes (`Content-Type: video/mp4`, optional `Content-Length`).
   - Server streams bytes to a temporary `.part` file while computing SHA-256.
   - If computed digest `!= {sha256}`, delete `.part` and return `400 Bad Request` (`digest_mismatch`).
   - Otherwise `fsync` and atomically `rename` to `<blob_dir>/<sha256>` and return `201 Created` (or `200 OK` if already present).
3. **Referential Integrity with Batches**:
   - The car **must** upload all `clip_blob_sha256` binaries referenced in a batch *before* posting the batch.
   - Inside the batch commit transaction, if a `diary_entry` upsert references a non-null `clip_blob_sha256` not present in blob storage, the server aborts the batch with `424 Failed Dependency`:

```json
{
  "error": "missing_blobs",
  "missing_blobs": ["3a7bd3e2360a3d29eea436fcfb7e44c735d117c42d1c1835420b6b9942dd4f1b"]
}
```

If a server explicitly omits `"blobs.v1"` from `capabilities`, the car skips blob uploads while still syncing the `diary_entry` metadata (`clip_blob_sha256`, `clip_bytes`).

---

### Endpoint 3: `POST /v1/vehicles/{vehicle_id}/batches` (Atomic Compare-and-Swap Commit)

Delivers one contiguous slice of the car's `sync_outbox` log `(base_seq, next_seq]`, plus the latest `vehicle_state` snapshot and any `ack_inbox_ids`.

#### Request Envelope

```json
{
  "protocol_version": 1,
  "encoding": "plain",
  "batch_id": "b-01941234-7b1c-7d9a-8a11-3b7c8d9e0f12",
  "mode": "append",
  "dataset_epoch": "e7f2a8c1-44b0-4d91-9b0d-8e5210c19d44",
  "base_seq": 1042,
  "next_seq": 1058,
  "has_more": false,
  "sent_at_ms": 1795914122500,
  "ack_inbox_ids": ["mut-9b4a8c12-11de-4a2b-8c1f-900123456789"],
  "vehicle_state": {
    "vin_suffix": "123456",
    "model": "Geely EX2 (IHU629G)",
    "app_version": "0.5.0",
    "app_version_code": 50,
    "db_version": 41,
    "timezone": "America/Sao_Paulo",
    "currency": "BRL",
    "captured_ms": 1795914122000,
    "live": {
      "parked": true,
      "is_charging": false,
      "soc_pct": 78,
      "soc_raw_pct": 78.4,
      "odo_km": 18422.6,
      "range_km": 312.0,
      "outside_temp_c": 22.5,
      "lat": -23.55052,
      "lon": -46.63331,
      "hv_soh_pct": 98.6,
      "aux_12v_v": 12.8,
      "aux_12v_phase": "RESTING",
      "aux_12v_health": "GOOD",
      "active_trip": null,
      "active_charge": null,
      "active_valet": null
    },
    "schedule_config": {
      "updated_ms": 1795800000000,
      "balance_days": 30,
      "tire_pressure_days": 30,
      "cold_snap_enabled": true,
      "tire_rotation_km": 10000,
      "service_km": 20000,
      "service_months": 12,
      "cabin_filter_km": 20000,
      "cabin_filter_months": 12,
      "brake_fluid_km": 40000,
      "brake_fluid_months": 24,
      "coolant_km": 80000,
      "coolant_months": 48,
      "gear_oil_km": 80000,
      "gear_oil_months": 48,
      "wipers_months": 12,
      "battery_12v_months": 48,
      "pickup_ms": 1759276800000,
      "pickup_km": 12.0,
      "extras": {
        "POLISHING": { "km": 0, "months": 0, "days": 90 }
      }
    }
  },
  "changes": [
    {
      "seq": 1051,
      "collection": "trip",
      "uid": "2d91f43a-8c34-54ab-9e01-764b211a8c12",
      "op": "upsert",
      "updated_ms": 1795913800000,
      "data": { "...": "..." }
    },
    {
      "seq": 1058,
      "collection": "trip_edit",
      "uid": "a112c334-1204-4f10-8112-9c8811002233",
      "op": "delete",
      "updated_ms": 1795914100000
    }
  ]
}
```

#### Server Atomic CAS State Machine (Single ACID Transaction)

The server executes the following logic inside **one database transaction** (with per-vehicle serialization in Elixir's `VehicleServer` GenServer and `BEGIN IMMEDIATE` in SQLite):

| Case | Condition | Server Action | Response |
|---|---|---|---|
| **1. Exact Advance** | `mode == "append"` AND (`server.dataset_epoch == null` OR `server.dataset_epoch == batch.dataset_epoch`) AND `batch.base_seq == server.committed_seq` AND `batch.next_seq > batch.base_seq` | Verify SHA-256 & missing blobs; apply every item in `changes` ordered by `seq`; upsert `vehicle_state`; mark `ack_inbox_ids` as applied; set `dataset_epoch = batch.dataset_epoch`, `committed_seq = batch.next_seq`; commit. | `200 OK` `{ "committed_seq": next_seq, "dataset_epoch": epoch, "acked_inbox_ids": [...] }` |
| **2. Idempotent Retry** | `mode == "append"` AND `server.dataset_epoch == batch.dataset_epoch` AND `batch.next_seq <= server.committed_seq` | Do **not** re-apply historical changes (duplicate delivery after dropped ACK); mark any un-acked `ack_inbox_ids`; optionally update `vehicle_state` if `captured_ms` is newer; commit. | `200 OK` `{ "committed_seq": server.committed_seq, "dataset_epoch": epoch, "acked_inbox_ids": [...] }` |
| **3. Heartbeat / Ack-Only** | `server.dataset_epoch == batch.dataset_epoch` AND `batch.base_seq == server.committed_seq` AND `batch.next_seq == batch.base_seq` AND `changes == []` | Update `vehicle_state` (`live` + `schedule_config`) and mark `ack_inbox_ids`; commit. | `200 OK` `{ "committed_seq": server.committed_seq, "dataset_epoch": epoch, "acked_inbox_ids": [...] }` |
| **4. Replace Epoch** | `mode == "replace_epoch"` AND `batch.base_seq == 0` | Triggered only when the car rotated `dataset_epoch` (e.g., after a `DbMerge` restore or fresh reinstall); clears/archives prior epoch cursor (`committed_seq = 0`), applies first slice, sets new `dataset_epoch` and `committed_seq = next_seq`; commit. Subsequent pages use `mode: "append"`. | `200 OK` `{ "committed_seq": next_seq, "dataset_epoch": new_epoch }` |
| **5. Cursor / Epoch Mismatch** | Any other `(dataset_epoch, base_seq)` combination | Roll back immediately; touch nothing. | `409 Conflict` `{ "error": "cursor_mismatch", "server_dataset_epoch": server.dataset_epoch, "committed_seq": server.committed_seq }` |

**Why this guarantees atomicity**: No half-applied trips, no missing toll claims, no double-counted batches on flaky network handoffs, and automatic self-healing if either the car or the server is restored from a backup.

---

### Canonical Collection Schemas (11 Collections)

All timestamps (`*_ms`) are Unix epoch milliseconds UTC. Dates (`date`) are local calendar strings `YYYY-MM-DD`. Energy values are in `kWh`, power in `kW`, speed in `km/h`, distance in `km`, elevation in `m`, temperatures in `°C`, voltage in `V`, current in `A`. Nullable fields omit or set `null` when sensors were absent.

#### 1. `daily_stat` (uid = `"YYYY-MM-DD"`)
Frozen/rolled-up calendar day summary + hourly & speed-bucket pre-aggregates:
```json
{
  "date": "2026-11-28",
  "frozen": true,
  "first_odo_km": 18380.1,
  "last_odo_km": 18422.6,
  "distance_km": 42.5,
  "first_battery_pct": 89,
  "last_battery_pct": 78,
  "min_battery_pct": 74,
  "max_battery_pct": 89,
  "avg_speed_kmh": 34.2,
  "max_speed_kmh": 94.0,
  "driving_minutes": 74.5,
  "moving_minutes": 61.2,
  "min_temp_c": 18.0,
  "avg_temp_c": 22.1,
  "max_temp_c": 26.5,
  "ascent_m": 412.0,
  "descent_m": 398.0,
  "trip_count": 3,
  "charge_count": 0,
  "charge_kwh": 0.0,
  "charge_cost": 0.0,
  "discharge_kwh": 6.42,
  "regen_kwh": 1.18,
  "net_kwh": 5.24,
  "energy_source": "MEASURED",
  "used_pct": 14.2,
  "hourly_speed_km": [[0,0,0,0], "...24 rows x 4 speed buckets (0-40,40-80,80-120,120+)..."],
  "speed_buckets": [
    { "label": "0-40", "distance_km": 18.4, "kwh_per_100km": 11.8 },
    { "label": "40-80", "distance_km": 19.1, "kwh_per_100km": 12.6 },
    { "label": "80-120", "distance_km": 5.0, "kwh_per_100km": 15.1 },
    { "label": "120+", "distance_km": 0.0, "kwh_per_100km": 0.0 }
  ],
  "heat": {
    "batt_t_min_c": 24.0, "batt_t_max_c": 31.0, "batt_t_max_ms": 1795890000000,
    "batt_t_avg_c": 27.2, "full_count": 0, "full_ms": 0, "full_longest_ms": 0,
    "below10_ms": 0, "below20_ms": 0,
    "out_t_min_c": 18.0, "out_t_max_c": 26.5
  }
}
```

#### 2. `trip` (uid = `trip.uuid`)
Self-contained closed trip record (materialized from `trip`, `telemetry_sample`, `trip_energy_segment`, and `park_session`):
```json
{
  "start_ms": 1795909200000,
  "end_ms": 1795911600000,
  "duration_s": 2400,
  "moving_s": 2040,
  "in_valet": false,
  "distance_km": 21.4,
  "odo_start_km": 18401.2,
  "odo_end_km": 18422.6,
  "soc_start_pct": 85,
  "soc_end_pct": 78,
  "soc_raw_start_pct": 85.2,
  "soc_raw_end_pct": 78.4,
  "max_speed_kmh": 94.0,
  "avg_temp_c": 22.0,
  "ascent_m": 210.0,
  "descent_m": 185.0,
  "spent_kwh": 3.18,
  "regen_kwh": 0.62,
  "net_kwh": 2.56,
  "estimated_net_kwh": 2.65,
  "energy_source": "OBD_MEASURED",
  "energy_segments": [
    { "start_ms": 1795909200000, "end_ms": 1795911600000, "source": "MEASURED", "net_kwh": 2.56 }
  ],
  "energy_split": {
    "drive_kwh": 2.04,
    "climate_kwh": 0.34,
    "other_kwh": 0.18,
    "motor_out_kwh": 2.79,
    "motor_regen_kwh": 0.75
  },
  "scores": {
    "road_score": 88,
    "driver_score": 94,
    "road_bumps": 2,
    "hard_brakes": 0,
    "hard_accels": 1,
    "hard_corners": 0
  }
}
```

#### 3. `trip_route` (uid = `trip.uuid`)
Emitted once when a trip closes (compact columnar arrays so a 1-hour drive compresses to ~5–15 KB gzipped) plus internal `park_stops` (`park_session` intervals strictly inside `[trip.start_ms, trip.end_ms]`) so the server can support interactive trip splitting:
```json
{
  "trip_uid": "2d91f43a-8c34-54ab-9e01-764b211a8c12",
  "t0_ms": 1795909200000,
  "columns": ["dt_s", "lat", "lon", "alt_m", "speed_kmh", "bearing", "accuracy_m", "drive_mode", "regen_mode", "power_kw", "spent_kwh", "regen_kwh", "road_rms_z", "road_peak_z"],
  "points": [
    [0, -23.54101, -46.62812, 761.2, 18.4, 142.0, 4.5, 0, 2, 12.4, 0.01, 0.0, 0.21, 0.45],
    [5, -23.54142, -46.62849, 762.0, 36.1, 145.0, 4.0, 0, 2, 19.2, 0.04, 0.0, 0.18, 0.39]
  ],
  "park_stops": [
    { "start_ms": 1795910100000, "end_ms": 1795910144000 }
  ]
}
```

#### 4. `trip_edit` (uid = `trip_edit.uuid`)
User join/cut overlay ([`TripEditStore.java`](../../drivemem/src/main/java/com/geely/drivemem/state/TripEditStore.java)) — raw `trip` rows remain untouched:
```json
{
  "kind": "join",
  "trip_uid": null,
  "start_ms": 1795902000000,
  "end_ms": 1795911600000,
  "created_ms": 1795912000000
}
```
*(For `kind: "cut"`, `trip_uid` references the recorded `trip.uuid` and `start_ms`/`end_ms` hold the split bounds.)*

#### 5. `charge_session` (uid = `charge_session.uuid`)
```json
{
  "start_ms": 1795820400000,
  "end_ms": 1795825800000,
  "soc_start_pct": 28,
  "soc_end_pct": 80,
  "kwh": 21.84,
  "kwh_battery": 20.12,
  "avg_power_kw": 14.56,
  "max_charge_v": 402.0,
  "is_dcfc": true,
  "samples": 180,
  "odo_start_km": 18380.1,
  "cost": 42.80,
  "dismissed": false,
  "lat": -23.55052,
  "lon": -46.63331,
  "curve": {
    "t0_ms": 1795820400000,
    "columns": ["dt_s", "power_kw", "charge_v", "charge_a", "soc_pct", "batt_temp_c", "out_temp_c"],
    "points": [
      [0, 38.4, 392.0, 98.0, 28, 25.0, 22.0],
      [60, 44.1, 396.0, 111.4, 30, 26.0, 22.0]
    ]
  }
}
```

#### 6. `valet_session` (uid = `valet_session.uuid`)
```json
{
  "start_ms": 1795880000000,
  "end_ms": 1795885400000,
  "start_odo_km": 18398.0,
  "end_odo_km": 18401.2,
  "start_soc_pct": 86,
  "end_soc_pct": 85,
  "max_speed_kmh": 41.5,
  "max_power_kw": 28.4,
  "scores": {
    "road_score": 91,
    "driver_score": 89,
    "road_bumps": 1,
    "hard_brakes": 0,
    "hard_accels": 0,
    "hard_corners": 0
  }
}
```

#### 7. `toll_booth` (uid = `toll_booth.uuid`)
```json
{
  "source": "osm",
  "external_id": "node/123456789",
  "name": "Praça de Pedágio Anhanguera Km 26",
  "operator": "AutoBAn",
  "kind": "PLAZA",
  "lat": -23.41234,
  "lon": -46.81234,
  "radius_m": 80.0,
  "bearing_deg": 315.0,
  "bearing_tol_deg": 45.0,
  "charge_raw": "13.20 BRL",
  "catalog_price": 13.20,
  "user_price": 13.50,
  "check_date": "2026-10-01",
  "enabled": true,
  "updated_ms": 1795891000000
}
```

#### 8. `toll_passage` (uid = `toll_passage.uuid`)
```json
{
  "trip_uid": "2d91f43a-8c34-54ab-9e01-764b211a8c12",
  "booth_uid": "f4c1a002-1122-44aa-9988-776655443322",
  "ts_ms": 1795910400000,
  "lat": -23.41235,
  "lon": -46.81233,
  "speed_kmh": 38.0,
  "booth_name": "Praça de Pedágio Anhanguera Km 26",
  "booth_kind": "PLAZA",
  "cost": 13.50,
  "dismissed": false,
  "source": "gps"
}
```

#### 9. `parking_cost` (uid = `parking_cost.uuid`)
```json
{
  "start_ms": 1795895000000,
  "end_ms": 1795901000000,
  "valet_uid": null,
  "cost": 18.00,
  "place_name": "Estacionamento Central",
  "kind": "lot",
  "note": null,
  "lat": -23.55110,
  "lon": -46.63410,
  "updated_ms": 1795901100000
}
```

#### 10. `diary_entry` (uid = `diary_event.uuid`)
Includes parent & recurrence entries (`parent_uid` resolved from `parent_id`), optional JSON `meta`, and optional content-addressed clip reference:
```json
{
  "ts_ms": 1795810000000,
  "kind": "INCIDENT",
  "category": "INCIDENT",
  "status": "OPEN",
  "odo_km": 18350.0,
  "outside_temp_c": 23.0,
  "lat": -23.55912,
  "lon": -46.65123,
  "cost": null,
  "title": "Deep pothole near tunnel exit",
  "note": "Front-right impact at 52 km/h",
  "tags": "Front-R,Bumps",
  "parent_uid": null,
  "clip_name": "diary_20261127_141200.mp4",
  "clip_blob_sha256": "3a7bd3e2360a3d29eea436fcfb7e44c735d117c42d1c1835420b6b9942dd4f1b",
  "clip_bytes": 4192834,
  "meta": {
    "peakG": 1.84,
    "speedKmh": 52.0
  }
}
```

#### 11. `health_reading` (uid = `hv:<ts_ms>:<source>` or `aux12v:<ts_ms>:<phase>`)
Combines `battery_health_reading` and `aux_12v_reading` so both HV SoH and 12V battery trend charts replicate cleanly:
```json
{
  "metric": "aux_12v",
  "ts_ms": 1795905000000,
  "odo_km": 18401.2,
  "voltage_v": 12.7,
  "phase": "RESTING",
  "dcdc_active": false,
  "dcdc_amps": null,
  "outside_temp_c": 19.5,
  "parked_hours": 10.4,
  "soh_pct": null,
  "source": "vhal"
}
```
*(For `metric: "hv_soh"`, `soh_pct` is populated and `aux_12v` fields are `null`.)*

---

### Level 2: Optional Two-Way Inbox Specification (`inbox.v1`)

Servers that omit `"inbox.v1"` from `GET /sync` `capabilities` remain strictly one-way read-only dashboards. Servers that advertise `"inbox.v1"` enqueue user edits made on phone/web into a per-vehicle inbox table, delivered on `GET /v1/vehicles/{vehicle_id}/sync` (each item carrying `"encoding": "plain"` in v1).

#### Supported Mutation Types

| `type` | Required `payload` Fields | Effect on Car (`CarDb` Writer Thread) |
|---|---|---|
| `diary.upsert` | `uid`, `ts_ms`, `kind`, `category`, `status`, `odo_km`, `cost`, `title`, `note`, `tags`, `parent_uid`, `meta`, `updated_ms` | Inserts or updates `diary_event` by `uuid` (LWW via `updated_ms`); calls `CarDiary.notifyChanged()`. |
| `diary.delete` | `uid`, `deleted_ms` | Deletes `diary_event` (and local clip if unreferenced); marks tombstone so older edits cannot resurrect it. |
| `diary.add_occurrence` | `uid` (child uuid), `parent_uid`, `ts_ms`, `odo_km`, `outside_temp_c`, `lat`, `lon`, `note` | Appends child recurrence row under `parent_uid` (`CarDiary`). |
| `diary.resolve` | `uid`, `status` (`RESOLVED`/`OPEN`), `updated_ms` | Updates status; emits `diary.changed`. |
| `charge.set_cost` | `charge_uid`, `cost`, `updated_ms` | Updates `charge_session.cost`, runs `RESUM_DAY_CHARGES_SQL`, calls `DailyStatsProvider.forgetDays()`. |
| `parking_cost.upsert` | `uid`, `start_ms`, `end_ms`, `valet_uid`, `cost`, `place_name`, `kind`, `note`, `lat`, `lon`, `updated_ms` | Inserts or updates `parking_cost` by `uuid`; emits `ParkingCost.CHANGED`. |
| `parking_cost.delete` | `uid`, `deleted_ms` | Deletes `parking_cost` row by `uuid`; emits `ParkingCost.CHANGED`. |
| `toll_booth.update` | `uid`, `user_price`, `both_ways`, `enabled`, `updated_ms` | Updates `toll_booth` price/direction/enabled by `uuid`. |
| `toll_passage.set_cost` | `uid`, `cost`, `dismissed`, `updated_ms` | Updates `toll_passage` price/dismissed by `uuid`. |
| `trip_edit.create` | `uid`, `kind` (`join`/`cut`), `trip_uid`, `start_ms`, `end_ms`, `created_ms` | Applies join/cut rules ([`TripEditStore.java`](../../drivemem/src/main/java/com/geely/drivemem/state/TripEditStore.java)) and invalidates `DailyStatsProvider`. |
| `trip_edit.delete` | `uid`, `deleted_ms` | Deletes `trip_edit` by `uuid` (`undoJoin`/`undoCuts` semantics). |
| `schedule_config.update` | Partial/full fields matching `vehicle_state.schedule_config` + `updated_ms` | Persists care intervals / pickup date/km into `Prefs` if newer than local edit timestamp. |

#### Car-Side Application & Conflict Resolution Rules

1. **Deduplication**: `CarDb` v41 stores `sync_applied_mutations(mutation_id TEXT PRIMARY KEY, applied_ms INTEGER NOT NULL)`. A mutation already recorded is skipped without side effects and re-acknowledged via `ack_inbox_ids`.
2. **Car-Authoritative LWW & Tombstones**:
   - Every mutation carries `updated_ms` (or `deleted_ms`). If the car's local record was modified *after* `updated_ms`, the car keeps its local version, skips overwriting, and re-enqueues the winning local record in `sync_outbox` so the server converges back to the car's truth.
   - Delete tombstones (`sync_tombstones(collection, uid, deleted_ms)`) prevent an older `upsert` from resurrecting a deleted entry.
3. **Echo & Acknowledgment**:
   - Every applied mutation automatically inserts/updates the affected entity in `sync_outbox` (or refreshes `vehicle_state.schedule_config`).
   - On the very next `POST /batches`, the car sends `ack_inbox_ids: [...]` together with the canonical updated record.
   - Until that batch commits, the Elixir server marks local web edits with `pending_car_ack: true` (shown calmly in the UI as *"Saved — waiting for car sync"*), clearing the badge once the car's canonical batch echoes back.

---

### Minimal Third-Party Implementer Guide

Anyone building a custom DriveSync v1 receiver in Python, Go, Rust, or Node only needs **two JSON endpoints** (plus optional blob PUT) to be 100% Level 1 compliant:

1. `GET /v1/vehicles/{vehicle_id}/sync`: Auto-create or look up `{vehicle_id}`, return `encoding: "plain"`, `capabilities: []` (or `["blobs.v1"]`), current `dataset_epoch`, `committed_seq`, and `inbox: []`.
2. `POST /v1/vehicles/{vehicle_id}/batches`: Verify `X-Payload-SHA256` (and optional Bearer token if configured); open a DB transaction; check `base_seq == committed_seq` (else `409 Conflict`, or handle `next_seq <= committed_seq` idempotently); upsert/delete `changes` by `(collection, uid)`; save `vehicle_state`; update `committed_seq = next_seq`; commit; return `200 OK`.
3. *(Optional)* `HEAD`/`PUT /v1/vehicles/{vehicle_id}/blobs/{sha256}`: Save content-addressed `.mp4` files and advertise `"blobs.v1"`.

---

### Future E2EE Vault Extension (Exploratory)

If the hub later evolves from a single-user plaintext server into a public multi-user service where the server operator must not see vehicle data (`"e2ee.v1"`):

- **What stays identical**: `CarDb` v41 (`uuid`s, `sync_outbox`, `sync_applied_mutations`, `sync_tombstones`, `charge_curve_json`), all 11 canonical entity JSON serializers, `GET /sync` / `PUT /blobs` / `POST /batches`, the 5-case CAS transaction (`base_seq → next_seq`), and the Elixir OTP core (`VehicleServer` GenServer, blob store, `Phoenix.PubSub` / Channels notifications).
- **Wire envelope shift (`"encoding": "aead.v1"`)**: The car derives `vault_id`, `auth_key`, `K_index`, and `K_data` via HKDF from a local `K_master` (paired to phones via QR URL `#fragment`, same trust model as [`PRIVATE-WEB-STATS-SHARE-ROADMAP.md`](PRIVATE-WEB-STATS-SHARE-ROADMAP.md)). Each batch record is keyed by `slot_id = HMAC(K_index, collection + ":" + uid)` (so server-side compaction still overwrites edits without knowing collection/UID) and encrypted with AES-256-GCM / XChaCha20-Poly1305 using `AAD = vault_id || dataset_epoch || seq || slot_id` to prevent server tampering or rollback. Incident clips use per-clip symmetric keys stored inside encrypted `diary_entry` records.
- **UI & compute shift**: Because an E2EE server cannot decrypt records, Phoenix LiveView cannot render stats, TCO, or schedules on the server. Instead, Elixir operates as an opaque CAS sync vault + real-time push relay while a local-first client (Web Crypto + IndexedDB / SQLite-WASM PWA or native mobile app) decrypts deltas and renders the UI locally. Both plaintext LiveView mode (for self-hosters) and `"e2ee.v1"` mode can share the exact same underlying DriveSync protocol and Android client.

---

## 5. Elixir Reference System Architecture (`drive_companion`)

Lives in a separate repository outside `drive_assist` at `drive_companion`.

### Technology Choices

| Layer | Choice | Why |
|---|---|---|
| Runtime | **Elixir / OTP** | Actor-per-vehicle serialization (`GenServer`), fault isolation, and built-in `Phoenix.PubSub` without external Redis/brokers. |
| Web & API | **Phoenix + LiveView + Bandit** | Single-process HTTP/2 + WebSocket server; real-time mobile/desktop updates the instant a batch lands; server-rendered HTML/SVG charts with lightweight Leaflet/canvas hooks for OSM routes. |
| Database | **`ecto_sqlite3` (WAL mode)** | Zero-ops single-file persistence (`data/hub.db`) ideal for running inside a single container on a controlled network (Raspberry Pi, NAS, homelab server). Ecto keeps PostgreSQL available as an optional adapter later. |
| Media Store | Local filesystem (`data/blobs/<sha256>`) | Streams `.mp4` incident clips directly via `Plug.Conn.send_file/3` with HTTP `Range` support for mobile Safari/Chrome scrubbing. |

### OTP Supervision Tree

```text
DriveCompanion.Application
├── DriveCompanion.Repo                       # SQLite WAL (pool_size tuned + busy_timeout)
├── Phoenix.PubSub                            # Broadcasts vehicle sync & inbox events
├── Registry (DriveCompanion.Sync.Registry)   # Maps vehicle_id -> VehicleServer pid
├── DynamicSupervisor (VehicleSupervisor)     # Starts VehicleServer on first request/view
│     └── VehicleServer (per vehicle_id)      # Serializes CAS batches, caches hot live state,
│                                             # enforces base_seq, emits {:vehicle_updated, ...}
└── DriveCompanionWeb.Endpoint (Bandit)
      ├── /v1/*  (OptionalBearerAuth -> SyncController)
      └── /*     (LiveView Router, open directly on the controlled network)
```

### Bounded Contexts

1. **`DriveCompanion.Sync`**:
   - `Vehicle`, `VehicleState`, `InboxMutation`, `BlobStore`, `VehicleServer`.
   - Implements the 5-case CAS transaction inside `Repo.transaction/1`, gzip decoding, SHA-256 verification, blob validation, and `inbox` lifecycle (`pending` → `acked`).
2. **`DriveCompanion.Stats`**:
   - Period queries (Day / Week / Month / Year) aggregating `daily_stat`, `trip`, `charge_session`, and `valet_session`.
   - Replicates Drive Assist's `TripEdits` overlay projection (`trip_edit` joins and cuts are applied as a read-time projection over immutable `trip` records, matching [`TripEditStore.java`](../../drivemem/src/main/java/com/geely/drivemem/state/TripEditStore.java)).
   - Computes rolling 30-day energy balance (driving spent/regen vs. AC/DC charging) and speed-bucket comparisons.
3. **`DriveCompanion.Maintenance`**:
   - Pure Elixir port of [`CarDiary.java`](../../drivemem/src/main/java/com/geely/drivemem/state/CarDiary.java) `computeDueStatuses`, `ScheduleConfig`, and 4-bucket prorated `TcoSummary` (`Energy` · `Maintenance` · `Road` · `Bureaucracy` across currency, `/km`, and `%` shares).
   - 12V predictive health summary (`GOOD` / `WATCH` / `WEAK` / `FAULT`) + 60-day morning resting-voltage chart + `BATTERY_12V` replacement dividers + HV SoH trend.
   - Printable Workshop / Dealer Handoff Sheet generator (aggregating open `NOISE` patterns, recurrences, due care items, and 12V/SoH flags).

### Mobile & Web UI Routes

| Route | Purpose & Key Views |
|---|---|
| `/` | **Garage Overview**: Current SoC, range, odometer, parked/charging banner, 12V health pill, HV SoH, urgent/due-soon maintenance countdowns, last 100% LFP calibration status, and sync status (`last_seen`, `committed_seq`, pending inbox count). |
| `/stats` | **Driving Statistics**: Day / Week / Month / Year switcher, interactive calendar bar chart, D+/D-/net elevation, efficiency (`Wh/km`) by speed bucket (`0–40`, `40–80`, `80–120`, `120+`), chronological session list (drives, charges, valet stays, parked gaps), and trip detail drawer (OSM route polyline colored by speed, elevation chart, CAN energy split Sankey/bars, IMU road & driver scores, tolls, join/cut controls). |
| `/charges` | **Charging History & Curves**: AC vs. DC breakdown, rolling energy balance chart, per-session interactive power/voltage/temperature/SoC curve (preserved past 90 days), idle-at-100% duration, location map pin, and inline cost editing (`Level 2 inbox`). |
| `/maintenance` | **Care Schedule, 12V Health & Diary**: Care Schedule countdowns (km & days remaining using recent `avg_daily_km`), 4-bucket prorated TCO breakdown, 60-day 12V wake-voltage trend, searchable Car Diary timeline with inline 5s incident video player, `+ Log Entry` / `+1 Happened Again` / `Resolve` actions (`Level 2 inbox`). |
| `/maintenance/dealer` | **Workshop Handoff Sheet**: Clean print/PDF stylesheet summarizing open noises (occurrences, avg temp, road/speed patterns), open incidents, due/overdue maintenance, and 12V/SoH summary. |
| `/costs` | **Tolls & Parking Manager**: Edit booth prices/directions/enabled state, price unpriced toll passages, add/edit/clear parking stops (`Level 2 inbox`). |
| `/sync` | **Vehicle & Sync Status**: View auto-registered vehicles, inspect batch/cursor history, check pending inbox queue, optionally configure an API Bearer token, and export raw JSON or SQLite backups. |

### Deployment Shape

Single container (or systemd unit running the Elixir release) with one persistent `data/` volume (`hub.db` + `blobs/`) listening on port `4060`:
- Zero external database, broker, or auth sidecars required.
- Any network overlay, reverse proxy, or home LAN exposes port `4060` directly to the car and the user's devices.

---

## 6. Drive Assist (Android Client) Architecture Changes

When implementation reaches `drive_assist`:

1. **`CarDb` v41 Migration & `DbMerge` Updates**:
   - Add `uuid TEXT` (`UNIQUE` index) and deterministic UUIDv5 backfill to `trip`, `charge_session`, `valet_session`, and `trip_edit`.
   - Add `charge_curve_json TEXT` to `charge_session` (populated in [`ChargeSession.java`](../../drivemem/src/main/java/com/geely/drivemem/state/ChargeSession.java) on session completion).
   - Create `sync_outbox`, `sync_applied_mutations`, and `sync_tombstones`.
   - Hook all writers (`TripSession`, `ChargeSession`, `ValetSession`, `TripEditStore`, `CarDiary`, `TollTracker`, `ParkingCost`, `TelemetryRollup`, `BatteryHeat`, `MovingTime`, `BatteryHealth`, `Aux12vMonitor`) so mutations enqueue into `sync_outbox` inside the same `CarDb` writer-thread pass.
   - Update [`DbMerge.java`](../../drivemem/src/main/java/com/geely/drivemem/util/DbMerge.java) so restored backups merge `uuid`-keyed `trip`/`charge_session`/`valet_session`/`trip_edit` cleanly and rotate `dataset_epoch` when history merges or resets.
2. **Sync Engine (`net/SyncClient.java`, `net/SyncPayloads.java`)**:
   - Single-thread `HandlerThread("sync-actor")` (same actor discipline as [`MqttReporter.java`](../../drivemem/src/main/java/com/geely/drivemem/net/MqttReporter.java)) with coalescing triggers:
     - On trip/charge/valet close, diary/cost/edit mutation, or daily rollup completion.
     - Periodic heartbeat/live snapshot tick while awake/connected (e.g. every 60 s driving/charging, paused/slow when idle; never wakes deep suspend needlessly).
   - Pure JVM serializer/mapper unit-tested against `SqliteTestDb` without Android dependencies.
   - **Never blocks driving or UI**: runs at background priority; reads `CarDb` snapshots and pushes HTTP requests asynchronously.
3. **Settings UI & Phone Companion**:
   - New `SEC_SYNC` constant appended in [`TelemetryActivity.java`](../../drivemem/src/main/java/com/geely/drivemem/ui/TelemetryActivity.java) (never renumbering existing constants).
   - New tile in [`Integrations.java`](../../drivemem/src/main/java/com/geely/drivemem/ui/Integrations.java) (`ALL`) showing `Off` / `Synced` / `Syncing…` / `Error`.
   - Simple Config card (`TelemetrySyncSection`): Master toggle (**Enable Hub Sync**), single **Server URL** field (`sync_server_url`), optional **Token** field (`sync_token`, blank by default), **Sync Now** button, last sync timestamp & `committed_seq`, and pending inbox count.
   - Add `sync_server_url` (and optional `sync_token`) fields to [`PhonePages.java`](../../drivemem/src/main/java/com/geely/drivemem/web/PhonePages.java) (`FIELDS`) and [`Prefs.java`](../../drivemem/src/main/java/com/geely/drivemem/util/Prefs.java).

---

## 7. Phased Implementation Roadmap

### Phase 1: Elixir Core & DriveSync v1 Server (`drive_companion` repo)
1. Author shared `protocol/v1/` JSON Schema definitions and golden contract fixtures (`sync`, `batch`, all 11 collections, and Level 2 `inbox` samples) in `drive_assist`.
2. Scaffold Phoenix + `ecto_sqlite3` (WAL) project (`--no-mailer`, LiveView + Bandit) at `drive_companion`.
3. Implement SQLite migrations for `vehicles`, `vehicle_states`, `daily_stats`, `trips`, `trip_routes`, `trip_edits`, `charge_sessions`, `valet_sessions`, `toll_booths`, `toll_passages`, `parking_costs`, `diary_entries`, `health_readings`, `inbox_mutations`, and `sync_batches` audit log.
4. Build `VehicleServer` GenServer (`Registry` + `DynamicSupervisor`), auto-registration on first `GET /sync`, `PUT /blobs`, and `POST /batches` with full 5-case CAS transaction + SHA-256 + gzip support.
5. Package a clean single-container `Dockerfile` / `docker-compose.yml` with a persistent `data/` volume.
6. Write ExUnit contract test suite validating the shared `protocol/v1/` golden fixtures plus CAS ordering, idempotent retries, `409` conflict recovery, `424` missing blob rejection, and `replace_epoch`.

### Phase 2: Drive Assist Android Sync Client (`drive_assist` repo — implemented)
1. Implemented `CarDb` v41 schema & helpers (`SyncUids`, `SyncJournal`, `ChargeCurveCodec`, `DomainConfig`, `DbMerge`) + SQLite tests.
2. Implemented pure-JVM protocol, codec, and CAS batch/inbox state machine (`DriveSyncProtocol`, `DriveSyncRowCodec`, `DriveSyncEngine`, `DriveSyncTransport`, `HttpDriveSyncTransport`, `DriveSyncStore`) with pure-JVM tests (`DriveSyncProtocolTest`, `DriveSyncEngineTest`) validating shared `protocol/v1/` fixtures and mock HTTP sync + Level 2 inbox round-trips against `SqliteTestDb`.
3. Implemented `AndroidDriveSyncStore` and `DriveSyncManager` wired via `AppGraph` (`AppExecutors`, `EntityBus`, `NetGate`), added `TelemetryCompanionSection` tile in `Integrations.ALL` (`SEC_COMPANION`), 4-locale strings (`values{,-pt,-es,-th}`), and updated `Prefs` backup/restore rules (`PhoneRestoreKeysTest`).

### Phase 3: Elixir Mobile & Web UI (`drive_companion` repo)
1. Build `/` Garage Overview and `/sync` vehicle & cursor inspector pages with `PubSub` live updates.
2. Build `/stats` (Day/Week/Month/Year views, speed-bucket charts, `trip_edit` projection, interactive Leaflet route maps + SVG elevation/CAN split charts).
3. Build `/charges` (charge list, power/voltage/temp curves, location pins).
4. Build `/maintenance` (Care Schedule countdowns, 4-bucket TCO bar, 12V 60-day trend chart, Diary timeline with 5s `.mp4` clip player) and `/maintenance/dealer` printable Workshop Handoff Sheet.

### Phase 4: Level 2 Two-Way Inbox (`drive_companion` + `drive_assist`)
1. Enable `"inbox.v1"` capability on `drive_companion` with mobile/web forms on `/maintenance`, `/charges`, `/costs`, and `/stats`.
2. Implement Android-side inbox mutation applier on `CarDb`'s writer thread (dedupe, LWW + tombstones, cache invalidation, canonical re-emit).
3. Add end-to-end conflict/out-of-order/offline edit ExUnit + JUnit test suites.

---

## 8. Review Questions Before Starting Phase 1

1. **Historical media clips**: Should the first backfill upload all existing `diary_clips/*.mp4` files automatically alongside historical `diary_entry` records (each is ~3–5 MB, typically a small handful of files), or cap/throttle clip uploads per sync cycle? *(Recommended: upload all clips sequentially, 1 blob at a time before the batch that references them, since total diary clip count is small and already trimmed to 5 s).*
2. **Elixir repository location & naming**: Placed at `drive_companion` (`DriveCompanion`).
3. **Multi-vehicle handling**: The protocol keys everything by `{vehicle_id}` (`vin_suffix` or user-assigned vehicle ID) and carries `vehicle_state.timezone` so one Elixir instance can track multiple Geely / Drive Assist vehicles cleanly without extra setup. Any extra per-vehicle rules needed in v1?
