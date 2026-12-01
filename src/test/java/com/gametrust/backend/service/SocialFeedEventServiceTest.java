package com.gametrust.backend.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SocialFeedEventServiceTest {

    private SocialFeedEventService service;

    @BeforeEach
    void setUp() {
        service = new SocialFeedEventService();
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    void publish_DeadEmitterThrowingRuntimeException_IsRemovedWithoutFailingCaller() throws Exception {
        SseEmitter brokenEmitter = mock(SseEmitter.class);
        SseEmitter healthyEmitter = mock(SseEmitter.class);

        doThrow(new RuntimeException("AsyncRequestNotUsableException: Broken pipe"))
                .when(brokenEmitter).send(any(SseEmitter.SseEventBuilder.class));
        doThrow(new IllegalStateException("Already completed"))
                .when(brokenEmitter).complete();

        service.registerClient("broken", brokenEmitter);
        service.registerClient("healthy", healthyEmitter);

        assertDoesNotThrow(() -> service.publish("POST_CREATED", "post_123"));
        assertEquals(1, service.activeClientCount());
        verify(healthyEmitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void sendHeartbeats_DeadEmitterThrowingRuntimeException_IsRemovedSafely() throws Exception {
        SseEmitter brokenEmitter = mock(SseEmitter.class);
        doThrow(new RuntimeException("ClientAbortException"))
                .when(brokenEmitter).send(any(SseEmitter.SseEventBuilder.class));

        service.registerClient("broken", brokenEmitter);

        assertDoesNotThrow(() -> service.sendHeartbeats());
        assertEquals(0, service.activeClientCount());
    }
}
