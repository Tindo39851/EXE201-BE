package com.gametrust.backend.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Broadcasts lightweight invalidation events to browsers viewing the public social feed. */
@Component
public class SocialFeedEventService {
    private static final Logger log = LoggerFactory.getLogger(SocialFeedEventService.class);
    private static final int MAX_CLIENTS = 200;
    private static final long EMITTER_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(10);

    private final Map<String, SseEmitter> clients = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "social-feed-sse-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    public SocialFeedEventService() {
        heartbeat.scheduleAtFixedRate(this::sendHeartbeats, 20, 20, TimeUnit.SECONDS);
    }

    public SseEmitter subscribe() {
        if (clients.size() >= MAX_CLIENTS) {
            String evictedKey = clients.keySet().stream().findFirst().orElse(null);
            if (evictedKey != null) {
                SseEmitter evicted = clients.remove(evictedKey);
                safeComplete(evicted);
            }
        }
        String clientId = UUID.randomUUID().toString();
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        registerClient(clientId, emitter);
        try {
            emitter.send(SseEmitter.event().name("ready").data(Map.of("connected", true)));
        } catch (Exception error) {
            removeDeadClient(clientId, emitter, error);
        }
        return emitter;
    }

    void registerClient(String clientId, SseEmitter emitter) {
        clients.put(clientId, emitter);
        emitter.onCompletion(() -> clients.remove(clientId, emitter));
        emitter.onTimeout(() -> clients.remove(clientId, emitter));
        emitter.onError(error -> clients.remove(clientId, emitter));
    }

    int activeClientCount() {
        return clients.size();
    }

    public void publish(String type, String postId) {
        if (type == null || postId == null) {
            return;
        }
        Map<String, String> event = Map.of("type", type, "postId", postId);
        clients.forEach((clientId, emitter) -> {
            try {
                emitter.send(SseEmitter.event().name("social-update").data(event));
            } catch (Exception error) {
                removeDeadClient(clientId, emitter, error);
            }
        });
    }

    void sendHeartbeats() {
        clients.forEach((clientId, emitter) -> {
            try {
                emitter.send(SseEmitter.event().comment("keepalive"));
            } catch (Exception error) {
                removeDeadClient(clientId, emitter, error);
            }
        });
    }

    private void removeDeadClient(String clientId, SseEmitter emitter, Exception error) {
        clients.remove(clientId, emitter);
        log.debug("[SocialFeedSSE] Removed disconnected client {}: {}", clientId, error.getMessage());
        safeComplete(emitter);
    }

    private void safeComplete(SseEmitter emitter) {
        if (emitter == null) {
            return;
        }
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Emitter is already completed or response is no longer usable.
        }
    }

    @PreDestroy
    void shutdown() {
        heartbeat.shutdownNow();
        clients.values().forEach(this::safeComplete);
        clients.clear();
    }
}
