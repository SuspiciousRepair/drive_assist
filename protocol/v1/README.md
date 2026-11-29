# DriveSync v1 Protocol Contract

This directory defines the canonical wire contract for **DriveSync v1**, the optional HTTP/JSON atomic state-replication standard implemented by Drive Assist. Sending telemetry out with DriveSync is **off by default**, and no server is included in this repository — users who enable it must build or self-host their own server implementing these endpoints and schemas.

See the [DriveSync v1 Protocol Standard](../../docs/DRIVESYNC-PROTOCOL.md) for the full specification and conformance tiers, and [SYNC-PROTOCOL-ROADMAP.md](../../plan/active/SYNC-PROTOCOL-ROADMAP.md) for the design rationale and `CarDb` outbox guarantees.

## Files

- `schemas/sync-response.schema.json` — `GET /v1/vehicles/{vehicle_id}/sync` response payload (handshake, cursor discovery, and Level 2 inbox).
- `schemas/batch-request.schema.json` — `POST /v1/vehicles/{vehicle_id}/batches` request envelope, `vehicle_state`, and all 11 canonical collection schemas (`daily_stat`, `trip`, `trip_route`, `trip_edit`, `charge_session`, `valet_session`, `toll_booth`, `toll_passage`, `parking_cost`, `diary_entry`, `health_reading`).
- `schemas/batch-response.schema.json` — `200 OK`, `409 Conflict` (`cursor_mismatch`), and `424 Failed Dependency` (`missing_blobs`) responses.
- `schemas/inbox-mutation.schema.json` — Level 2 two-way inbox mutation payloads (`diary.*`, `charge.set_cost`, `parking_cost.*`, `toll_booth.update`, `toll_passage.set_cost`, `trip_edit.*`, `schedule_config.update`).
- `fixtures/*.json` — Golden contract payloads validated by both `DriveCompanion` (ExUnit) and Drive Assist (JVM unit tests).

## Required HTTP Headers

| Header | Direction | Requirement | Notes |
|---|---|---|---|
| `DriveSync-Version` | Both | Required | `"1"` |
| `Content-Type` | Both | Required | `application/json; charset=utf-8` (or `video/mp4` / `application/octet-stream` for blobs) |
| `Content-Encoding` | Car -> Server | Optional | `gzip` on batch POSTs |
| `X-Payload-SHA256` | Car -> Server | Required | Lowercase hex SHA-256 of the **uncompressed** JSON body (or raw blob bytes) |
| `Idempotency-Key` | Car -> Server | Required on POST | Batch UUID (`batch_id`) |
| `Authorization` | Car -> Server | Optional | `Bearer <TOKEN>`; omitted when no shared token is configured |

## Endpoints Summary

1. `GET /v1/vehicles/{vehicle_id}/sync` — Handshake & cursor discovery (`dataset_epoch`, `committed_seq`, `capabilities`, `inbox`). Auto-registers unknown `{vehicle_id}` values with `committed_seq: 0`.
2. `HEAD` / `PUT /v1/vehicles/{vehicle_id}/blobs/{sha256}` — Content-addressed media uploads (required before committing a batch that references `clip_blob_sha256` when `"blobs.v1"` is advertised).
3. `POST /v1/vehicles/{vehicle_id}/batches` — Single-transaction Compare-and-Swap (`base_seq -> next_seq`) commit of ordered outbox changes, `vehicle_state`, and `ack_inbox_ids`.
