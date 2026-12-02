package com.gametrust.backend.dto.platform;

/**
 * Public-safe summary of a moderation report exposed on community reputation feeds.
 * Sensitive internal fields such as reporter identity, detailed reason, and admin resolution are omitted.
 */
public record PublicReportSummary(
        String id,
        String type,
        String targetType,
        String source,
        String user,
        String status,
        String badgeColor
) {
}
