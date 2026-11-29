package com.geely.drivemem.sync;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-JVM DriveSync v1 synchronization engine driving handshake, Level 2 inbox application,
 * content-addressed blob pre-upload, and Compare-and-Swap (`base_seq -> next_seq`) batch commits.
 */
public final class DriveSyncEngine {
    private static final int MAX_BATCHES_PER_RUN = 20;
    private static final int CLIENT_MAX_RECORDS = 250;
    private static final int CLIENT_MAX_BYTES = 1_800_000;

    private DriveSyncEngine() {}

    /** Result of a full synchronization cycle. */
    public static final class SyncOutcome {
        public final boolean ok;
        public final String serverId;
        public final long committedSeq;
        public final int batchesSent;
        public final int changesSent;
        public final int blobsUploaded;
        public final int inboxApplied;
        public final String errorDetail;

        private SyncOutcome(boolean ok, String serverId, long committedSeq, int batchesSent,
                            int changesSent, int blobsUploaded, int inboxApplied,
                            String errorDetail) {
            this.ok = ok;
            this.serverId = serverId;
            this.committedSeq = committedSeq;
            this.batchesSent = batchesSent;
            this.changesSent = changesSent;
            this.blobsUploaded = blobsUploaded;
            this.inboxApplied = inboxApplied;
            this.errorDetail = errorDetail;
        }

        public static SyncOutcome success(String serverId, long committedSeq, int batchesSent,
                                          int changesSent, int blobsUploaded, int inboxApplied) {
            return new SyncOutcome(true, serverId, committedSeq, batchesSent,
                changesSent, blobsUploaded, inboxApplied, null);
        }

        public static SyncOutcome failure(String serverId, long committedSeq, int batchesSent,
                                          int changesSent, int blobsUploaded, int inboxApplied,
                                          String errorDetail) {
            return new SyncOutcome(false, serverId, committedSeq, batchesSent,
                changesSent, blobsUploaded, inboxApplied, errorDetail);
        }
    }

    /** Executes one lightweight handshake check (`GET /v1/vehicles/{id}/sync`). */
    public static DriveSyncProtocol.HandshakeResponse testHandshake(
            String baseUrl, String vehicleId, String token, DriveSyncTransport transport)
            throws IOException {
        String normUrl = DriveSyncProtocol.normalizeBaseUrl(baseUrl);
        if (normUrl == null) {
            throw new IOException("Invalid DriveCompanion server URL");
        }
        if (transport == null) {
            throw new IOException("No transport configured");
        }
        String vid = DriveSyncProtocol.sanitizeVehicleId(vehicleId);
        return transport.handshake(normUrl, vid, token);
    }

    /** Executes a complete CAS sync cycle (handshake -> inbox -> blobs -> batches). */
    public static SyncOutcome syncOnce(
            String baseUrl,
            String vehicleId,
            String token,
            DriveSyncStore store,
            DriveSyncTransport transport,
            long nowMs) {
        String normUrl = DriveSyncProtocol.normalizeBaseUrl(baseUrl);
        if (normUrl == null) {
            return SyncOutcome.failure(null, 0L, 0, 0, 0, 0, "Invalid sync server URL");
        }
        if (store == null || transport == null) {
            return SyncOutcome.failure(null, 0L, 0, 0, 0, 0, "Missing sync store or transport");
        }
        String vid = DriveSyncProtocol.sanitizeVehicleId(vehicleId);

        DriveSyncProtocol.HandshakeResponse hs;
        try {
            hs = transport.handshake(normUrl, vid, token);
        } catch (IOException e) {
            return SyncOutcome.failure(null, 0L, 0, 0, 0, 0, e.getMessage());
        }

        DriveSyncStore.SyncMeta meta = store.readSyncMeta();
        if (meta == null) {
            meta = DriveSyncStore.SyncMeta.empty();
        }
        if (meta.datasetEpoch == null || meta.datasetEpoch.isEmpty()) {
            meta.datasetEpoch = UUID.randomUUID().toString();
            store.saveSyncMeta(meta);
        }

        store.seedFullHistoryIfNeeded();

        boolean supportsBlobs = hs.hasCapability(DriveSyncProtocol.CAP_BLOBS_V1);
        boolean supportsInbox = hs.hasCapability(DriveSyncProtocol.CAP_INBOX_V1);

        int inboxApplied = 0;
        if (supportsInbox && !hs.inbox.isEmpty()) {
            Set<String> ackSet = new LinkedHashSet<>(meta.pendingAckIds);
            for (DriveSyncProtocol.InboxMutation mut : hs.inbox) {
                boolean handled = store.applyInboxMutation(mut, nowMs);
                if (handled) {
                    inboxApplied++;
                }
                ackSet.add(mut.mutationId);
            }
            meta.pendingAckIds.clear();
            meta.pendingAckIds.addAll(ackSet);
            store.saveSyncMeta(meta);
        }

        String mode;
        long cursor;
        if (hs.datasetEpoch == null || hs.committedSeq == 0L) {
            mode = DriveSyncProtocol.MODE_APPEND;
            cursor = 0L;
        } else if (!hs.datasetEpoch.equals(meta.datasetEpoch)) {
            mode = DriveSyncProtocol.MODE_REPLACE_EPOCH;
            cursor = 0L;
        } else {
            mode = DriveSyncProtocol.MODE_APPEND;
            cursor = hs.committedSeq;
        }

        int recordLimit = Math.max(1, Math.min(CLIENT_MAX_RECORDS, hs.maxBatchRecords));
        int byteLimit = Math.max(16_384, Math.min(CLIENT_MAX_BYTES, hs.maxBatchBytes));

        int batchesSent = 0;
        int changesSent = 0;
        int blobsUploaded = 0;
        Set<String> uploadedThisRun = new HashSet<>();

        for (int batchIdx = 0; batchIdx < MAX_BATCHES_PER_RUN; batchIdx++) {
            DriveSyncStore.OutboxSlice slice = store.readOutboxSlice(
                cursor, recordLimit, byteLimit, supportsBlobs);
            int sliceCount = slice.changes.length();
            boolean nothingNew = (sliceCount == 0 && slice.nextSeq == cursor);
            if (nothingNew && batchIdx > 0 && meta.pendingAckIds.isEmpty()) {
                break;
            }
            if (nothingNew) {
                byte[] envBytes;
                try {
                    JSONObject vehicleState = store.buildVehicleState(nowMs);
                    JSONObject env = DriveSyncProtocol.buildBatchEnvelope(
                        "b-" + UUID.randomUUID().toString(),
                        DriveSyncProtocol.MODE_APPEND,
                        meta.datasetEpoch,
                        cursor,
                        cursor,
                        false,
                        nowMs,
                        new ArrayList<>(meta.pendingAckIds),
                        vehicleState,
                        new JSONArray());
                    envBytes = env.toString().getBytes(StandardCharsets.UTF_8);
                } catch (JSONException e) {
                    return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                        changesSent, blobsUploaded, inboxApplied,
                        "Heartbeat encode failed: " + e.getMessage());
                }
                DriveSyncProtocol.BatchCommitResult res;
                try {
                    res = transport.postBatch(normUrl, vid,
                        extractBatchId(envBytes), envBytes, token);
                } catch (IOException e) {
                    return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                        changesSent, blobsUploaded, inboxApplied, e.getMessage());
                }
                if (res.status != DriveSyncProtocol.BatchCommitResult.Status.OK) {
                    return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                        changesSent, blobsUploaded, inboxApplied, res.errorDetail);
                }
                batchesSent++;
                reconcileAcks(meta, res);
                meta.lastCommittedSeq = res.committedSeq;
                meta.lastSyncMs = nowMs;
                store.saveSyncMeta(meta);
                cursor = res.committedSeq;
                break;
            }

            if (supportsBlobs && !slice.referencedBlobs.isEmpty()) {
                try {
                    blobsUploaded += uploadNeededBlobs(
                        normUrl, vid, token, slice.referencedBlobs, uploadedThisRun, transport);
                } catch (IOException e) {
                    return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                        changesSent, blobsUploaded, inboxApplied,
                        "Blob upload failed: " + e.getMessage());
                }
            }

            String batchId = "b-" + UUID.randomUUID().toString();
            byte[] envBytes;
            try {
                JSONObject vehicleState = store.buildVehicleState(nowMs);
                JSONObject env = DriveSyncProtocol.buildBatchEnvelope(
                    batchId,
                    mode,
                    meta.datasetEpoch,
                    cursor,
                    slice.nextSeq,
                    slice.hasMore,
                    nowMs,
                    new ArrayList<>(meta.pendingAckIds),
                    vehicleState,
                    slice.changes);
                envBytes = env.toString().getBytes(StandardCharsets.UTF_8);
            } catch (JSONException e) {
                return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                    changesSent, blobsUploaded, inboxApplied,
                    "Batch encode failed: " + e.getMessage());
            }

            DriveSyncProtocol.BatchCommitResult res;
            try {
                res = transport.postBatch(normUrl, vid, batchId, envBytes, token);
                if (res.status == DriveSyncProtocol.BatchCommitResult.Status.MISSING_BLOBS
                        && supportsBlobs && !res.missingBlobs.isEmpty()) {
                    for (String sha : res.missingBlobs) {
                        File f = slice.referencedBlobs.get(sha);
                        if (f != null && f.isFile()) {
                            transport.putBlob(normUrl, vid, sha, f, "video/mp4", token);
                            uploadedThisRun.add(sha);
                            blobsUploaded++;
                        }
                    }
                    res = transport.postBatch(normUrl, vid, batchId, envBytes, token);
                }
            } catch (IOException e) {
                return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                    changesSent, blobsUploaded, inboxApplied, e.getMessage());
            }

            if (res.status != DriveSyncProtocol.BatchCommitResult.Status.OK) {
                return SyncOutcome.failure(hs.serverId, cursor, batchesSent,
                    changesSent, blobsUploaded, inboxApplied, res.errorDetail);
            }

            batchesSent++;
            changesSent += sliceCount;
            reconcileAcks(meta, res);
            cursor = res.committedSeq;
            meta.lastCommittedSeq = cursor;
            meta.lastSyncMs = nowMs;
            store.saveSyncMeta(meta);
            mode = DriveSyncProtocol.MODE_APPEND;

            if (!slice.hasMore) {
                break;
            }
        }

        return SyncOutcome.success(
            hs.serverId, cursor, batchesSent, changesSent, blobsUploaded, inboxApplied);
    }

    private static int uploadNeededBlobs(
            String normUrl,
            String vid,
            String token,
            Map<String, File> referencedBlobs,
            Set<String> uploadedThisRun,
            DriveSyncTransport transport) throws IOException {
        int uploaded = 0;
        for (Map.Entry<String, File> e : referencedBlobs.entrySet()) {
            String sha = e.getKey();
            File f = e.getValue();
            if (sha == null || f == null || !f.isFile() || uploadedThisRun.contains(sha)) {
                continue;
            }
            if (!transport.headBlob(normUrl, vid, sha, token)) {
                transport.putBlob(normUrl, vid, sha, f, "video/mp4", token);
                uploaded++;
            }
            uploadedThisRun.add(sha);
        }
        return uploaded;
    }

    private static void reconcileAcks(
            DriveSyncStore.SyncMeta meta, DriveSyncProtocol.BatchCommitResult res) {
        if (res.ackedInboxIds.isEmpty() || meta.pendingAckIds.isEmpty()) {
            return;
        }
        meta.pendingAckIds.removeAll(res.ackedInboxIds);
    }

    private static String extractBatchId(byte[] jsonBytes) {
        try {
            return new JSONObject(new String(jsonBytes, StandardCharsets.UTF_8))
                .optString("batch_id", "b-" + UUID.randomUUID().toString());
        } catch (JSONException e) {
            return "b-" + UUID.randomUUID().toString();
        }
    }
}
