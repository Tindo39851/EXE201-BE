package com.gametrust.backend.dto.ai;

import java.util.List;

public record AiChatResponse(
        String reply,
        String model,
        List<RoomRecommendation> recommendations,
        Integer remainingToday,
        Integer dailyLimit
) {
    public AiChatResponse(String reply, String model) {
        this(reply, model, List.of(), null, null);
    }

    public AiChatResponse(String reply, String model, List<RoomRecommendation> recommendations) {
        this(reply, model, recommendations, null, null);
    }

    public record RoomRecommendation(
            String id,
            String roomName,
            String gameId,
            String gameName,
            String rankRequirement,
            String playMode,
            int onlineCount,
            int capacity,
            int availableSlots,
            String joinUrl
    ) {}
}
