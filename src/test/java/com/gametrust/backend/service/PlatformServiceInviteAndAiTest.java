package com.gametrust.backend.service;

import com.gametrust.backend.config.OpenAiProperties;
import com.gametrust.backend.exception.BadRequestException;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlatformServiceInviteAndAiTest {

    @Mock
    private MongoTemplate mongoTemplate;
    @Mock
    private SocialFeedEventService socialFeedEvents;

    private PlatformService service;

    @BeforeEach
    void setUp() {
        OpenAiProperties openAiProperties = new OpenAiProperties();
        service = new PlatformService(mongoTemplate, openAiProperties, RestClient.builder(), socialFeedEvents);
    }

    @Test
    void invitePlayerRejectsSelfInvite() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(new Document("id", "p_1").append("username", "TinPro"));

        assertThrows(BadRequestException.class,
                () -> service.invitePlayer("p_1", "room-1", "TinPro"));
    }

    @Test
    void respondToInviteRejectsInviterAcceptingOwnInvite() {
        Document invite = new Document()
                .append("id", "inv_1")
                .append("playerId", "p3")
                .append("recipientUsername", "Receiver")
                .append("invitedBy", "Sender")
                .append("roomId", "room-1")
                .append("status", "PENDING");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_invites")))
                .thenReturn(invite);

        assertThrows(BadRequestException.class,
                () -> service.respondToInvite("inv_1", true, "Sender"));
    }

    @Test
    void respondToInviteAllowsInviterToCancelPendingInvite() {
        Document invite = new Document()
                .append("id", "inv_2")
                .append("playerId", "p3")
                .append("recipientUsername", "Receiver")
                .append("invitedBy", "Sender")
                .append("roomId", "room-1")
                .append("status", "PENDING");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_invites")))
                .thenReturn(invite);

        Map<String, Object> res = service.respondToInvite("inv_2", false, "Sender");
        assertEquals("CANCELLED", res.get("status"));
    }

    @Test
    void respondToInviteAllowsRecipientToAcceptAndRejectsDuplicateResponse() {
        Document pendingInvite = new Document()
                .append("id", "inv_3")
                .append("recipientUsername", "Receiver")
                .append("invitedBy", "Sender")
                .append("roomId", "room-1")
                .append("status", "PENDING");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_invites")))
                .thenReturn(pendingInvite);

        Map<String, Object> accepted = service.respondToInvite("inv_3", true, "Receiver");
        assertEquals("ACCEPTED", accepted.get("status"));

        Document alreadyResolved = new Document(pendingInvite).append("status", "ACCEPTED");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_invites")))
                .thenReturn(alreadyResolved);

        assertThrows(BadRequestException.class,
                () -> service.respondToInvite("inv_3", true, "Receiver"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getAiRoomRecommendationsReturnsRealMetadataWithoutFabricatedPercentages() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("username", "VipUser").append("isPremium", true));

        Document realRoom = new Document()
                .append("id", "valorant_voice_1")
                .append("name", "Valorant · Đấu Hạng 5v5")
                .append("gameId", "valorant")
                .append("type", "VOICE")
                .append("locked", false)
                .append("capacity", 5)
                .append("rankRequirement", "Kim Cương")
                .append("playMode", "Leo Rank")
                .append("ownerUsername", "admin")
                .append("isDefault", true);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(realRoom));
        when(mongoTemplate.count(any(Query.class), eq("voice_room_members"))).thenReturn(0L);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        Map<String, Object> res = service.getAiRoomRecommendations("VipUser", "Valorant", "");
        assertEquals(true, res.get("unlocked"));
        List<Map<String, Object>> recs = (List<Map<String, Object>>) res.get("recommendations");
        assertEquals(1, recs.size());

        Map<String, Object> rec = recs.get(0);
        assertEquals("Kim Cương", rec.get("rankTarget"));
        assertEquals("Leo Rank", rec.get("playMode"));
        assertEquals("0/5", rec.get("slotsAvailable"));
        assertEquals(true, rec.get("isDefaultRoom"));
        assertEquals(false, rec.get("hasVerifiedHistory"));
        assertNull(rec.get("ownerRepScore"));
        assertFalse(rec.containsKey("fairPlayScore"));
        assertFalse(rec.containsKey("completionRate"));
        assertFalse(rec.containsKey("retentionScore"));
        assertTrue(String.valueOf(rec.get("aiReason")).contains("Chưa có lịch sử đánh giá"));
    }
}
