package com.gametrust.backend.service;

import com.gametrust.backend.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ContentModerationServiceTest {

    @Mock
    private MongoTemplate mongoTemplate;

    @Test
    void allowCleanGamingSentencesWithoutFalsePositives() {
        ContentModerationService moderation = new ContentModerationService(mongoTemplate);

        assertFalse(moderation.inspect("Còn chờ bạn vào phòng đánh hạng Valorant Kim Cương nhé!").flagged());
        assertFalse(moderation.inspect("Pick assassin mid class với skill cấm chọn hợp lý").flagged());
        assertFalse(moderation.inspect("Nạp lâu quá thì chờ chút rồi nhắn DM cho đội trưởng").flagged());
        assertFalse(moderation.inspect("Buổi tối nay anh em vào phòng chill không toxic").flagged());

        moderation.enforceCleanContent("Tìm đồng đội Valorant rank Bạch Kim có mic", "playerA", "POST", "Bảng tin");
        verifyNoInteractions(mongoTemplate);
    }

    @Test
    void blocksVietnameseAndEnglishProfanityAndLogsAutoModerationReport() {
        ContentModerationService moderation = new ContentModerationService(mongoTemplate);

        BadRequestException vnEx = assertThrows(BadRequestException.class,
                () -> moderation.enforceCleanContent("Địt mẹ chơi kiểu gì vkl thế", "toxicOne", "CHAT_MESSAGE", "Chat phòng Voice"));
        assertTrue(vnEx.getMessage().contains("từ ngữ không phù hợp"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(mongoTemplate).insert(captor.capture(), eq("reputation_reports"));

        Map<String, Object> saved = captor.getValue();
        assertEquals("PROFANITY", saved.get("type"));
        assertEquals("CHAT_MESSAGE", saved.get("targetType"));
        assertEquals("TOXICONE", saved.get("user"));
        assertEquals("PENDING", saved.get("status"));
        assertEquals("AUTO_MODERATION", saved.get("source"));
        assertEquals("AUTO_MOD_BOT", saved.get("reporter"));
        assertTrue(String.valueOf(saved.get("id")).startsWith("#AUTO_"));
    }

    @Test
    void flagsScamSpamAndEnglishSlurs() {
        ContentModerationService moderation = new ContentModerationService();

        ContentModerationService.ModerationResult enResult = moderation.inspect("Stop feeding you motherfucker!");
        assertTrue(enResult.flagged());
        assertEquals("PROFANITY", enResult.category());

        ContentModerationService.ModerationResult scamResult = moderation.inspect("Ai cần bán hack kim cương inbox ngay");
        assertTrue(scamResult.flagged());
        assertEquals("SCAM_SPAM", scamResult.category());
    }
}
