package com.gametrust.backend.config;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultVoiceRoomNormalizationRunnerTest {

    @Mock
    private MongoTemplate mongoTemplate;

    private DefaultVoiceRoomNormalizationRunner runner;

    @BeforeEach
    void setUp() {
        runner = new DefaultVoiceRoomNormalizationRunner(mongoTemplate);
    }

    @Test
    void normalizesLegacyDefaultRoomsAndSkipsCustomRooms() {
        Document legacyValorant1 = new Document()
                .append("id", "valorant_voice_1")
                .append("gameId", "valorant")
                .append("name", "Squad Room 1")
                .append("slug", "squad-room-1")
                .append("type", "VOICE")
                .append("isDefault", true)
                .append("rankRequirement", "All Ranks")
                .append("playMode", "Casual")
                .append("livekitRoomName", "voice_valorant_voice_1");

        Document legacyFreeFire2 = new Document()
                .append("id", "free-fire_voice_2")
                .append("gameId", "free-fire")
                .append("name", "Squad Room 2")
                .append("slug", "squad-room-2")
                .append("type", "VOICE")
                .append("isDefault", true)
                .append("rankRequirement", "All Ranks")
                .append("playMode", "Casual")
                .append("livekitRoomName", "voice_free-fire_voice_2");

        Document customRoomNamedSquadRoom1 = new Document()
                .append("id", "room_custom123")
                .append("gameId", "valorant")
                .append("name", "Squad Room 1")
                .append("slug", "my-custom-room")
                .append("type", "VOICE")
                .append("isDefault", false)
                .append("rankRequirement", "Kim Cương")
                .append("playMode", "Tryhard")
                .append("livekitRoomName", "voice_custom123");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(legacyValorant1, legacyFreeFire2, customRoomNamedSquadRoom1));

        int updated = runner.normalizeDefaultVoiceRooms();

        assertEquals(2, updated);

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2))
                .updateFirst(any(Query.class), updateCaptor.capture(), eq("community_channels"));

        List<Update> updates = updateCaptor.getAllValues();
        Document set1 = updates.get(0).getUpdateObject().get("$set", Document.class);
        assertEquals("Valorant · Đấu Hạng 5v5", set1.getString("name"));
        assertEquals("Tất cả rank", set1.getString("rankRequirement"));
        assertEquals("Leo Rank", set1.getString("playMode"));
        assertEquals(List.of("Tryhard", "Có mic", "Không toxic"), set1.get("personalityTags"));
        assertEquals("Phòng đấu hạng 5v5 tập trung gọi bài, giao tiếp mic rõ ràng, chơi nghiêm túc.", set1.getString("description"));

        Document set2 = updates.get(1).getUpdateObject().get("$set", Document.class);
        assertEquals("Free Fire · Sinh Tồn Săn Booyah", set2.getString("name"));
        assertEquals("Tất cả rank", set2.getString("rankRequirement"));
        assertEquals("Sinh Tồn (BR)", set2.getString("playMode"));
        assertEquals(List.of("Vui vẻ", "Có mic", "Chill"), set2.get("personalityTags"));
        assertEquals("Phòng Sinh Tồn săn Booyah vui vẻ, di chuyển cùng squad và hỗ trợ đồng đội.", set2.getString("description"));
    }

    @Test
    void repairsCorruptedSampleBotAndUnsupportedGamesWithoutTouchingCleanBots() {
        Document corruptedAxiom = new Document()
                .append("id", "p1")
                .append("username", "AXIOM_V")
                .append("game", "Valorant")
                .append("rank", "Chưa xếp hạng")
                .append("description", "<img src=x onerror=alert(1)>");

        Document legacyCs2 = new Document()
                .append("id", "p2")
                .append("username", "NULLSHIFT")
                .append("game", "CS2")
                .append("rank", "Global Elite")
                .append("description", "3k+ hours GE");

        Document cleanBot = new Document()
                .append("id", "p3")
                .append("username", "CR4WLER")
                .append("game", "League of Legends")
                .append("rank", "Thách Đấu")
                .append("description", "Clean description");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(List.of(corruptedAxiom, legacyCs2, cleanBot));

        int repaired = runner.normalizeLegacySamplePlayerProfiles();
        assertEquals(2, repaired);

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2))
                .updateFirst(any(Query.class), updateCaptor.capture(), eq("player_profiles"));

        Document set1 = updateCaptor.getAllValues().get(0).getUpdateObject().get("$set", Document.class);
        assertEquals("Valorant", set1.getString("game"));
        assertEquals("Tỏa Sáng", set1.getString("rank"));
        assertEquals(false, set1.getBoolean("isRealUser"));

        Document set2 = updateCaptor.getAllValues().get(1).getUpdateObject().get("$set", Document.class);
        assertEquals("Liên Quân", set2.getString("game"));
    }
}
