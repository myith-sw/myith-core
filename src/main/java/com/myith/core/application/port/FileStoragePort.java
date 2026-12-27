package com.myith.core.application.port;

public interface FileStoragePort {
    PresignResult generatePresignedUploadUrl(String fileKey, String contentType, Long sizeBytes);

    record PresignResult(String uploadUrl, String fileKey, int expiresIn) {}
}
