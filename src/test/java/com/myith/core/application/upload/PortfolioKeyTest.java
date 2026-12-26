package com.myith.core.application.upload;

import com.myith.core.adapter.out.storage.S3FileStorageAdapter;
import com.myith.core.application.port.FileStoragePort;
import com.myith.core.application.upload.UploadService.InvalidFileException;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PortfolioKeyTest {
    private static final List<String> EXTENSIONS = List.of("pdf", "zip", "tar.gz", "png", "jpg", "jpeg");
    private final UploadService uploads = new UploadService(
            (key, mime, size) -> new FileStoragePort.PresignResult("local", key, 60), 1024, EXTENSIONS);

    @Test
    void keyCarriesAuthenticatedUserAndOneBasename() {
        var key = uploads.presign(17L, "포트폴리오 (최종).PDF", "application/pdf", 1024L).fileKey();
        assertTrue(key.startsWith("uploads/17/"));
        assertTrue(key.endsWith("/포트폴리오 (최종).PDF"));
        PortfolioKey.requireOwner(17L, key);
        assertThrows(InvalidFileException.class, () -> PortfolioKey.requireOwner(18L, key));
        assertThrows(InvalidFileException.class, () -> PortfolioKey.requireOwner(17L, key.replace("uploads/17/", "uploads/")));
        assertThrows(InvalidFileException.class, () -> PortfolioKey.requireOwner(17L, key + "/second.pdf"));
        PortfolioKey.requireOwner(17L, uploads.presign(17L, "자료.TAR.GZ", "application/gzip", null).fileKey());
        PortfolioKey.requireOwner(17L, null);
    }

    @Test
    void rejectsInvalidSizesNamesAndMediaTypesBeforeSigning() {
        assertThrows(InvalidFileException.class, () -> uploads.presign(17L, "문서.pdf", "image/png", 1L));
        assertThrows(InvalidFileException.class, () -> uploads.presign(17L, "문서.pdf", "application/pdf", 0L));
        assertThrows(InvalidFileException.class, () -> uploads.presign(17L, "문서.pdf", "application/pdf", 1025L));
        for (var name : List.of(" 문서.pdf", "문서.pdf ", "문서..pdf", "하위/문서.pdf", "파일%.pdf",
                "문서.txt", "a".repeat(147) + ".pdf")) {
            assertThrows(InvalidFileException.class, () -> uploads.presign(17L, name, "application/pdf", 1L));
        }
    }

    @Test
    void declaredLengthAndContentTypeAreSignedWithoutAnExternalRequest() {
        var credentials = AwsBasicCredentials.create(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        try (var signer = S3Presigner.builder().region(Region.AP_NORTHEAST_2)
                .endpointOverride(URI.create("http://127.0.0.1"))
                .credentialsProvider(StaticCredentialsProvider.create(credentials)).build()) {
            var storage = new S3FileStorageAdapter(signer, "test-bucket", 60);
            var service = new UploadService(storage, 1024, EXTENSIONS);
            var result = service.presign(17L, "파일.pdf", "application/pdf", 512L);
            var query = URI.create(result.uploadUrl()).getQuery();
            assertTrue(query.contains("X-Amz-SignedHeaders=content-length;content-type;host"));
            assertFalse(URI.create(service.presign(17L, "파일.pdf", "application/pdf", null).uploadUrl())
                    .getQuery().contains("content-length"));
        }
    }
}
