# DriveSync v1 Protocol Standard

> [!IMPORTANT]
> **DriveSync is completely optional and off by default.** Drive Assist works as a self-contained in-car dashboard with zero external sync. No driving history, routes, charges, diary entries, or video clips ever leave the vehicle unless you explicitly turn on **Sync with DriveCompanion** under **Config → Integrations → DriveCompanion** and provide your own server URL.
>
> **You must build or self-host your own server.** This repository defines only the open client implementation inside Drive Assist and the canonical wire specification (`protocol/v1/`). The Drive Assist project does **not** run a hosted server, cloud account, or third-party backend — you are expected to implement or host a compliant server on hardware you control (for example over Tailscale, WireGuard, your home LAN, or private HTTPS).

**DriveSync v1** is an open, HTTP/JSON, cursor-driven atomic state-replication protocol that lets Drive Assist replicate vehicle telemetry, trip routes, charging sessions, tolls/parking costs, maintenance logs, and optional dashcam clips to a self-hosted server — and optionally receive user edits back from that server.

---

## Architecture Overview

```mermaid
flowchart LR
  Car["Geely Head Unit<br/>(CarDb v41 + sync_journal)"] -->|"Optional opt-in<br/>HTTP/HTTPS + Gzip"| Server["Your Self-Hosted Server<br/>(DriveSync v1 Compatible)"]
  Server -->|"Handshake cursor<br/>+ Level 2 inbox[]"| Car
  Car -->|"PUT SHA-256 blobs<br/>(optional dashcam clips)"| Server
```

Key design properties:

- **Zero mandatory cloud**: Turning **Sync with DriveCompanion** off stops all outbound DriveSync network requests immediately.
- **No direct phone/car server assumption**: Instead of exposing SQLite over a LAN-only UI (Phone Access), the car pushes deltas outbound to your chosen endpoint whenever it has connectivity and is awake (or on Park / manual sync). While DriveSync is enabled, Phone Access *Auto* mode pauses so the two paths don't fight.
- **Causal outbox ordering (`sync_journal`)**: Every write or delete in `CarDb` appends an ordered entry (`seq`, `collection`, `uid`, `op`, `updated_ms`). The server commits batches atomically via Compare-and-Swap (`base_seq -> next_seq`), preventing partial state or duplicate history.
- **Epoch-aware re-seeds (`dataset_epoch`)**: A fresh install, restore from backup, or manual reset starts a new `dataset_epoch` UUID so the server can cleanly replace or track the dataset without corrupting sequence numbers.

---

## Configuring It in the Car

1. Build or deploy a DriveSync v1-compatible HTTP(S) server reachable from the car (e.g. `http://<your-server>:4060` over Tailscale or your home LAN, or `https://sync.example.com`).
2. On the car screen, open **Config → Integrations → DriveCompanion**.
3. Toggle **Sync with DriveCompanion** on.
4. Fill in:
   - **Server URL**: Base HTTP or HTTPS URL (no trailing slash required; Drive Assist normalizes it).
   - **Vehicle ID (optional)**: Leave blank to use the car's default identifier (`ex2-<vin6>`), or enter a custom ID matching `[A-Za-z0-9._-]{1,64}`.
   - **API token (optional)**: Sent as `Authorization: Bearer <TOKEN>` if your server enforces bearer authentication.
5. Tap **Save & test** (`GET /v1/vehicles/{vehicle_id}/sync`) to verify reachability, then **Sync now** or let automatic background triggers handle subsequent drives and charges.

---

## Transport, Headers & Integrity

DriveSync v1 runs over standard `http://` (recommended only over encrypted overlays such as Tailscale/WireGuard or a trusted local network) or `https://`.

| Header | Direction | Requirement | Specification |
| --- | --- | --- | --- |
| `DriveSync-Version` | Both | Required | Literal string `"1"`. |
| `Content-Type` | Both | Required | `application/json; charset=utf-8` for `/sync` and `/batches`; media MIME (e.g. `video/mp4` or `application/octet-stream`) for `/blobs`. |
| `Content-Encoding` | Car → Server | Optional | May be `gzip` on `POST /batches` requests. |
| `X-Payload-SHA256` | Car → Server | Required on PUT/POST | Lowercase 64-char hex SHA-256 digest of the **uncompressed** JSON request body (for `/batches`) or raw binary file bytes (for `/blobs`). |
| `Idempotency-Key` | Car → Server | Required on POST | Matches `batch_id` (UUID) so network retries after an interrupted response never double-commit. |
| `Authorization` | Car → Server | Optional | `Bearer <TOKEN>` when an API token is configured in the car. |

> [!NOTE]
> Even when `Content-Encoding: gzip` is used on `POST /batches`, the car computes `X-Payload-SHA256` over the **uncompressed** UTF-8 JSON bytes before gzipping. Servers that decompress the body must hash the uncompressed payload when verifying integrity.

---

## Endpoints & Protocol Flow

Every DriveSync v1 sync cycle runs four sequential phases:

### 1. Handshake & Cursor Discovery

`GET /v1/vehicles/{vehicle_id}/sync`

Returns the server's identity, limits, supported optional capabilities, current replication cursor, and any queued Level 2 mutations awaiting execution in the car.

If `{vehicle_id}` has never synced before, the server auto-registers it with `dataset_epoch: null` and `committed_seq: 0`.

Conformance contract: [sync-response.schema.json](../protocol/v1/schemas/sync-response.schema.json) · Examples: [sync-fresh.json](../protocol/v1/fixtures/sync-fresh.json), [sync-active.json](../protocol/v1/fixtures/sync-active.json)

| Field | Type | Description |
| --- | --- | --- |
| `protocol_version` | `1` | Must equal integer `1`. |
| `encoding` | `"plain"` | Envelope encoding mode (`"plain"` in v1). |
| `server_id` | string | Human/machine identifier shown in Drive Assist's status panel. |
| `server_time_ms` | integer | Server Unix epoch time in milliseconds. |
| `capabilities` | string[] | Optional feature flags advertised by your server (`"blobs.v1"`, `"inbox.v1"`). Omit either if you do not implement it. |
| `dataset_epoch` | string \| null | Current stored UUID for the car's dataset (`null` before the first batch). |
| `committed_seq` | integer | Highest `sync_journal` sequence committed by this server (`>= 0`). |
| `max_batch_records` | integer | Maximum `changes[]` items accepted per batch (e.g. `250`). |
| `max_batch_bytes` | integer | Maximum uncompressed JSON batch size in bytes (e.g. `2097152`). |
| `inbox` | object[] | Pending server-to-car mutations (empty `[]` if `"inbox.v1"` is not supported or queue is empty). |

### 2. Applying Server Inbox Mutations (Optional — `inbox.v1`)

If the server advertises `"inbox.v1"` in `capabilities`, Drive Assist executes valid mutations from `inbox[]` locally inside `CarDb` before uploading the next batch, and includes their `mutation_id` values in `ack_inbox_ids[]` on the subsequent `POST /batches` commit.

### 3. Content-Addressed Media Blobs (Optional — `blobs.v1`)

If the server advertises `"blobs.v1"`, before sending a batch containing `diary_entry` records with a `clip_blob_sha256`:

1. `HEAD /v1/vehicles/{vehicle_id}/blobs/{sha256}` — returns `200 OK` if already stored, `404 Not Found` if needed.
2. `PUT /v1/vehicles/{vehicle_id}/blobs/{sha256}` — uploads raw clip bytes with `X-Payload-SHA256` matching `{sha256}`. Servers should verify the SHA-256 matches the path parameter and return `200 OK` or `201 Created` (idempotent if already present).

If a server receives a `diary_entry` referencing an unuploaded `clip_blob_sha256`, it can reject the batch with HTTP `424 Failed Dependency` and `{"error": "missing_blobs", "missing_blobs": ["..."]}` (see [batch-response.schema.json](../protocol/v1/schemas/batch-response.schema.json)), prompting the car to upload those blobs and retry.

If your server only wants JSON telemetry (no video clips), omit `"blobs.v1"` from `capabilities`: the car will skip blob uploads while still syncing the `diary_entry` metadata.

### 4. Atomic Batch Commit (Compare-and-Swap)

`POST /v1/vehicles/{vehicle_id}/batches`

Commits a slice of ordered `changes[]` atomically along with the latest `vehicle_state` snapshot (`live` telemetry + `schedule_config` intervals) and acknowledged `ack_inbox_ids[]`.

Conformance contract: [batch-request.schema.json](../protocol/v1/schemas/batch-request.schema.json) · [batch-response.schema.json](../protocol/v1/schemas/batch-response.schema.json) · Examples: [batch-append-all-collections.json](../protocol/v1/fixtures/batch-append-all-collections.json), [batch-delete-and-ack.json](../protocol/v1/fixtures/batch-delete-and-ack.json), [batch-heartbeat.json](../protocol/v1/fixtures/batch-heartbeat.json)

Server transactional rules:

1. **Idempotency**: If `batch_id` (`Idempotency-Key`) was already committed for this vehicle and `dataset_epoch`, return the original `200 OK` response without re-applying changes.
2. **Append mode (`mode: "append"`)**: Verify `request.dataset_epoch == vehicle.dataset_epoch` and `request.base_seq == vehicle.committed_seq`. On mismatch, abort and return HTTP `409 Conflict` with `{"error": "cursor_mismatch", "server_dataset_epoch": ..., "committed_seq": ...}`.
3. **Epoch replacement (`mode: "replace_epoch"`)**: Used when the car has never synced to this server, or its local `dataset_epoch` changed (e.g., wipe/restore). Require `base_seq == 0`, clear previous epoch's collection rows (keeping the vehicle record/audit log), adopt the new `dataset_epoch`, apply `changes[]`, and advance `committed_seq = next_seq`.
4. **Heartbeat batch**: May have `changes: []` (`base_seq == next_seq`) to refresh `vehicle_state` (`live` metrics, active trip/charge/valet flags, `schedule_config`) and deliver `ack_inbox_ids[]`.

---

## Canonical Collections

All replicated state belongs to 11 canonical collections keyed uniquely by `(vehicle_id, collection, uid)`. Each item carries `"op": "upsert" | "delete"`.

| Collection | Natural `uid` / Contents | Important Implementation Notes |
| --- | --- | --- |
| `daily_stat` | Calendar `YYYY-MM-DD`: odo bounds, distance, SoC min/max/used, speeds, temps, elevation, energy, `speed_buckets[]`, `hourly_speed_km[][]`, `heat{}` | Rolled up once per local day (`frozen: true` after midnight UTC+offset). Live partial-day drives may arrive as `trip` rows before `daily_stat` is finalized. |
| `trip` | UUID: start/end ms, durations, distance, odo, SoC, speeds, temp, elevation, `spent_kwh`/`regen_kwh`/`net_kwh`, `energy_source`, `energy_segments[]`, `energy_split{}`, `scores{}` | Recorded at the shift to Park and not changed after that: joins and splits go to `trip_edit`. If the car drives again inside the 75 s Park grace, the row is deleted (`op: "delete"`, also for its `trip_route`) and the trip goes on; it is saved again later as a new row with a new `uid`. Negative `net_kwh` indicates net battery gain (downhill regeneration). |
| `trip_route` | Same `uid` as parent `trip`: `t0_ms`, dynamic `columns[]`, columnar `points[][]` (lat/lon/alt/speed/power/energy/IMU), `park_stops[]` | Decimated telemetry time-series paired to `trip.uid` via `trip_uid`. |
| `trip_edit` | UUID: manual user edits (`kind`: `"join"` or `"cut"`, `trip_uid`, `start_ms`, `end_ms`) | Stored separately from raw `trip` rows so joins and splits remain reversible. |
| `charge_session` | UUID: start/end ms, SoC range, `kwh`, `kwh_battery`, `avg_power_kw`, `is_dcfc`, `odo_start_km`, `cost`, `dismissed`, location, `curve{columns, points}` | **Crucial semantic**: `dismissed: true` means the driver dismissed the summary card on the car Home screen — it does **NOT** mean the charge session was deleted or hidden from history. Always display charges regardless of `dismissed`. |
| `valet_session` | UUID: start/end ms, odo, SoC, `max_speed_kmh`, `max_power_kw`, `scores{}` | Created when Valet Mode ends cleanly. |
| `toll_booth` | UUID: catalog/user toll plaza or Free Flow gantry (`lat`, `lon`, `bearing_deg`, `catalog_price`, `user_price`, `enabled`) | Shared reference definitions synced so servers know booth names and user prices. |
| `toll_passage` | UUID: passage event (`trip_uid`, `booth_uid`, `ts_ms`, `cost`, `dismissed`, `source`) | Unlike `charge_session`, `toll_passage.dismissed == true` **does** indicate a false-positive detection dismissed by the driver and should be hidden from active toll totals. |
| `parking_cost` | UUID: paid lot/street stay (`start_ms`, `end_ms`, `valet_uid`, `cost`, `place_name`, `kind`) | Combined with tolls into TCO road costs. |
| `diary_entry` | UUID: care/noise/incident/auto record (`kind`, `category`, `status`, `cost`, `title`, `note`, `tags`, `parent_uid`, optional `clip_blob_sha256`) | Incident clips reference SHA-256 content uploaded via `/blobs/{sha256}` when `"blobs.v1"` is enabled. |
| `health_reading` | UUID: `metric: "aux_12v"` (resting/live 12V voltage & phase) or `"hv_soh"` (pack SoH %) | Drives 12V resting voltage trend and HV battery SoH tracking. |

---

## Optional Level 2 Server-to-Car Inbox (`inbox.v1`)

A server implementing `"inbox.v1"` may enqueue edits for Drive Assist to apply inside `CarDb` during the next handshake. Full JSON payloads are validated against [inbox-mutation.schema.json](../protocol/v1/schemas/inbox-mutation.schema.json).

Supported mutation `type` values:

- **Charges & parking**: `charge.set_cost`, `parking_cost.upsert`, `parking_cost.delete`
- **Car diary**: `diary.upsert`, `diary.delete`, `diary.add_occurrence`, `diary.resolve`
- **Tolls & trips**: `toll_booth.update`, `toll_passage.set_cost`, `trip_edit.create`, `trip_edit.delete`
- **Maintenance intervals**: `schedule_config.update`

Once Drive Assist applies (or safely deduplicates/skips) a mutation, it returns its `mutation_id` inside `ack_inbox_ids[]` in the next `POST /batches` call so the server never re-delivers it.

---

## Building Your Own Server (Conformance Tiers)

You can implement DriveSync v1 in any language or framework (Python/FastAPI, Go, Node.js, Elixir/Phoenix, etc.). Pick the tier that fits your needs:

| Tier | What You Implement | Server Advertises | Result |
| --- | --- | --- | --- |
| **Tier 1: Read-Only Archive** | `GET /sync` + `POST /batches` (CAS `base_seq -> next_seq` + `X-Payload-SHA256` verification) | `capabilities: []` | Complete mirror of trips, routes, charges, tolls, parking, diary text, and 12V/HV health. |
| **Tier 2: Archive + Video Clips** | Tier 1 + `HEAD` / `PUT /blobs/{sha256}` | `capabilities: ["blobs.v1"]` | Also receives dashcam MP4 clips attached to incident diary entries. |
| **Tier 3: Full Two-Way Companion** | Tier 2 + queued edits returned in `inbox[]` and retired via `ack_inbox_ids[]` | `capabilities: ["blobs.v1", "inbox.v1"]` | Full two-way dashboard where cost edits, resolved diary items, and trip edits flow back to the car. |

### Reference Files in This Repository

- Wire contract overview: [protocol/v1/README.md](../protocol/v1/README.md)
- JSON Schemas: [sync-response.schema.json](../protocol/v1/schemas/sync-response.schema.json), [batch-request.schema.json](../protocol/v1/schemas/batch-request.schema.json), [batch-response.schema.json](../protocol/v1/schemas/batch-response.schema.json), [inbox-mutation.schema.json](../protocol/v1/schemas/inbox-mutation.schema.json)
- Golden contract fixtures: [sync-fresh.json](../protocol/v1/fixtures/sync-fresh.json), [sync-active.json](../protocol/v1/fixtures/sync-active.json), [batch-append-all-collections.json](../protocol/v1/fixtures/batch-append-all-collections.json), [batch-delete-and-ack.json](../protocol/v1/fixtures/batch-delete-and-ack.json), [batch-heartbeat.json](../protocol/v1/fixtures/batch-heartbeat.json)
- Car client implementation & tests: [DriveSyncProtocol.java](../drivemem/src/main/java/com/geely/drivemem/sync/DriveSyncProtocol.java), [DriveSyncEngine.java](../drivemem/src/main/java/com/geely/drivemem/sync/DriveSyncEngine.java)
