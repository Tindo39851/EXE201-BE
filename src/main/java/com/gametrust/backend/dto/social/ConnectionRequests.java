package com.gametrust.backend.dto.social;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class ConnectionRequests {

    private ConnectionRequests() {
    }

    public record RespondFriendRequest(
            @NotBlank(message = "Hành động là bắt buộc")
            @Pattern(regexp = "(?i)ACCEPT|DECLINE", message = "Hành động phải là ACCEPT hoặc DECLINE")
            String action
    ) {
    }

    public record SendDirectMessageRequest(
            @NotBlank(message = "Tin nhắn không được để trống")
            @Size(max = 2000, message = "Tin nhắn không được vượt quá 2000 ký tự")
            String content
    ) {
    }
}
