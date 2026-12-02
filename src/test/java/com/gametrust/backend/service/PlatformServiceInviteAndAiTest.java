package com.gametrust.backend.service;

import com.gametrust.backend.config.OpenAiProperties;
import com.gametrust.backend.dto.platform.PlatformRequests.MatchmakingRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.UpdateSquadProfileRequest;
import com.gametrust.backend.exception.BadRequestException;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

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
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        Map<String, Object> res = service.getAiRoomRecommendations("VipUser", "Valorant", "");
        assertEquals(true, res.get("unlocked"));
        assertEquals(false, res.get("fallbackToOtherGames"));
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

    @Test
    void updateMySquadProfileExtractsMongoObjectIdAndUpdatesOwnProfile() {
        ObjectId mongoUserId = new ObjectId();
        Document userDoc = new Document("_id", mongoUserId)
                .append("username", "Themadfessor221")
                .append("isPremium", true)
                .append("reputationScore", 100);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(userDoc);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        UpdateSquadProfileRequest request = new UpdateSquadProfileRequest(
                "League of Legends",
                "Kim Cương",
                List.of("Top", "Mid"),
                "TP. Hồ Chí Minh",
                true,
                "!@#$%^&*()_+-=[]{}|;':,.<>/?",
                true,
                List.of("Valorant", "League of Legends", "Valorant", "Free Fire")
        );

        Map<String, Object> result = service.updateMySquadProfile(request, "Themadfessor221");

        assertEquals(mongoUserId.toHexString(), result.get("userId"));
        assertEquals("Themadfessor221", result.get("username"));
        assertEquals("League of Legends", result.get("game"));
        assertEquals("Kim Cương", result.get("rank"));
        assertEquals("TP. Hồ Chí Minh", result.get("timezone"));
        assertEquals("!@#$%^&*()_+-=[]{}|;':,.<>/?", result.get("description"));
        assertEquals(List.of("Valorant", "Free Fire"), result.get("secondaryGames"));

        ArgumentCaptor<Query> profileQueryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate, atLeastOnce()).findOne(profileQueryCaptor.capture(), eq(Document.class), eq("player_profiles"));
        for (Query q : profileQueryCaptor.getAllValues()) {
            Document queryObj = q.getQueryObject();
            assertFalse(queryObj.containsKey("userId") && queryObj.get("userId") == null);
        }

        ArgumentCaptor<Document> insertedCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(insertedCaptor.capture(), eq("player_profiles"));
        assertEquals(mongoUserId.toHexString(), insertedCaptor.getValue().getString("userId"));
        assertEquals("Themadfessor221", insertedCaptor.getValue().getString("username"));
    }

    @Test
    void updateMySquadProfileQueriesOnlyUsernameWhenUserIdMissing() {
        Document userDocWithoutId = new Document("username", "LegacyUser")
                .append("isPremium", false)
                .append("reputationScore", 95);
        Document existingProfile = new Document("id", "p_LegacyUser")
                .append("username", "LegacyUser")
                .append("game", "Valorant");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(userDocWithoutId);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(existingProfile);

        UpdateSquadProfileRequest request = new UpdateSquadProfileRequest(
                "Liên Quân",
                "Tinh Anh",
                List.of("Đường Rừng"),
                "Hà Nội",
                true,
                "Tìm team leo rank tối",
                true,
                null
        );

        Map<String, Object> updated = service.updateMySquadProfile(request, "LegacyUser");
        assertEquals("Liên Quân", updated.get("game"));
        assertEquals("Tinh Anh", updated.get("rank"));
        assertEquals("Hà Nội", updated.get("timezone"));

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).findOne(queryCaptor.capture(), eq(Document.class), eq("player_profiles"));
        Document queryDoc = queryCaptor.getValue().getQueryObject();
        assertEquals("LegacyUser", queryDoc.getString("username"));
        assertFalse(queryDoc.containsKey("userId"));
    }

    @Test
    void updateMySquadProfileRejectsBioLongerThan160Characters() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("username", "LongBioUser").append("isPremium", false));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);
        UpdateSquadProfileRequest request = new UpdateSquadProfileRequest(
                "Valorant", "Vàng", List.of("Flex"), "VN", true,
                "a".repeat(161), true, null);

        BadRequestException error = assertThrows(
                BadRequestException.class,
                () -> service.updateMySquadProfile(request, "LongBioUser"));

        assertTrue(error.getMessage().contains("160"));
        verify(mongoTemplate, never()).insert(any(Document.class), eq("player_profiles"));
    }

    @Test
    void invitePlayerBlocksDuplicatePendingAndCooldownInvites() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(new Document("id", "p2").append("username", "NULLSHIFT"));

        when(mongoTemplate.exists(any(Query.class), eq("player_invites")))
                .thenReturn(true);
        BadRequestException pendingEx = assertThrows(BadRequestException.class,
                () -> service.invitePlayer("p2", "room-1", "SenderUser"));
        assertTrue(pendingEx.getMessage().contains("chờ phản hồi"));

        when(mongoTemplate.exists(any(Query.class), eq("player_invites")))
                .thenReturn(false)
                .thenReturn(true);
        BadRequestException cooldownEx = assertThrows(BadRequestException.class,
                () -> service.invitePlayer("p2", "room-1", "SenderUser"));
        assertTrue(cooldownEx.getMessage().contains("60 giây"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getAiRoomRecommendationsFiltersFullPasswordAndPrivateRoomsWithBatchQueries() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("username", "VipUser").append("isPremium", true));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        Document openRoom = new Document("id", "r_open").append("name", "Valorant Open").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("capacity", 5)
                .append("rankRequirement", "Kim Cương").append("playMode", "Leo Rank").append("ownerUsername", "HostA");
        Document fullRoom = new Document("id", "r_full").append("name", "Valorant Full").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("capacity", 2)
                .append("rankRequirement", "Kim Cương").append("playMode", "Leo Rank").append("ownerUsername", "HostB");
        Document passwordRoom = new Document("id", "r_pw").append("name", "Valorant PW").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("hasPassword", true).append("capacity", 5);
        Document privateRoom = new Document("id", "r_priv").append("name", "Valorant Priv").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("visibility", "Private").append("capacity", 5);

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(openRoom, fullRoom, passwordRoom, privateRoom));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of(
                        new Document("roomId", "r_open"),
                        new Document("roomId", "r_open"),
                        new Document("roomId", "r_full"),
                        new Document("roomId", "r_full")
                ));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(List.of(new Document("username", "HostA").append("repScore", 9.6)));

        Map<String, Object> res = service.getAiRoomRecommendations("VipUser", "Valorant", "");
        List<Map<String, Object>> recs = (List<Map<String, Object>>) res.get("recommendations");

        assertEquals(1, res.get("analyzedRoomsCount"));
        assertEquals(1, recs.size());
        assertEquals("r_open", recs.get(0).get("id"));
        assertEquals("2/5", recs.get(0).get("slotsAvailable"));
        assertEquals(96.0, recs.get(0).get("ownerRepScore"));

        verify(mongoTemplate, times(1)).find(any(Query.class), eq(Document.class), eq("voice_room_members"));
        verify(mongoTemplate, never()).count(any(Query.class), eq("voice_room_members"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getAiRoomRecommendationsMatchesVietnameseIntentsAndHonestZeroScore() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("username", "VipUser").append("isPremium", true));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        Document tryhardRoom = new Document("id", "valorant_voice_1")
                .append("name", "Valorant · Đấu Hạng 5v5")
                .append("gameId", "valorant")
                .append("type", "VOICE")
                .append("locked", false)
                .append("capacity", 10)
                .append("rankRequirement", "Tất cả rank")
                .append("playMode", "Leo Rank")
                .append("description", "Phòng đấu hạng 5v5 tập trung gọi bài, giao tiếp mic rõ ràng, chơi nghiêm túc.")
                .append("personalityTags", List.of("Tryhard", "Có mic", "Không toxic"))
                .append("ownerUsername", "admin")
                .append("isDefault", true);
        Document chillRoom = new Document("id", "valorant_voice_2")
                .append("name", "Valorant · Đấu Thường Chill")
                .append("gameId", "valorant")
                .append("type", "VOICE")
                .append("locked", false)
                .append("capacity", 10)
                .append("rankRequirement", "Tất cả rank")
                .append("playMode", "Casual")
                .append("description", "Phòng đấu thường thư giãn, giao lưu vui vẻ.")
                .append("personalityTags", List.of("Chill", "Vui vẻ"))
                .append("ownerUsername", "admin")
                .append("isDefault", true);

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(chillRoom, tryhardRoom));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());

        Map<String, Object> intentRes = service.getAiRoomRecommendations("VipUser", "Valorant", "Phòng hăng chiến đấu");
        List<Map<String, Object>> intentRecs = (List<Map<String, Object>>) intentRes.get("recommendations");
        assertEquals(2, intentRecs.size());
        assertEquals("valorant_voice_1", intentRecs.get(0).get("id"));
        assertTrue(((Double) intentRecs.get(0).get("preferenceMatchScore")) > 0.0);
        assertFalse(((List<String>) intentRecs.get(0).get("matchedTraits")).isEmpty());

        Map<String, Object> unrelatedRes = service.getAiRoomRecommendations("VipUser", "Valorant", "bán bánh mì thịt");
        List<Map<String, Object>> unrelatedRecs = (List<Map<String, Object>>) unrelatedRes.get("recommendations");
        assertEquals(0.0, unrelatedRecs.get(0).get("preferenceMatchScore"));
        assertTrue(String.valueOf(unrelatedRecs.get(0).get("aiReason")).contains("Chưa có phòng khớp sát"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getAiRoomRecommendationsReportsTransparentFallbackToOtherGames() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("username", "VipUser").append("isPremium", true));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        Document valorantRoom = new Document("id", "val_1").append("name", "Valorant Room").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("capacity", 5)
                .append("rankRequirement", "Tất cả rank").append("playMode", "Casual").append("ownerUsername", "admin");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of())
                .thenReturn(List.of(valorantRoom));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());

        Map<String, Object> res = service.getAiRoomRecommendations("VipUser", "Free Fire", "");
        assertEquals(true, res.get("fallbackToOtherGames"));
        assertTrue(String.valueOf(res.get("fallbackNotice")).contains("Free Fire"));
        List<Map<String, Object>> recs = (List<Map<String, Object>>) res.get("recommendations");
        assertEquals(1, recs.size());
        assertEquals("val_1", recs.get(0).get("id"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getAiRoomRecommendationsUsesSingleOpenAiCallAndRejectsHallucinatedRoomIds() {
        OpenAiProperties openAiProps = new OpenAiProperties();
        openAiProps.setApiKey("test-key");
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformService aiService = new PlatformService(mongoTemplate, openAiProps, builder, socialFeedEvents);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("username", "VipUser").append("isPremium", true));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(null);

        Document r1 = new Document("id", "r1").append("name", "Valorant Chill").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("capacity", 5)
                .append("rankRequirement", "Tất cả rank").append("playMode", "Casual").append("ownerUsername", "admin");
        Document r2 = new Document("id", "r2").append("name", "Valorant Tryhard").append("gameId", "valorant")
                .append("type", "VOICE").append("locked", false).append("capacity", 5)
                .append("rankRequirement", "Kim Cương").append("playMode", "Leo Rank")
                .append("personalityTags", List.of("Tryhard", "Có mic")).append("ownerUsername", "admin");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(r1, r2));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());

        server.expect(requestTo("https://api.openai.com/v1/responses"))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andRespond(withSuccess("""
                        {
                          "output": [
                            {
                              "type": "message",
                              "content": [
                                {
                                  "type": "output_text",
                                  "text": "{\\"recommendations\\":[{\\"roomId\\":\\"fake_hallucinated\\",\\"matchScore\\":99,\\"reason\\":\\"fake\\"},{\\"roomId\\":\\"r2\\",\\"matchScore\\":88,\\"matchedTraits\\":[\\"Tryhard\\",\\"Có mic\\"],\\"reason\\":\\"Phòng r2 hợp leo rank nghiêm túc.\\"}]}"
                                }
                              ]
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        Map<String, Object> res = aiService.getAiRoomRecommendations("VipUser", "Valorant", "Muốn leo rank Kim Cương");
        List<Map<String, Object>> recs = (List<Map<String, Object>>) res.get("recommendations");

        server.verify();
        assertEquals(2, recs.size());
        assertEquals("r2", recs.get(0).get("id"));
        assertEquals(88.0, recs.get(0).get("preferenceMatchScore"));
        assertEquals("Phòng r2 hợp leo rank nghiêm túc.", recs.get(0).get("aiReason"));
        assertEquals(List.of("Tryhard", "Có mic"), recs.get(0).get("matchedTraits"));
        assertEquals("r1", recs.get(1).get("id"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void matchmakeNormalizesAllGamesSkipsProtectedRoomsAndReturnsMatchedPlayers() {
        Document pwRoom = new Document("id", "r_pw").append("name", "Locked PW").append("gameId", "lien-quan")
                .append("type", "VOICE").append("locked", false).append("hasPassword", true).append("capacity", 5);
        Document openRoom = new Document("id", "r_lq_open").append("name", "Liên Quân 5v5").append("gameId", "lien-quan")
                .append("type", "VOICE").append("locked", false).append("hasPassword", false).append("capacity", 5);

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(pwRoom, openRoom));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of(new Document("roomId", "r_lq_open")));

        Document mate = new Document("id", "p_lq_1").append("username", "NULLSHIFT")
                .append("game", "Liên Quân").append("rank", "Cao Thủ").append("timezone", "VN")
                .append("roles", List.of("Jungle")).append("micAvailable", true).append("repScore", 9.8);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("player_profiles")))
                .thenReturn(List.of(mate));

        Map<String, Object> result = service.matchmake(
                new MatchmakingRequest("LQ", "Mid", "Cao Thủ", "VN", List.of("Jungle"), true),
                "DemoPlayer"
        );

        assertEquals("lien-quan", result.get("game"));
        assertEquals("r_lq_open", result.get("roomId"));
        assertEquals("/voice-lounges?joinRoom=r_lq_open", result.get("voiceChannelUrl"));
        assertEquals(2, result.get("matchedCount"));
        assertEquals(5, result.get("maxPlayers"));
        assertEquals(false, result.get("createdNewRoom"));

        List<Map<String, Object>> matchedPlayers = (List<Map<String, Object>>) result.get("matchedPlayers");
        assertEquals(1, matchedPlayers.size());
        assertEquals("NULLSHIFT", matchedPlayers.get(0).get("username"));
    }

    @Test
    void matchmakeAutoCreatesPublicRoomWithRealUserIdWhenNoneAvailable() {
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of());
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(new Document("_id", "user_ff_1").append("username", "DemoFF"));

        Map<String, Object> result = service.matchmake(
                new MatchmakingRequest("FF", "Rusher", "Heroic", "VN", List.of("Sniper"), true),
                "DemoFF"
        );

        assertEquals("free-fire", result.get("game"));
        assertEquals(true, result.get("createdNewRoom"));
        assertEquals(1, result.get("matchedCount"));
        assertEquals(5, result.get("maxPlayers"));

        ArgumentCaptor<Document> roomCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(roomCaptor.capture(), eq("community_channels"));
        assertEquals("user_ff_1", roomCaptor.getValue().getString("ownerId"));
        assertEquals("Public", roomCaptor.getValue().getString("visibility"));
    }
}
