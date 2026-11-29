package com.geely.drivemem.sync;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Standard {@link HttpURLConnection} implementation of {@link DriveSyncTransport}.
 * Sends uncompressed SHA-256 digests (`X-Payload-SHA256`) and gzipped batch JSON.
 */
public final class HttpDriveSyncTransport implements DriveSyncTransport {
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int BLOB_READ_TIMEOUT_MS = 60_000;
    private static final int STREAM_CHUNK_BYTES = 32 * 1024;

    @Override
    public DriveSyncProtocol.HandshakeResponse handshake(
            String baseUrl, String vehicleId, String token) throws IOException {
        String url = vehicleUrl(baseUrl, vehicleId, "/sync");
        HttpURLConnection conn = null;
        try {
            conn = open(url, "GET", token, READ_TIMEOUT_MS);
            int code = conn.getResponseCode();
            String body = readResponseBody(conn, code >= 400);
            if (code < 200 || code >= 300) {
                throw new IOException("Handshake HTTP " + code
                    + (body.isEmpty() ? "" : ": " + body));
            }
            return DriveSyncProtocol.parseHandshake(body);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    @Override
    public boolean headBlob(String baseUrl, String vehicleId, String sha256, String token)
            throws IOException {
        String url = vehicleUrl(baseUrl, vehicleId, "/blobs/" + encodeSeg(sha256));
        HttpURLConnection conn = null;
        try {
            conn = open(url, "HEAD", token, READ_TIMEOUT_MS);
            int code = conn.getResponseCode();
            if (code == 200) {
                return true;
            }
            if (code == 404) {
                return false;
            }
            throw new IOException("HEAD blob HTTP " + code);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    @Override
    public boolean putBlob(String baseUrl, String vehicleId, String sha256, File file,
                           String mimeType, String token) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("Missing blob file");
        }
        String url = vehicleUrl(baseUrl, vehicleId, "/blobs/" + encodeSeg(sha256));
        String contentType = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "video/mp4";
        long len = file.length();
        HttpURLConnection conn = null;
        try {
            conn = open(url, "PUT", token, BLOB_READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", contentType);
            conn.setRequestProperty(DriveSyncProtocol.HEADER_PAYLOAD_SHA256, sha256);
            conn.setFixedLengthStreamingMode(len);
            byte[] buf = new byte[STREAM_CHUNK_BYTES];
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = conn.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) {
                        out.write(buf, 0, n);
                    }
                }
            }
            int code = conn.getResponseCode();
            String body = readResponseBody(conn, code >= 400);
            if (code == 200 || code == 201) {
                return true;
            }
            throw new IOException("PUT blob HTTP " + code + (body.isEmpty() ? "" : ": " + body));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    @Override
    public DriveSyncProtocol.BatchCommitResult postBatch(
            String baseUrl, String vehicleId, String batchId,
            byte[] uncompressedJson, String token) throws IOException {
        String sha256 = DriveSyncProtocol.sha256Hex(uncompressedJson);
        byte[] gzipped = DriveSyncProtocol.gzip(uncompressedJson);
        String url = vehicleUrl(baseUrl, vehicleId, "/batches");
        HttpURLConnection conn = null;
        try {
            conn = open(url, "POST", token, READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Content-Encoding", "gzip");
            conn.setRequestProperty(DriveSyncProtocol.HEADER_PAYLOAD_SHA256, sha256);
            conn.setRequestProperty(DriveSyncProtocol.HEADER_IDEMPOTENCY_KEY, batchId);
            conn.setFixedLengthStreamingMode(gzipped.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(gzipped);
            }
            int code = conn.getResponseCode();
            String body = readResponseBody(conn, code >= 400);
            return DriveSyncProtocol.parseBatchResponse(code, body);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static HttpURLConnection open(String urlStr, String method, String token, int readTimeoutMs)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestProperty(DriveSyncProtocol.HEADER_VERSION,
            String.valueOf(DriveSyncProtocol.PROTOCOL_VERSION));
        if (token != null && !token.trim().isEmpty()) {
            conn.setRequestProperty(DriveSyncProtocol.HEADER_AUTHORIZATION, "Bearer " + token.trim());
        }
        return conn;
    }

    private static String vehicleUrl(String baseUrl, String vehicleId, String suffix)
            throws IOException {
        String norm = DriveSyncProtocol.normalizeBaseUrl(baseUrl);
        if (norm == null) {
            throw new IOException("Invalid sync server URL");
        }
        return norm + "/v1/vehicles/" + encodeSeg(vehicleId) + suffix;
    }

    private static String encodeSeg(String raw) {
        try {
            return URLEncoder.encode(raw != null ? raw : "", "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            return raw != null ? raw : "";
        }
    }

    private static String readResponseBody(HttpURLConnection conn, boolean preferError)
            throws IOException {
        InputStream stream = preferError ? conn.getErrorStream() : conn.getInputStream();
        if (stream == null && !preferError) {
            stream = conn.getErrorStream();
        }
        if (stream == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (InputStream in = stream) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
