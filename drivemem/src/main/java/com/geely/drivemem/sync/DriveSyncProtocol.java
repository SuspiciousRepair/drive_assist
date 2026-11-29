package com.geely.drivemem.sync;

import com.geely.drivemem.car.SyncJournal;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Pure-JVM DriveSync v1 wire protocol helpers, hashing, gzip compression, and JSON DTOs.
 */
public final class DriveSyncProtocol {
    public static final int PROTOCOL_VERSION = 1;
    public static final String ENCODING_PLAIN = "plain";
    public static final String MODE_APPEND = "append";
    public static final String MODE_REPLACE_EPOCH = "replace_epoch";

    public static final String HEADER_VERSION = "DriveSync-Version";
    public static final String HEADER_PAYLOAD_SHA256 = "X-Payload-SHA256";
    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String HEADER_AUTHORIZATION = "Authorization";

    public static final String CAP_BLOBS_V1 = "blobs.v1";
    public static final String CAP_INBOX_V1 = "inbox.v1";

    private static final int DEFAULT_MAX_BATCH_RECORDS = 250;
    private static final int DEFAULT_MAX_BATCH_BYTES = 2_097_152;
    private static final int STREAM_BUF_BYTES = 32 * 1024;

    private static final Set<String> SYNCABLE_COLLECTIONS = Collections.unmodifiableSet(
        new HashSet<>(Arrays.asList(
            SyncJournal.COL_DAILY_STAT,
            SyncJournal.COL_TRIP,
            SyncJournal.COL_TRIP_ROUTE,
            SyncJournal.COL_TRIP_EDIT,
            SyncJournal.COL_CHARGE_SESSION,
            SyncJournal.COL_VALET_SESSION,
            SyncJournal.COL_TOLL_BOOTH,
            SyncJournal.COL_TOLL_PASSAGE,
            SyncJournal.COL_PARKING_COST,
            SyncJournal.COL_DIARY_ENTRY,
            SyncJournal.COL_HEALTH_READING
        )));

    private DriveSyncProtocol() {}

    /** Normalizes a DriveCompanion server base URL (http/https only, no trailing slash). */
    public static String normalizeBaseUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isEmpty()) {
                return null;
            }
            String lowerScheme = scheme.toLowerCase(Locale.US);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return null;
            }
            return trimmed;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Sanitizes a vehicle identifier to DriveSync v1 rules (`[A-Za-z0-9._-]{1,64}`). */
    public static String sanitizeVehicleId(String raw) {
        if (raw != null) {
            StringBuilder sb = new StringBuilder();
            String trimmed = raw.trim();
            for (int i = 0; i < trimmed.length() && sb.length() < 64; i++) {
                char ch = trimmed.charAt(i);
                if ((ch >= 'A' && ch <= 'Z')
                        || (ch >= 'a' && ch <= 'z')
                        || (ch >= '0' && ch <= '9')
                        || ch == '.' || ch == '_' || ch == '-') {
                    sb.append(ch);
                }
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }
        return "ex2-ihu";
    }

    /** Returns true only for the 11 canonical DriveSync v1 `changes[]` collections. */
    public static boolean isSyncableCollection(String collection) {
        return collection != null && SYNCABLE_COLLECTIONS.contains(collection);
    }

    /** Computes lowercase 64-char hex SHA-256 of an in-memory byte array. */
    public static String sha256Hex(byte[] bytes) {
        MessageDigest md = sha256Digest();
        if (bytes != null) {
            md.update(bytes);
        }
        return toHex(md.digest());
    }

    /** Computes lowercase 64-char hex SHA-256 of a file using streaming 32 KB chunks. */
    public static String sha256Hex(File file) throws IOException {
        MessageDigest md = sha256Digest();
        byte[] buf = new byte[STREAM_BUF_BYTES];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    md.update(buf, 0, n);
                }
            }
        }
        return toHex(md.digest());
    }

    /** Compresses bytes using gzip. */
    public static byte[] gzip(byte[] plain) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            if (plain != null && plain.length > 0) {
                gz.write(plain);
            }
        }
        return out.toByteArray();
    }

    /** Decompresses gzip bytes back to raw bytes. */
    public static byte[] gunzip(byte[] gzBytes) throws IOException {
        if (gzBytes == null || gzBytes.length == 0) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (InputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(gzBytes))) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
        }
        return out.toByteArray();
    }

    /** Level 2 server-to-car mutation item returned in `/sync` handshake. */
    public static final class InboxMutation {
        public final String mutationId;
        public final String encoding;
        public final String type;
        public final long createdMs;
        public final JSONObject payload;

        public InboxMutation(String mutationId, String encoding, String type,
                             long createdMs, JSONObject payload) {
            this.mutationId = mutationId;
            this.encoding = encoding;
            this.type = type;
            this.createdMs = createdMs;
            this.payload = payload;
        }
    }

    /** Parsed `GET /v1/vehicles/{id}/sync` handshake response. */
    public static final class HandshakeResponse {
        public final int protocolVersion;
        public final String encoding;
        public final String serverId;
        public final long serverTimeMs;
        public final Set<String> capabilities;
        public final String datasetEpoch;
        public final long committedSeq;
        public final int maxBatchRecords;
        public final int maxBatchBytes;
        public final List<InboxMutation> inbox;

        public HandshakeResponse(int protocolVersion, String encoding, String serverId,
                                 long serverTimeMs, Set<String> capabilities, String datasetEpoch,
                                 long committedSeq, int maxBatchRecords, int maxBatchBytes,
                                 List<InboxMutation> inbox) {
            this.protocolVersion = protocolVersion;
            this.encoding = encoding;
            this.serverId = serverId;
            this.serverTimeMs = serverTimeMs;
            this.capabilities = capabilities != null
                ? Collections.unmodifiableSet(new LinkedHashSet<>(capabilities))
                : Collections.emptySet();
            this.datasetEpoch = datasetEpoch;
            this.committedSeq = Math.max(0L, committedSeq);
            this.maxBatchRecords = maxBatchRecords > 0 ? maxBatchRecords : DEFAULT_MAX_BATCH_RECORDS;
            this.maxBatchBytes = maxBatchBytes > 0 ? maxBatchBytes : DEFAULT_MAX_BATCH_BYTES;
            this.inbox = inbox != null ? Collections.unmodifiableList(new ArrayList<>(inbox))
                : Collections.emptyList();
        }

        public boolean hasCapability(String cap) {
            return capabilities.contains(cap);
        }
    }

    /** Outcome of `POST /v1/vehicles/{id}/batches`. */
    public static final class BatchCommitResult {
        public enum Status { OK, CURSOR_MISMATCH, MISSING_BLOBS, HTTP_ERROR }

        public final Status status;
        public final int httpCode;
        public final long committedSeq;
        public final String datasetEpoch;
        public final List<String> ackedInboxIds;
        public final List<String> missingBlobs;
        public final String errorDetail;

        private BatchCommitResult(Status status, int httpCode, long committedSeq,
                                  String datasetEpoch, List<String> ackedInboxIds,
                                  List<String> missingBlobs, String errorDetail) {
            this.status = status;
            this.httpCode = httpCode;
            this.committedSeq = committedSeq;
            this.datasetEpoch = datasetEpoch;
            this.ackedInboxIds = ackedInboxIds != null
                ? Collections.unmodifiableList(new ArrayList<>(ackedInboxIds))
                : Collections.emptyList();
            this.missingBlobs = missingBlobs != null
                ? Collections.unmodifiableList(new ArrayList<>(missingBlobs))
                : Collections.emptyList();
            this.errorDetail = errorDetail;
        }

        public static BatchCommitResult ok(int httpCode, long committedSeq, String datasetEpoch,
                                           List<String> ackedInboxIds) {
            return new BatchCommitResult(Status.OK, httpCode, committedSeq, datasetEpoch,
                ackedInboxIds, Collections.emptyList(), null);
        }

        public static BatchCommitResult cursorMismatch(int httpCode, String serverEpoch,
                                                       long committedSeq, String detail) {
            return new BatchCommitResult(Status.CURSOR_MISMATCH, httpCode, committedSeq,
                serverEpoch, Collections.emptyList(), Collections.emptyList(), detail);
        }

        public static BatchCommitResult missingBlobs(int httpCode, List<String> missing,
                                                     String detail) {
            return new BatchCommitResult(Status.MISSING_BLOBS, httpCode, -1L, null,
                Collections.emptyList(), missing, detail);
        }

        public static BatchCommitResult httpError(int httpCode, String detail) {
            return new BatchCommitResult(Status.HTTP_ERROR, httpCode, -1L, null,
                Collections.emptyList(), Collections.emptyList(), detail);
        }
    }

    /** Parses a `GET /v1/vehicles/{id}/sync` JSON response. */
    public static HandshakeResponse parseHandshake(String json) throws IOException {
        if (json == null || json.trim().isEmpty()) {
            throw new IOException("Empty handshake response");
        }
        try {
            JSONObject obj = new JSONObject(json);
            int proto = obj.optInt("protocol_version", -1);
            if (proto != PROTOCOL_VERSION) {
                throw new IOException("Unsupported protocol_version: " + proto);
            }
            String enc = obj.optString("encoding", ENCODING_PLAIN);
            if (!ENCODING_PLAIN.equals(enc)) {
                throw new IOException("Unsupported encoding: " + enc);
            }
            String serverId = obj.optString("server_id", "");
            long serverTimeMs = obj.optLong("server_time_ms", 0L);

            Set<String> caps = new LinkedHashSet<>();
            JSONArray capArr = obj.optJSONArray("capabilities");
            if (capArr != null) {
                for (int i = 0; i < capArr.length(); i++) {
                    String c = capArr.optString(i, null);
                    if (c != null && !c.isEmpty()) {
                        caps.add(c);
                    }
                }
            }

            String datasetEpoch = obj.isNull("dataset_epoch")
                ? null : obj.optString("dataset_epoch", null);
            if (datasetEpoch != null && datasetEpoch.isEmpty()) {
                datasetEpoch = null;
            }
            long committedSeq = obj.optLong("committed_seq", 0L);
            int maxRecs = obj.optInt("max_batch_records", DEFAULT_MAX_BATCH_RECORDS);
            int maxBytes = obj.optInt("max_batch_bytes", DEFAULT_MAX_BATCH_BYTES);

            List<InboxMutation> inbox = new ArrayList<>();
            JSONArray inboxArr = obj.optJSONArray("inbox");
            if (inboxArr != null) {
                for (int i = 0; i < inboxArr.length(); i++) {
                    JSONObject item = inboxArr.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String mutId = item.optString("mutation_id", "");
                    String mutEnc = item.optString("encoding", ENCODING_PLAIN);
                    String type = item.optString("type", "");
                    long createdMs = item.optLong("created_ms", 0L);
                    JSONObject payload = item.optJSONObject("payload");
                    if (!mutId.isEmpty() && ENCODING_PLAIN.equals(mutEnc)
                            && !type.isEmpty() && payload != null) {
                        inbox.add(new InboxMutation(mutId, mutEnc, type, createdMs, payload));
                    }
                }
            }
            return new HandshakeResponse(proto, enc, serverId, serverTimeMs, caps, datasetEpoch,
                committedSeq, maxRecs, maxBytes, inbox);
        } catch (JSONException e) {
            throw new IOException("Invalid handshake JSON: " + e.getMessage(), e);
        }
    }

    /** Parses a `POST /v1/vehicles/{id}/batches` HTTP response (`200`, `409`, `424`, or error). */
    public static BatchCommitResult parseBatchResponse(int httpCode, String body) {
        String trimmed = body == null ? "" : body.trim();
        if (httpCode >= 200 && httpCode < 300) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                long seq = obj.optLong("committed_seq", 0L);
                String epoch = obj.isNull("dataset_epoch") ? null : obj.optString("dataset_epoch", null);
                List<String> acked = new ArrayList<>();
                JSONArray arr = obj.optJSONArray("acked_inbox_ids");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String id = arr.optString(i, null);
                        if (id != null && !id.isEmpty()) {
                            acked.add(id);
                        }
                    }
                }
                return BatchCommitResult.ok(httpCode, seq, epoch, acked);
            } catch (JSONException e) {
                return BatchCommitResult.httpError(httpCode, "Invalid 200 JSON: " + e.getMessage());
            }
        }
        if (httpCode == 409) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                String epoch = obj.isNull("server_dataset_epoch")
                    ? null : obj.optString("server_dataset_epoch", null);
                long seq = obj.optLong("committed_seq", 0L);
                return BatchCommitResult.cursorMismatch(httpCode, epoch, seq, trimmed);
            } catch (JSONException e) {
                return BatchCommitResult.cursorMismatch(httpCode, null, 0L, trimmed);
            }
        }
        if (httpCode == 424) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                List<String> missing = new ArrayList<>();
                JSONArray arr = obj.optJSONArray("missing_blobs");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String sha = arr.optString(i, null);
                        if (sha != null && !sha.isEmpty()) {
                            missing.add(sha);
                        }
                    }
                }
                return BatchCommitResult.missingBlobs(httpCode, missing, trimmed);
            } catch (JSONException e) {
                return BatchCommitResult.httpError(httpCode, "Invalid 424 JSON: " + e.getMessage());
            }
        }
        return BatchCommitResult.httpError(httpCode,
            trimmed.isEmpty() ? ("HTTP " + httpCode) : ("HTTP " + httpCode + ": " + trimmed));
    }

    /** Builds a canonical DriveSync v1 batch request envelope JSON object. */
    public static JSONObject buildBatchEnvelope(
            String batchId,
            String mode,
            String datasetEpoch,
            long baseSeq,
            long nextSeq,
            boolean hasMore,
            long sentAtMs,
            List<String> ackInboxIds,
            JSONObject vehicleState,
            JSONArray changes) throws JSONException {
        JSONObject env = new JSONObject();
        env.put("protocol_version", PROTOCOL_VERSION);
        env.put("encoding", ENCODING_PLAIN);
        env.put("batch_id", batchId);
        env.put("mode", mode != null ? mode : MODE_APPEND);
        env.put("dataset_epoch", datasetEpoch);
        env.put("base_seq", baseSeq);
        env.put("next_seq", nextSeq);
        env.put("has_more", hasMore);
        env.put("sent_at_ms", sentAtMs);

        JSONArray ackArr = new JSONArray();
        if (ackInboxIds != null) {
            for (String id : ackInboxIds) {
                if (id != null && !id.isEmpty()) {
                    ackArr.put(id);
                }
            }
        }
        env.put("ack_inbox_ids", ackArr);
        env.put("vehicle_state", vehicleState != null ? vehicleState : new JSONObject());
        env.put("changes", changes != null ? changes : new JSONArray());
        return env;
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] digest) {
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            int hi = (b >>> 4) & 0x0F;
            int lo = b & 0x0F;
            sb.append(Character.forDigit(hi, 16));
            sb.append(Character.forDigit(lo, 16));
        }
        return sb.toString();
    }
}
