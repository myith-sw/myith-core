package com.myith.core.application.upload;

import com.myith.core.application.upload.UploadService.InvalidFileException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Core와 Worker가 함께 사용하는 포트폴리오 경로 규칙. */
public final class PortfolioKey {
    private static final Pattern BASENAME = Pattern.compile("[A-Za-z0-9가-힣ㄱ-ㅎㅏ-ㅣ _().-]{1,150}");
    private static final Map<String, Set<String>> MIME = Map.of(
            "pdf", Set.of("application/pdf"),
            "png", Set.of("image/png"),
            "jpg", Set.of("image/jpeg"),
            "jpeg", Set.of("image/jpeg"),
            "zip", Set.of("application/zip", "application/x-zip-compressed"),
            "tar.gz", Set.of("application/gzip", "application/x-gzip"));

    private PortfolioKey() {}

    public static String issue(Long userId, String name, String contentType, Set<String> allowed) {
        String extension = extension(name);
        if (userId == null || userId <= 0 || !allowed.contains(extension)
                || contentType == null || !MIME.get(extension).contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new InvalidFileException("파일 이름과 형식을 확인해 주세요.");
        }
        return "uploads/" + userId + "/" + UUID.randomUUID() + "/" + name;
    }

    public static void requireOwner(Long userId, String key) {
        if (key == null || key.isBlank()) return;
        String[] parts = key.split("/", 4);
        if (userId == null || userId <= 0 || parts.length != 4 || !"uploads".equals(parts[0])
                || !userId.toString().equals(parts[1]) || !canonicalId(parts[2])) {
            throw new InvalidFileException("현재 계정으로 파일을 다시 업로드해 주세요.");
        }
        extension(parts[3]);
    }

    private static boolean canonicalId(String text) {
        if (text.length() != 36) return false;
        try {
            UUID id = UUID.fromString(text);
            return id.version() == 4 && id.variant() == 2 && id.toString().equals(text);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static String extension(String name) {
        if (name == null || !BASENAME.matcher(name).matches() || !name.equals(name.strip()) || name.contains("..")) {
            throw new InvalidFileException("경로를 제외한 150자 이하의 파일 이름이 필요합니다.");
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return MIME.keySet().stream().filter(ext -> lower.length() > ext.length() + 1 && lower.endsWith("." + ext))
                .findFirst().orElseThrow(() -> new InvalidFileException("허용되지 않는 파일 형식입니다."));
    }
}
