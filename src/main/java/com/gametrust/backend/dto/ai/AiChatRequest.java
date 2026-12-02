package com.gametrust.backend.dto.ai;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public record AiChatRequest(
        @NotEmpty(message = "At least one message is required")
        @Size(max = 20, message = "A chat request can contain at most 20 messages")
        List<@Valid Message> messages,

        @Valid
        Preferences preferences
) {
    public static final int MAX_ATTACHED_IMAGES = 2;
    public static final int MAX_SINGLE_IMAGE_CHARS = 750_000;
    public static final int MAX_TOTAL_IMAGE_CHARS = 1_500_000;

    public AiChatRequest(List<Message> messages) {
        this(messages, null);
    }

    @JsonIgnore
    @AssertTrue(message = "At most 2 attached images are allowed per request")
    public boolean isWithinImageCountLimit() {
        if (messages == null) {
            return true;
        }
        int imageCount = 0;
        for (Message message : messages) {
            if (message != null && message.imageDataUrl() != null && !message.imageDataUrl().isBlank()) {
                imageCount++;
                if (imageCount > MAX_ATTACHED_IMAGES) {
                    return false;
                }
            }
        }
        return true;
    }

    @JsonIgnore
    @AssertTrue(message = "Total attached image payload exceeds 1,500,000 characters")
    public boolean isWithinTotalImageSizeLimit() {
        if (messages == null) {
            return true;
        }
        long totalChars = 0L;
        for (Message message : messages) {
            if (message != null && message.imageDataUrl() != null && !message.imageDataUrl().isBlank()) {
                totalChars += message.imageDataUrl().length();
                if (totalChars > MAX_TOTAL_IMAGE_CHARS) {
                    return false;
                }
            }
        }
        return true;
    }

    public record Message(
            @NotBlank(message = "Message role is required")
            @Pattern(regexp = "user|assistant", message = "Message role must be user or assistant")
            String role,

            @NotBlank(message = "Message content is required")
            @Size(max = 4000, message = "Each message can contain at most 4000 characters")
            String content,

            @Size(max = MAX_SINGLE_IMAGE_CHARS, message = "Attached image is too large")
            String imageDataUrl
    ) {
        public Message(String role, String content) {
            this(role, content, null);
        }

        @JsonIgnore
        @AssertTrue(message = "Only PNG, JPG, or WEBP images are supported")
        public boolean isImageDataUrlFormatValid() {
            if (imageDataUrl == null) {
                return true;
            }
            if (imageDataUrl.length() > MAX_SINGLE_IMAGE_CHARS) {
                // Skip scanning oversized strings; @Size reports the size violation.
                return true;
            }
            int base64Start = extractValidImagePrefixLength(imageDataUrl);
            if (base64Start < 0 || base64Start >= imageDataUrl.length()) {
                return false;
            }
            for (int i = base64Start; i < imageDataUrl.length(); i++) {
                char c = imageDataUrl.charAt(i);
                boolean validBase64Char = (c >= 'A' && c <= 'Z')
                        || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9')
                        || c == '+' || c == '/' || c == '=';
                if (!validBase64Char) {
                    return false;
                }
            }
            return true;
        }

        private static int extractValidImagePrefixLength(String value) {
            if (value.startsWith("data:image/png;base64,")) {
                return "data:image/png;base64,".length();
            }
            if (value.startsWith("data:image/jpeg;base64,")) {
                return "data:image/jpeg;base64,".length();
            }
            if (value.startsWith("data:image/jpg;base64,")) {
                return "data:image/jpg;base64,".length();
            }
            if (value.startsWith("data:image/webp;base64,")) {
                return "data:image/webp;base64,".length();
            }
            return -1;
        }
    }

    public record Preferences(
            @Size(max = 400, message = "Custom system prompt can contain at most 400 characters")
            String customSystemPrompt,

            @Pattern(regexp = "short|balanced|detailed", message = "Response length must be short, balanced, or detailed")
            String responseLength,

            @Pattern(regexp = "friendly|strict_coach|concise_tactical|casual_fun", message = "Invalid tone")
            String tone,

            Boolean allowProfileRead,
            Boolean allowVoiceRoomsRead,
            Boolean allowTournamentsRead,
            Boolean allowWebSearch
    ) {
        public boolean canReadProfile() {
            return allowProfileRead == null || allowProfileRead;
        }

        public boolean canReadVoiceRooms() {
            return allowVoiceRoomsRead == null || allowVoiceRoomsRead;
        }

        public boolean canReadTournaments() {
            return allowTournamentsRead == null || allowTournamentsRead;
        }

        public boolean canSearchWeb() {
            return allowWebSearch == null || allowWebSearch;
        }
    }
}
