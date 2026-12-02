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
    void purgesLegacyMockCollectionsAndReturnsTotalDeletedCount() {
        when(mongoTemplate.remove(any(Query.class), any(String.class))).thenAnswer(invocation -> {
            String collection = invocation.getArgument(1, String.class);
            return switch (collection) {
                case "player_profiles" -> com.mongodb.client.result.DeleteResult.acknowledged(6);
                case "social_posts" -> com.mongodb.client.result.DeleteResult.acknowledged(4);
                case "clans" -> com.mongodb.client.result.DeleteResult.acknowledged(8);
                case "reputation_metrics" -> com.mongodb.client.result.DeleteResult.acknowledged(1);
                default -> com.mongodb.client.result.DeleteResult.acknowledged(0);
            };
        });

        long removed = runner.purgeLegacyMockData();
        assertEquals(19L, removed);

        verify(mongoTemplate).remove(any(Query.class), eq("player_profiles"));
        verify(mongoTemplate).remove(any(Query.class), eq("social_posts"));
        verify(mongoTemplate).remove(any(Query.class), eq("online_players"));
        verify(mongoTemplate).remove(any(Query.class), eq("trending_tags"));
        verify(mongoTemplate).remove(any(Query.class), eq("reputation_reports"));
        verify(mongoTemplate).remove(any(Query.class), eq("reputation_reviews"));
        verify(mongoTemplate).remove(any(Query.class), eq("top_rep_players"));
        verify(mongoTemplate).remove(any(Query.class), eq("tournaments"));
        verify(mongoTemplate).remove(any(Query.class), eq("tournament_brackets"));
        verify(mongoTemplate).remove(any(Query.class), eq("clans"));
        verify(mongoTemplate).remove(any(Query.class), eq("reputation_metrics"));
    }

    @Test
    void ensuresUniqueTournamentRegistrationCompoundIndex() {
        var indexOps = org.mockito.Mockito.mock(org.springframework.data.mongodb.core.index.IndexOperations.class);
        when(mongoTemplate.indexOps("tournament_registrations")).thenReturn(indexOps);

        runner.ensureTournamentRegistrationIndex();

        ArgumentCaptor<org.springframework.data.mongodb.core.index.Index> indexCaptor =
                ArgumentCaptor.forClass(org.springframework.data.mongodb.core.index.Index.class);
        verify(indexOps).ensureIndex(indexCaptor.capture());
        Document keys = indexCaptor.getValue().getIndexKeys();
        assertEquals(1, keys.get("tournamentId"));
        assertEquals(1, keys.get("registeredBy"));
        assertEquals(true, indexCaptor.getValue().getIndexOptions().get("unique"));
    }
}
