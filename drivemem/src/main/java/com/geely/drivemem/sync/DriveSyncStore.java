package com.geely.drivemem.sync;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Storage boundary for {@link DriveSyncEngine}, implemented against {@code CarDb} on Android
 * and against {@code SqliteTestDb} in pure-JVM tests.
 */
public interface DriveSyncStore {

    /** Persistent client sync cursor metadata stored locally (never sent in `changes[]`). */
    final class SyncMeta {
        public String datasetEpoch;
        public boolean seededBaseline;
        public long lastCommittedSeq;
        public long lastSyncMs;
        public final List<String> pendingAckIds;

        public SyncMeta(String datasetEpoch, boolean seededBaseline, long lastCommittedSeq,
                        long lastSyncMs, List<String> pendingAckIds) {
            this.datasetEpoch = datasetEpoch;
            this.seededBaseline = seededBaseline;
            this.lastCommittedSeq = Math.max(0L, lastCommittedSeq);
            this.lastSyncMs = Math.max(0L, lastSyncMs);
            this.pendingAckIds = pendingAckIds != null
                ? new ArrayList<>(pendingAckIds) : new ArrayList<>();
        }

        public static SyncMeta empty() {
            return new SyncMeta(null, false, 0L, 0L, Collections.emptyList());
        }

        public String toJson() {
            try {
                JSONObject obj = new JSONObject();
                obj.put("dataset_epoch", datasetEpoch != null ? datasetEpoch : JSONObject.NULL);
                obj.put("seeded_baseline", seededBaseline);
                obj.put("last_committed_seq", lastCommittedSeq);
                obj.put("last_sync_ms", lastSyncMs);
                JSONArray acks = new JSONArray();
                for (String id : pendingAckIds) {
                    if (id != null && !id.isEmpty()) {
                        acks.put(id);
                    }
                }
                obj.put("pending_ack_ids", acks);
                return obj.toString();
            } catch (JSONException e) {
                return "{}";
            }
        }

        public static SyncMeta fromJson(String json) {
            if (json == null || json.trim().isEmpty()) {
                return empty();
            }
            try {
                JSONObject obj = new JSONObject(json);
                String epoch = obj.isNull("dataset_epoch")
                    ? null : obj.optString("dataset_epoch", null);
                if (epoch != null && epoch.isEmpty()) {
                    epoch = null;
                }
                boolean seeded = obj.optBoolean("seeded_baseline", false);
                long seq = obj.optLong("last_committed_seq", 0L);
                long syncMs = obj.optLong("last_sync_ms", 0L);
                List<String> acks = new ArrayList<>();
                JSONArray arr = obj.optJSONArray("pending_ack_ids");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String id = arr.optString(i, null);
                        if (id != null && !id.isEmpty()) {
                            acks.add(id);
                        }
                    }
                }
                return new SyncMeta(epoch, seeded, seq, syncMs, acks);
            } catch (JSONException e) {
                return empty();
            }
        }
    }

    /** Contiguous page of coalesced changes read from `sync_change` above {@code baseSeq}. */
    final class OutboxSlice {
        public final long baseSeq;
        public final long nextSeq;
        public final boolean hasMore;
        public final JSONArray changes;
        public final Map<String, File> referencedBlobs;

        public OutboxSlice(long baseSeq, long nextSeq, boolean hasMore,
                           JSONArray changes, Map<String, File> referencedBlobs) {
            this.baseSeq = baseSeq;
            this.nextSeq = nextSeq;
            this.hasMore = hasMore;
            this.changes = changes != null ? changes : new JSONArray();
            this.referencedBlobs = referencedBlobs != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(referencedBlobs))
                : Collections.emptyMap();
        }
    }

    SyncMeta readSyncMeta();

    void saveSyncMeta(SyncMeta meta);

    void seedFullHistoryIfNeeded();

    OutboxSlice readOutboxSlice(long afterSeq, int maxRecords, int maxBytes, boolean includeBlobs);

    JSONObject buildVehicleState(long nowMs);

    boolean applyInboxMutation(DriveSyncProtocol.InboxMutation mutation, long nowMs);
}
