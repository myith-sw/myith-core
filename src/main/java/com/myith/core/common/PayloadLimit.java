package com.myith.core.common;

import java.nio.charset.StandardCharsets;

public final class PayloadLimit {
    public static final int MAX_BYTES = 1024 * 1024;

    private PayloadLimit() {}

    public static byte[] encode(String json) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new BodyTooLargeException();
        return bytes;
    }

    public static class BodyTooLargeException extends RuntimeException {}
}
