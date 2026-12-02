package com.gametrust.backend.dto.platform;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class PlatformRequests {

    private PlatformRequests() {
    }

    public record MatchmakingRequest(
            @NotBlank String gameId,
            @NotBlank String primaryRole,
            @NotBlank String rank,
            @NotBlank String region,
            @NotEmpty List<String> neededRoles,
            boolean micRequired) {
    }

    public record TournamentRegistrationRequest(
            @NotBlank String teamName,
            @NotBlank String captainDiscord) {
    }

    public record CreatePostRequest(
            @NotBlank @Size(max = 2000) String content,
            @Size(max = 32) String tag,
            @Size(max = 64) String game) {
    }

    public record CreateCommentRequest(
            @NotBlank @Size(max = 1000) String content) {
    }

    public record CreateReviewRequest(
            @NotBlank String user,
            int stars,
            @NotBlank String quote,
            String badge) {
    }

    public record CreateReportRequest(
            @NotBlank String user,
            @NotBlank String type,
            String reason,
            @Size(max = 32) String targetType) {
        public CreateReportRequest(String user, String type, String reason) {
            this(user, type, reason, "PLAYER");
        }
    }

    public record UpdateSquadProfileRequest(
            String game,
            String rank,
            List<String> roles,
            String region,
            Boolean micAvailable,
            @Size(max = 160, message = "Lời giới thiệu không được vượt quá 160 ký tự") String bio,
            Boolean lookingForSquad,
            List<String> secondaryGames) {
    }

    public record CreateFeedbackRequest(
            @NotBlank(message = "Vui lòng chọn phân loại góp ý") @Size(max = 32) String category,
            @NotBlank(message = "Vui lòng nhập tiêu đề") @Size(min = 3, max = 140, message = "Tiêu đề từ 3 đến 140 ký tự") String title,
            @NotBlank(message = "Vui lòng nhập nội dung chi tiết") @Size(min = 10, max = 2000, message = "Nội dung từ 10 đến 2000 ký tự") String description,
            @Size(max = 200) String pageUrl) {
    }
}
