package com.geely.drivemem.sync;

import java.io.File;
import java.io.IOException;

/**
 * Pure-JVM HTTP transport abstraction for DriveSync v1 endpoints.
 */
public interface DriveSyncTransport {
    DriveSyncProtocol.HandshakeResponse handshake(String baseUrl, String vehicleId, String token)
        throws IOException;

    boolean headBlob(String baseUrl, String vehicleId, String sha256, String token)
        throws IOException;

    boolean putBlob(String baseUrl, String vehicleId, String sha256, File file, String mimeType,
                    String token) throws IOException;

    DriveSyncProtocol.BatchCommitResult postBatch(String baseUrl, String vehicleId, String batchId,
                                                  byte[] uncompressedJson, String token)
        throws IOException;
}
