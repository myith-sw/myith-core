package com.myith.core.application.port;

import java.util.UUID;

public interface ProcessedEventRepository {
    /** 호출자의 트랜잭션에서 선점한다. 첫 처리면 1, 이미 처리한 이벤트면 0이다. */
    int claim(UUID eventId);
}
