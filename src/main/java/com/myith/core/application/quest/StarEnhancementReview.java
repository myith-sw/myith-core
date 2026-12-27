package com.myith.core.application.quest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myith.core.application.port.AiEnhancementResultStore;
import com.myith.core.application.quest.QuestDetailService.StarDto;
import com.myith.core.domain.star.StarRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;

/** 검토한 저장본과 입력을 같은 요청에 묶는다. 원문이나 버전별 사본을 추가로 저장하지 않는다. */
@Component
public class StarEnhancementReview {
    private final AiEnhancementResultStore results;
    private final ObjectMapper mapper;
    private final SecretKeySpec reviewKey;

    public StarEnhancementReview(AiEnhancementResultStore results, ObjectMapper mapper,
                                 @Value("${jwt.secret}") String secret) {
        this.results = results;
        this.mapper = mapper;
        // 인증 토큰과 용도를 분리한 키. 여러 Core 인스턴스에서 같은 값으로 검증한다.
        var root = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        reviewKey = new SecretKeySpec(mac(root, "myith/star-review/v1".getBytes(StandardCharsets.UTF_8)), "HmacSHA256");
    }

    String savedVersion(Long userId, Long questId, StarRecord saved) {
        if (saved == null) return sign("empty", userId, questId);
        if (!userId.equals(saved.getUserId())) throw new QuestManageService.QuestNotFoundException(questId);
        return sign("saved", userId, questId, saved.getId(), saved.getUpdatedAt().toString(),
                saved.getSituation(), saved.getTask(), saved.getAction(), saved.getResult());
    }

    String baseVersion(String savedVersion, UUID id, StarDto input) {
        // Worker 요청과 동일하게 입력하지 않은 칸은 빈 문자열로 맞춘다.
        return sign("input", savedVersion, id.toString(), text(input.situation()), text(input.task()),
                text(input.action()), text(input.result()));
    }

    void checkVersion(String expected, String actual) {
        if (expected == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8))) {
            throw new Conflict("STAR_CHANGED", "저장본이나 입력이 달라졌습니다. 현재 작성을 보관하고 다시 비교해 주세요.");
        }
    }

    void verifyProposal(UUID id, Long userId, Long questId, Long roadmapId, StarDto reviewed) {
        String json = results.find(id.toString()).orElseThrow(StarEnhancementReview::unavailable);
        try {
            JsonNode result = mapper.readTree(json);
            if (result == null || !result.isObject()) throw unavailable();
            JsonNode star = result.path("enhancedStar");
            // 조회용 호환 응답과 달리 저장은 식별자가 모두 확인되는 완료본만 허용한다.
            if (!"COMPLETED".equals(result.path("status").textValue())
                    || !id.toString().equals(result.path("requestId").textValue())
                    || !userId.toString().equals(result.path("userId").asText())
                    || !questId.toString().equals(result.path("questId").asText())
                    || !roadmapId.toString().equals(result.path("roadmapId").asText())
                    || !star.isObject()) throw unavailable();
            boolean hasContent = false;
            var proposal = new StarDto(star.path("situation").textValue(), star.path("task").textValue(),
                    star.path("action").textValue(), star.path("result").textValue());
            if (!proposal.equals(reviewed)) throw unavailable();
            for (String value : new String[]{proposal.situation(), proposal.task(), proposal.action(), proposal.result()}) {
                if (value == null || value.length() > 2000) throw unavailable();
                hasContent |= !value.isBlank();
            }
            if (!hasContent) throw unavailable();
        } catch (JsonProcessingException e) {
            throw unavailable();
        }
    }

    private String sign(Object... fields) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac(reviewKey, mapper.writeValueAsBytes(fields)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("STAR 버전을 만들 수 없습니다.", e);
        }
    }

    private static byte[] mac(SecretKeySpec key, byte[] input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("STAR 버전을 확인할 수 없습니다.", e);
        }
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static Conflict unavailable() {
        return new Conflict("PROPOSAL_UNAVAILABLE", "적용할 수 있는 제안을 다시 확인해 주세요.");
    }

    public static class Conflict extends RuntimeException {
        public final String code;

        private Conflict(String code, String message) {
            super(message);
            this.code = code;
        }
    }
}
