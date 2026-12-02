package com.gametrust.backend.service;

import com.gametrust.backend.dto.community.CommunityRequests.CreateRoomRequest;
import com.gametrust.backend.dto.community.CommunityRequests.SendMessageRequest;
import com.gametrust.backend.dto.community.CommunityRequests.UpdateRoomRequest;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.security.UserPrincipal;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CommunityServiceTest {

    @Mock
    private MongoTemplate mongoTemplate;
    @Mock
    private LiveKitRoomAdminService liveKitRoomAdminService;

    private CommunityService service;
    private UserPrincipal owner;
    private UserPrincipal member;

    @BeforeEach
    void setUp() {
        service = new CommunityService(mongoTemplate, liveKitRoomAdminService);
        owner = principal("owner-1", "RoomHost", "ROLE_MEMBER");
        member = principal("user-2", "SquadMate", "ROLE_MEMBER");
    }

    @Test
    void createVoiceRoomHashesPasswordAndNeverExposesPasswordHash() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("game_hubs")))
                .thenReturn(new Document("id", "valorant").append("name", "VALORANT"));
        when(mongoTemplate.count(any(Query.class), eq("community_channels"))).thenReturn(2L);

        CreateRoomRequest request = new CreateRoomRequest(
                "Phòng tryhard VIP",
                "Diamond",
                "Rank Tryhard",
                5,
                "Diamond",
                "Public",
                List.of("Có mic", "Vui vẻ"),
                "Giao lưu vui vẻ",
                "pass1234"
        );

        Map<String, Object> result = service.createVoiceRoom("valorant", request, owner);

        assertEquals(true, result.get("hasPassword"));
        assertFalse(result.containsKey("passwordHash"));

        ArgumentCaptor<Document> docCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(docCaptor.capture(), eq("community_channels"));
        String storedHash = docCaptor.getValue().getString("passwordHash");
        assertNotNull(storedHash);
        assertNotEquals("pass1234", storedHash);
        assertTrue(new BCryptPasswordEncoder().matches("pass1234", storedHash));
    }

    @Test
    void joinVoiceRoomRejectsMissingOrWrongPasswordAndAllowsCorrectPassword() {
        Document room = voiceRoom(false, "pass1234");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(room);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(null);
        when(mongoTemplate.count(any(Query.class), eq("voice_room_members"))).thenReturn(1L);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());

        assertThrows(BadRequestException.class,
                () -> service.joinVoiceRoom("room-1", null, member));
        assertThrows(BadRequestException.class,
                () -> service.joinVoiceRoom("room-1", "wrong-pass", member));

        Map<String, Object> joined = service.joinVoiceRoom("room-1", "pass1234", member);
        assertEquals("room-1", joined.get("id"));
        assertEquals(true, joined.get("hasPassword"));
        assertFalse(joined.containsKey("passwordHash"));
    }

    @Test
    void joinVoiceRoomAllowsOwnerWithoutPasswordAndBlocksMemberWhenLocked() {
        Document lockedPasswordRoom = voiceRoom(true, "pass1234");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(lockedPasswordRoom);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(null);
        when(mongoTemplate.count(any(Query.class), eq("voice_room_members"))).thenReturn(1L);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());

        assertThrows(BadRequestException.class,
                () -> service.joinVoiceRoom("room-1", "pass1234", member));

        Map<String, Object> hostJoined = service.joinVoiceRoom("room-1", null, owner);
        assertEquals("room-1", hostJoined.get("id"));
    }

    @Test
    void updateVoiceRoomTogglesLockedForOwnerAndDeniesNormalMember() {
        Document room = voiceRoom(false, null);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(room);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of());

        UpdateRoomRequest lockRequest = new UpdateRoomRequest(null, null, true, null, null);
        assertThrows(AccessDeniedException.class,
                () -> service.updateVoiceRoom("room-1", lockRequest, member));

        service.updateVoiceRoom("room-1", lockRequest, owner);
        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq("community_channels"));
    }

    @Test
    void getRoomRepairsMissingCustomRoomOwnerWithOldestActiveMember() {
        Document room = voiceRoom(false, null);
        room.put("ownerId", "departed-owner");
        room.put("ownerUsername", "Gone");
        Document oldestMember = new Document("id", "presence-1")
                .append("roomId", "room-1")
                .append("userId", "user-2")
                .append("username", "SquadMate");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(room);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of(oldestMember));

        Map<String, Object> result = service.getRoom("room-1");

        assertEquals("user-2", result.get("ownerId"));
        assertEquals("SquadMate", result.get("ownerUsername"));
        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq("community_channels"));
    }

    @Test
    void getRoomAssignsOldestActiveMemberAsOwnerForDefaultRoom() {
        Document room = voiceRoom(false, null);
        room.put("isDefault", true);
        room.put("ownerId", "admin-user");
        room.put("ownerUsername", "admin");
        Document oldestMember = new Document("id", "presence-1")
                .append("roomId", "room-1")
                .append("userId", "user-2")
                .append("username", "SquadMate");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(room);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(List.of(oldestMember));

        Map<String, Object> result = service.getRoom("room-1");

        assertEquals("user-2", result.get("ownerId"));
        assertEquals("SquadMate", result.get("ownerUsername"));
        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq("community_channels"));
    }

    @Test
    void sendMessageAllowsValidImageOnlyAndRejectsEmptyOrInvalidOrOversizedImage() {
        Document channel = new Document("id", "room-1").append("gameId", "valorant").append("type", "VOICE");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(channel);

        String smallPng = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4});
        Map<String, Object> sent = service.sendMessage("room-1", new SendMessageRequest("", smallPng), member);
        assertEquals("", sent.get("content"));
        assertEquals(smallPng, sent.get("imageUrl"));

        assertThrows(BadRequestException.class,
                () -> service.sendMessage("room-1", new SendMessageRequest("   ", null), member));

        String svgImage = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString("<svg/>".getBytes());
        assertThrows(BadRequestException.class,
                () -> service.sendMessage("room-1", new SendMessageRequest("", svgImage), member));

        String oversizedJpg = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(new byte[307_201]);
        assertThrows(BadRequestException.class,
                () -> service.sendMessage("room-1", new SendMessageRequest("", oversizedJpg), member));
    }

    @Test
    void getMessagesAndSendMessageBlockNonMembersInPasswordOrLockedVoiceRoom() {
        Document protectedRoom = voiceRoom(false, "pass1234");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(protectedRoom);
        when(mongoTemplate.exists(any(Query.class), eq("voice_room_members"))).thenReturn(false);

        assertThrows(AccessDeniedException.class,
                () -> service.getMessages("room-1", null, 50, null));
        assertThrows(AccessDeniedException.class,
                () -> service.getMessages("room-1", null, 50, member));
        assertThrows(AccessDeniedException.class,
                () -> service.sendMessage("room-1", new SendMessageRequest("hello"), member));

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("channel_messages")))
                .thenReturn(List.of());
        when(mongoTemplate.exists(any(Query.class), eq("voice_room_members"))).thenReturn(true);

        List<Map<String, Object>> memberMessages = service.getMessages("room-1", null, 50, member);
        assertTrue(memberMessages.isEmpty());
        Map<String, Object> memberSent = service.sendMessage("room-1", new SendMessageRequest("hello"), member);
        assertEquals("hello", memberSent.get("content"));

        List<Map<String, Object>> ownerMessages = service.getMessages("room-1", null, 50, owner);
        assertTrue(ownerMessages.isEmpty());
    }

    @Test
    void sendMessage_BlocksProfanityAndLogsAutoModerationReport() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(voiceRoom(false, null));

        assertThrows(BadRequestException.class,
                () -> service.sendMessage("room-1", new SendMessageRequest("Cút đi đồ óc chó"), member));

        verify(mongoTemplate, never()).insert(any(Document.class), eq("channel_messages"));
        verify(mongoTemplate).insert(any(Map.class), eq("reputation_reports"));
    }

    @Test
    void recommendVoiceRooms_ExcludesPasswordAndPrivateRooms() {
        when(mongoTemplate.findAll(eq(Document.class), eq("game_hubs")))
                .thenReturn(List.of(new Document("id", "valorant").append("name", "Valorant")));

        Document pwRoom = voiceRoom(false, "secret123");
        Document privateRoom = new Document("id", "room-priv").append("gameId", "valorant")
                .append("name", "Private Squad").append("type", "VOICE").append("visibility", "Private")
                .append("capacity", 5);
        Document publicRoom = new Document("id", "room-pub").append("gameId", "valorant")
                .append("name", "Public Squad").append("type", "VOICE").append("visibility", "Public")
                .append("capacity", 5);

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(List.of(pwRoom, privateRoom, publicRoom));
        when(mongoTemplate.count(any(Query.class), eq("voice_room_members"))).thenReturn(1L);

        List<Map<String, Object>> recs = service.recommendVoiceRooms("Tìm phòng Valorant");
        assertEquals(1, recs.size());
        assertEquals("room-pub", recs.get(0).get("id"));
    }

    @Test
    void leaveVoiceRoomTransfersOwnershipToOldestRemainingMember() {
        Document room = voiceRoom(false, null).append("ownerUsername", owner.getUsername());
        Document nextOwner = new Document("roomId", "room-1")
                .append("userId", member.getId())
                .append("username", member.getUsername());
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(room, room, room);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("voice_room_members")))
                .thenReturn(nextOwner);
        when(mongoTemplate.count(any(Query.class), eq("voice_room_members"))).thenReturn(1L);

        service.leaveVoiceRoom("room-1", owner);

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(any(Query.class), updateCaptor.capture(), eq("community_channels"));
        Document update = updateCaptor.getValue().getUpdateObject().get("$set", Document.class);
        assertEquals(member.getId(), update.getString("ownerId"));
        assertEquals(member.getUsername(), update.getString("ownerUsername"));
    }

    @Test
    void roomOwnerCanKickAnotherMember() {
        Document room = voiceRoom(false, null);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("community_channels")))
                .thenReturn(room, room);
        when(mongoTemplate.exists(any(Query.class), eq("voice_room_members"))).thenReturn(true);
        when(mongoTemplate.count(any(Query.class), eq("voice_room_members"))).thenReturn(1L);

        service.kickVoiceMember("room-1", member.getId(), owner);

        verify(liveKitRoomAdminService).removeParticipant("voice_room-1", member.getId());
        verify(mongoTemplate).remove(any(Query.class), eq("voice_room_members"));
    }

    private Document voiceRoom(boolean locked, String rawPassword) {
        Document doc = new Document()
                .append("id", "room-1")
                .append("gameId", "valorant")
                .append("name", "Test Room")
                .append("type", "VOICE")
                .append("ownerId", owner.getId())
                .append("locked", locked)
                .append("capacity", 5)
                .append("livekitRoomName", "voice_room-1");
        if (rawPassword != null) {
            doc.append("passwordHash", new BCryptPasswordEncoder().encode(rawPassword));
            doc.append("hasPassword", true);
        }
        return doc;
    }

    private UserPrincipal principal(String id, String username, String role) {
        return new UserPrincipal(
                id,
                username,
                username + "@example.com",
                "password",
                true,
                List.of(new SimpleGrantedAuthority(role))
        );
    }
}
