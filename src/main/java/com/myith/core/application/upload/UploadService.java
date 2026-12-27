package com.myith.core.application.upload;

import com.myith.core.application.port.FileStoragePort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Service
public class UploadService {

    private final FileStoragePort fileStoragePort;
    private final long maxSizeBytes;
    private final Set<String> allowedExtensions;

    public UploadService(FileStoragePort fileStoragePort,
                         @Value("${policy.upload.max-size-bytes}") long maxSizeBytes,
                         @Value("${policy.upload.allowed-extensions}") List<String> allowedExtensions) {
        this.fileStoragePort = fileStoragePort;
        this.maxSizeBytes = maxSizeBytes;
        this.allowedExtensions = Set.copyOf(allowedExtensions);
    }

    public FileStoragePort.PresignResult presign(Long userId, String fileName, String contentType, Long sizeBytes) {
        if (sizeBytes != null && (sizeBytes <= 0 || sizeBytes > maxSizeBytes)) {
            throw new InvalidFileException("허용된 파일 크기를 확인해 주세요.");
        }
        String key = PortfolioKey.issue(userId, fileName, contentType, allowedExtensions);
        return fileStoragePort.generatePresignedUploadUrl(key, contentType, sizeBytes);
    }

    public static class InvalidFileException extends RuntimeException {
        public InvalidFileException(String message) { super(message); }
    }
}
