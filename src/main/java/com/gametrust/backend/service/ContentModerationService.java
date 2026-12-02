package com.gametrust.backend.service;

import com.gametrust.backend.exception.BadRequestException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ContentModerationService {

    private static final List<String> PROFANITY_TERMS = List.of(
            "dit me", "dit con me", "du ma", "du me", "dmm", "dcm", "dcmm",
            "deo me", "vcl", "vkl", "con cac", "oc cho", "suc vat",
            "thang cho", "ngu nhu cho", "mat day", "do khon nan", "cho chet",
            "fuck", "fucking", "motherfucker", "shit", "bitch", "bastard",
            "cunt", "faggot", "nigger", "retard", "kill yourself", "dickhead", "asshole"
    );

    private static final List<String> SCAM_SPAM_TERMS = List.of(
            "ban hack", "ban tool", "tool hack", "hack kim cuong",
            "free nitro scam", "cheat engine download"
    );

    private static final Set<String> ALLOWED_TARGET_TYPES = Set.of(
            "PLAYER", "VOICE_ROOM", "CLAN", "POST", "CHAT_MESSAGE"
    );

    private final MongoTemplate mongoTemplate;

    public ContentModerationService() {
        this.mongoTemplate = null;
    }

    @Autowired
    public ContentModerationService(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    public ModerationResult inspect(String text) {
        String normalized = normalizeForModeration(text);
        if (normalized.isEmpty()) {
            return new ModerationResult(false, null, List.of());
        }
        String padded = " " + normalized + " ";

        List<String> matched = new ArrayList<>();
        String category = null;

        for (String term : PROFANITY_TERMS) {
            if (padded.contains(" " + term + " ")) {
                matched.add(term);
                category = "PROFANITY";
            }
        }
        for (String term : SCAM_SPAM_TERMS) {
            if (padded.contains(" " + term + " ")) {
                matched.add(term);
                if (category == null) {
                    category = "SCAM_SPAM";
                }
            }
        }

        return new ModerationResult(!matched.isEmpty(), category, matched);
    }

    public void enforceCleanContent(String text, String username, String targetType, String contextLabel) {
        ModerationResult result = inspect(text);
        if (!result.flagged()) {
            return;
        }

        if (mongoTemplate != null) {
            String normalizedTarget = normalizeTargetType(targetType);
            String actor = (username != null && !username.isBlank()) ? username.trim().toUpperCase() : "UNKNOWN";
            String label = (contextLabel != null && !contextLabel.isBlank()) ? contextLabel.trim() : "Cộng đồng";
            String reason = "[Tự động chặn - " + label + "] Phát hiện " + result.matchedTerms().size()
                    + " từ ngữ vi phạm. Trích đoạn: " + maskSnippet(text);

            Map<String, Object> autoReport = new LinkedHashMap<>();
            autoReport.put("id", "#AUTO_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase());
            autoReport.put("type", result.category());
            autoReport.put("targetType", normalizedTarget);
            autoReport.put("user", actor);
            autoReport.put("reason", reason);
            autoReport.put("status", "PENDING");
            autoReport.put("source", "AUTO_MODERATION");
            autoReport.put("badgeColor", "red");
            autoReport.put("reporter", "AUTO_MOD_BOT");
            autoReport.put("createdAt", Instant.now());
            mongoTemplate.insert(autoReport, "reputation_reports");
        }

        throw new BadRequestException(
                "Nội dung chứa từ ngữ không phù hợp theo Quy tắc cộng đồng GameTrust và đã bị hệ thống tự động chặn. Vui lòng chỉnh sửa lại."
        );
    }

    static String normalizeForModeration(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String replaced = text.replace('đ', 'd').replace('Đ', 'd').toLowerCase(Locale.ROOT);
        String decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD);
        String stripped = decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return stripped.replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    static String normalizeTargetType(String targetType) {
        if (targetType == null || targetType.isBlank()) {
            return "PLAYER";
        }
        String upper = targetType.trim().toUpperCase(Locale.ROOT);
        return ALLOWED_TARGET_TYPES.contains(upper) ? upper : "PLAYER";
    }

    private String maskSnippet(String text) {
        String collapsed = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        if (collapsed.length() > 140) {
            collapsed = collapsed.substring(0, 137) + "...";
        }
        return collapsed;
    }

    public record ModerationResult(boolean flagged, String category, List<String> matchedTerms) {}
}
