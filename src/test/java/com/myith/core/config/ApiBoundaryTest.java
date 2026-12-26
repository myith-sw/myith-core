package com.myith.core.config;

import com.myith.core.adapter.in.sse.SseRegistry;
import com.myith.core.adapter.in.web.SseController;
import com.myith.core.application.auth.JwtProvider;
import com.myith.core.application.port.RoadmapRepository;
import com.myith.core.application.roadmap.RoadmapQueryService;
import com.myith.core.common.GlobalExceptionHandler;
import com.myith.core.common.JsonBodyLimit;
import com.myith.core.common.TraceIdFilter;
import com.myith.core.domain.roadmap.Roadmap;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ApiBoundaryTest {
    @Test
    void onlyOwnerCanSubscribeToExistingRoadmap() {
        var registry = mock(SseRegistry.class);
        var roadmaps = mock(RoadmapRepository.class);
        var roadmap = mock(Roadmap.class);
        when(roadmap.getId()).thenReturn(7L);
        when(roadmap.getUserId()).thenReturn(2L);
        when(roadmaps.findById(7L)).thenReturn(Optional.of(roadmap));
        var controller = new SseController(registry, roadmaps);
        assertThrows(RoadmapQueryService.RoadmapNotFoundException.class, () -> controller.progress(2L, "rmp_8"));
        assertThrows(RoadmapQueryService.RoadmapAccessDeniedException.class, () -> controller.progress(1L, "rmp_7"));
        assertThrows(IllegalArgumentException.class, () -> controller.progress(2L, "qst_7"));
        verifyNoInteractions(registry);
        controller.progress(2L, "rmp_7");
        verify(registry).register(7L);
    }

    @Test
    void tokensMatchExactlyOnePurpose() {
        var jwt = new JwtProvider(UUID.randomUUID().toString(), 60000, 120000);
        String token = jwt.createAccessToken(11L);
        assertEquals(11L, jwt.verifyUser(token, "access").orElseThrow());
        assertTrue(jwt.verifyUser(token, "refresh").isEmpty());
        assertTrue(jwt.verifyUser(jwt.createRefreshToken(11L), "access").isEmpty());
        assertTrue(jwt.verifyUser(null, "access").isEmpty());
    }

    @Test
    void onlyListedBrowserOriginsAreAllowed() {
        var source = new CorsConfig().corsConfigurationSource(List.of("http://localhost:5173"));
        var config = source.getCorsConfiguration(new MockHttpServletRequest("GET", "/api/roadmaps"));
        assertNotNull(config);
        assertNotNull(config.checkOrigin("http://localhost:5173"));
        assertNull(config.checkOrigin("https://preview.example.test"));
        assertThrows(IllegalArgumentException.class, () -> new CorsConfig().corsConfigurationSource(List.of("*")));
    }

    @Test
    void traceIdsAreBoundedAndClearedAfterTheRequest() throws Exception {
        for (String input : List.of("req-test_1", "unexpected value", "a".repeat(65))) {
            var request = new MockHttpServletRequest();
            request.addHeader("X-Trace-Id", input);
            var response = new MockHttpServletResponse();
            new TraceIdFilter().doFilter(request, response, (req, res) ->
                    assertEquals(response.getHeader("X-Trace-Id"), MDC.get("traceId")));
            if (input.equals("req-test_1")) {
                assertEquals(input, response.getHeader("X-Trace-Id"));
            } else {
                assertDoesNotThrow(() -> UUID.fromString(response.getHeader("X-Trace-Id")));
            }
            assertNull(MDC.get("traceId"));
        }
    }

    @RestController
    static class TestBody {
        @PostMapping("/test")
        void accept(@RequestBody Map<String, String> body) {}
    }

    @Test
    void bodySizeAndInvalidJsonHaveSeparateResponses() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new TestBody())
                .setControllerAdvice(new GlobalExceptionHandler(), new JsonBodyLimit()).build();
        mvc.perform(post("/test").contentType("application/json").content("{}")).andExpect(status().isOk());
        mvc.perform(post("/test").contentType("application/json").content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        mvc.perform(post("/test").contentType("application/json").content(" ".repeat(1024 * 1024 + 1)))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.error.code").value("PAYLOAD_TOO_LARGE"));
    }
}
