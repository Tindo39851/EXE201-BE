package com.gametrust.backend.service;

import com.gametrust.backend.entity.Role;
import com.gametrust.backend.entity.User;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.repository.UserRepository;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SocialConnectionServiceTest {

    @Mock
    private MongoTemplate mongoTemplate;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ContentModerationService contentModerationService;

    private SocialConnectionService service;
    private UserPrincipal alice;
    private User bob;

    @BeforeEach
    void setUp() {
        service = new SocialConnectionService(mongoTemplate, userRepository, contentModerationService);
        alice = principal("user-a", "Alice");
        bob = user("user-b", "Bob");
    }

    @Test
    void rejectsSendingFriendRequestToSelf() {
        assertThrows(BadRequestException.class, () -> service.sendFriendRequest("user-a", alice));
    }

    @Test
    void createsPendingFriendRequest() {
        when(userRepository.findById("user-b")).thenReturn(Optional.of(bob));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("friend_relationships")))
                .thenReturn(null);

        Map<String, Object> result = service.sendFriendRequest("user-b", alice);

        assertEquals("PENDING", result.get("relationship"));
        assertEquals("OUTGOING", result.get("direction"));
        ArgumentCaptor<Document> captor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(captor.capture(), eq("friend_relationships"));
        assertEquals("user-a:user-b", captor.getValue().getString("pairKey"));
    }

    @Test
    void onlyReceiverCanAcceptFriendRequest() {
        Document request = pendingRequest();
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("friend_relationships")))
                .thenReturn(request);

        assertThrows(BadRequestException.class,
                () -> service.respondToFriendRequest("friend-1", "ACCEPT", alice));
    }

    @Test
    void blocksDirectMessageUntilUsersAreFriends() {
        when(userRepository.findById("user-b")).thenReturn(Optional.of(bob));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("friend_relationships")))
                .thenReturn(null);

        assertThrows(BadRequestException.class,
                () -> service.sendMessage("user-b", "hello", alice));
    }

    @Test
    void removesAcceptedFriendshipForCurrentUser() {
        Document accepted = pendingRequest();
        accepted.put("status", "ACCEPTED");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("friend_relationships")))
                .thenReturn(accepted);

        service.removeFriend("user-b", alice);

        verify(mongoTemplate).remove(any(Query.class), eq("friend_relationships"));
    }

    @Test
    void doesNotRemoveRelationshipWhenTargetIsNotFriend() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("friend_relationships")))
                .thenReturn(null);

        assertThrows(BadRequestException.class, () -> service.removeFriend("user-b", alice));
        verify(mongoTemplate, never()).remove(any(Query.class), eq("friend_relationships"));
    }

    @Test
    void rejectsRemovingSelfFromFriends() {
        assertThrows(BadRequestException.class, () -> service.removeFriend("user-a", alice));
        verify(mongoTemplate, never()).remove(any(Query.class), eq("friend_relationships"));
    }

    @Test
    void storesModeratedDirectMessageForFriends() {
        Document accepted = pendingRequest();
        accepted.put("status", "ACCEPTED");
        when(userRepository.findById("user-b")).thenReturn(Optional.of(bob));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("friend_relationships")))
                .thenReturn(accepted);

        Map<String, Object> result = service.sendMessage("user-b", "  chiến game không?  ", alice);

        assertEquals("chiến game không?", result.get("content"));
        verify(contentModerationService).enforceCleanContent(
                "chiến game không?", "Alice", "CHAT_MESSAGE", "Tin nhắn riêng");
        verify(mongoTemplate).insert(any(Document.class), eq("direct_messages"));
    }

    private Document pendingRequest() {
        return new Document("id", "friend-1")
                .append("pairKey", "user-a:user-b")
                .append("senderId", "user-a")
                .append("senderUsername", "Alice")
                .append("receiverId", "user-b")
                .append("receiverUsername", "Bob")
                .append("status", "PENDING");
    }

    private User user(String id, String username) {
        User user = new User(username, username.toLowerCase() + "@example.com", "hash", Role.MEMBER);
        user.setId(id);
        user.setActive(true);
        return user;
    }

    private UserPrincipal principal(String id, String username) {
        return new UserPrincipal(
                id,
                username,
                username.toLowerCase() + "@example.com",
                "hash",
                true,
                List.of(new SimpleGrantedAuthority("ROLE_MEMBER"))
        );
    }
}
