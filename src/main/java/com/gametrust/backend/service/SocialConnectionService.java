package com.gametrust.backend.service;

import com.gametrust.backend.entity.User;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.exception.ResourceNotFoundException;
import com.gametrust.backend.security.UserPrincipal;
import com.gametrust.backend.repository.UserRepository;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class SocialConnectionService {

    private static final String FRIENDSHIPS = "friend_relationships";
    private static final String DIRECT_MESSAGES = "direct_messages";

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final ContentModerationService contentModerationService;

    public SocialConnectionService(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            ContentModerationService contentModerationService) {
        this.mongoTemplate = mongoTemplate;
        this.userRepository = userRepository;
        this.contentModerationService = contentModerationService;
    }

    public Map<String, Object> getUserRelationship(String targetUserId, UserPrincipal currentUser) {
        User target = requireActiveUser(targetUserId);
        Map<String, Object> result = publicUser(target);
        if (currentUser.getId().equals(targetUserId)) {
            result.put("relationship", "SELF");
            result.put("direction", "NONE");
            return result;
        }
        Document relationship = findRelationship(currentUser.getId(), targetUserId);
        appendRelationship(result, relationship, currentUser.getId());
        return result;
    }

    public synchronized Map<String, Object> sendFriendRequest(String targetUserId, UserPrincipal sender) {
        if (sender.getId().equals(targetUserId)) {
            throw new BadRequestException("Bạn không thể gửi lời mời kết bạn cho chính mình");
        }
        User target = requireActiveUser(targetUserId);
        Document existing = findRelationship(sender.getId(), targetUserId);
        if (existing != null && "ACCEPTED".equals(existing.getString("status"))) {
            throw new BadRequestException("Hai bạn đã là bạn bè");
        }
        if (existing != null && "PENDING".equals(existing.getString("status"))) {
            boolean incoming = sender.getId().equals(existing.getString("receiverId"));
            throw new BadRequestException(incoming
                    ? "Người chơi này đã gửi lời mời cho bạn. Hãy chấp nhận hoặc từ chối lời mời."
                    : "Lời mời kết bạn đang chờ phản hồi");
        }

        Instant now = Instant.now();
        Document request = existing != null ? existing : new Document("id", "friend_" + shortId());
        request.put("pairKey", pairKey(sender.getId(), targetUserId));
        request.put("senderId", sender.getId());
        request.put("senderUsername", sender.getUsername());
        request.put("receiverId", target.getId());
        request.put("receiverUsername", target.getUsername());
        request.put("status", "PENDING");
        request.put("createdAt", now);
        request.remove("respondedAt");
        if (existing == null) {
            mongoTemplate.insert(request, FRIENDSHIPS);
        } else {
            mongoTemplate.save(request, FRIENDSHIPS);
        }
        return relationshipView(request, sender.getId());
    }

    public synchronized Map<String, Object> respondToFriendRequest(
            String requestId, String action, UserPrincipal currentUser) {
        Document request = mongoTemplate.findOne(
                Query.query(Criteria.where("id").is(requestId)), Document.class, FRIENDSHIPS);
        if (request == null) {
            throw new ResourceNotFoundException("Không tìm thấy lời mời kết bạn");
        }
        if (!currentUser.getId().equals(request.getString("receiverId"))) {
            throw new BadRequestException("Chỉ người nhận mới có thể xử lý lời mời này");
        }
        if (!"PENDING".equals(request.getString("status"))) {
            throw new BadRequestException("Lời mời này đã được xử lý");
        }
        String nextStatus = "ACCEPT".equalsIgnoreCase(action) ? "ACCEPTED" : "DECLINED";
        request.put("status", nextStatus);
        request.put("respondedAt", Instant.now());
        mongoTemplate.save(request, FRIENDSHIPS);
        return relationshipView(request, currentUser.getId());
    }

    public List<Map<String, Object>> getFriendRequests(UserPrincipal currentUser) {
        Query query = new Query(new Criteria().orOperator(
                Criteria.where("senderId").is(currentUser.getId()),
                Criteria.where("receiverId").is(currentUser.getId())
        )).with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(100);
        return mongoTemplate.find(query, Document.class, FRIENDSHIPS).stream()
                .map(item -> relationshipView(item, currentUser.getId()))
                .toList();
    }

    public List<Map<String, Object>> getFriends(UserPrincipal currentUser) {
        Query query = new Query(new Criteria().andOperator(
                Criteria.where("status").is("ACCEPTED"),
                new Criteria().orOperator(
                        Criteria.where("senderId").is(currentUser.getId()),
                        Criteria.where("receiverId").is(currentUser.getId())
                )
        )).with(Sort.by(Sort.Direction.DESC, "respondedAt"));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Document friendship : mongoTemplate.find(query, Document.class, FRIENDSHIPS)) {
            String friendId = currentUser.getId().equals(friendship.getString("senderId"))
                    ? friendship.getString("receiverId") : friendship.getString("senderId");
            userRepository.findById(friendId).ifPresent(friend -> {
                Map<String, Object> item = publicUser(friend);
                item.put("relationship", "FRIENDS");
                item.put("requestId", friendship.getString("id"));
                result.add(item);
            });
        }
        return result;
    }

    public synchronized void removeFriend(String targetUserId, UserPrincipal currentUser) {
        if (currentUser.getId().equals(targetUserId)) {
            throw new BadRequestException("Không thể xóa chính mình khỏi danh sách bạn bè");
        }

        String pairKey = pairKey(currentUser.getId(), targetUserId);
        Query friendshipQuery = Query.query(Criteria.where("pairKey").is(pairKey)
                .and("status").is("ACCEPTED"));
        Document friendship = mongoTemplate.findOne(friendshipQuery, Document.class, FRIENDSHIPS);
        if (friendship == null) {
            throw new BadRequestException("Người chơi này không có trong danh sách bạn bè");
        }

        mongoTemplate.remove(friendshipQuery, FRIENDSHIPS);
    }

    public List<Map<String, Object>> getMessages(String otherUserId, int requestedLimit, UserPrincipal currentUser) {
        requireFriendship(currentUser.getId(), otherUserId);
        int limit = Math.max(1, Math.min(100, requestedLimit));
        String conversationId = pairKey(currentUser.getId(), otherUserId);
        Query query = Query.query(Criteria.where("conversationId").is(conversationId))
                .with(Sort.by(Sort.Direction.DESC, "createdAt"))
                .limit(limit);
        List<Document> documents = mongoTemplate.find(query, Document.class, DIRECT_MESSAGES);
        Collections.reverse(documents);

        Query unread = new Query(new Criteria().andOperator(
                Criteria.where("conversationId").is(conversationId),
                Criteria.where("recipientId").is(currentUser.getId()),
                Criteria.where("readAt").is(null)
        ));
        mongoTemplate.updateMulti(unread, Update.update("readAt", Instant.now()), DIRECT_MESSAGES);
        return documents.stream().map(this::publicMessage).toList();
    }

    public Map<String, Object> sendMessage(
            String recipientUserId, String rawContent, UserPrincipal sender) {
        User recipient = requireActiveUser(recipientUserId);
        requireFriendship(sender.getId(), recipientUserId);
        String content = rawContent == null ? "" : rawContent.trim();
        if (content.isEmpty()) {
            throw new BadRequestException("Tin nhắn không được để trống");
        }
        if (content.length() > 2000) {
            throw new BadRequestException("Tin nhắn không được vượt quá 2000 ký tự");
        }
        contentModerationService.enforceCleanContent(
                content, sender.getUsername(), "CHAT_MESSAGE", "Tin nhắn riêng");
        Document message = new Document()
                .append("id", "dm_" + shortId())
                .append("conversationId", pairKey(sender.getId(), recipientUserId))
                .append("senderId", sender.getId())
                .append("senderUsername", sender.getUsername())
                .append("recipientId", recipientUserId)
                .append("recipientUsername", recipient.getUsername())
                .append("content", content)
                .append("createdAt", Instant.now())
                .append("readAt", null);
        mongoTemplate.insert(message, DIRECT_MESSAGES);
        return publicMessage(message);
    }

    private void requireFriendship(String userA, String userB) {
        if (userA.equals(userB)) {
            throw new BadRequestException("Không thể mở cuộc trò chuyện với chính mình");
        }
        Document relationship = findRelationship(userA, userB);
        if (relationship == null || !"ACCEPTED".equals(relationship.getString("status"))) {
            throw new BadRequestException("Hai người cần kết bạn trước khi nhắn tin riêng");
        }
    }

    private User requireActiveUser(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người chơi"));
        if (!user.isActive()) {
            throw new BadRequestException("Tài khoản người chơi hiện không hoạt động");
        }
        return user;
    }

    private Document findRelationship(String userA, String userB) {
        return mongoTemplate.findOne(
                Query.query(Criteria.where("pairKey").is(pairKey(userA, userB))),
                Document.class,
                FRIENDSHIPS
        );
    }

    private void appendRelationship(Map<String, Object> target, Document relationship, String viewerId) {
        if (relationship == null || "DECLINED".equals(relationship.getString("status"))) {
            target.put("relationship", "NONE");
            target.put("direction", "NONE");
            return;
        }
        target.putAll(relationshipView(relationship, viewerId));
    }

    private Map<String, Object> relationshipView(Document relationship, String viewerId) {
        Map<String, Object> result = new LinkedHashMap<>();
        String status = relationship.getString("status");
        boolean incoming = viewerId.equals(relationship.getString("receiverId"));
        result.put("requestId", relationship.getString("id"));
        result.put("relationship", "ACCEPTED".equals(status) ? "FRIENDS" : status);
        result.put("direction", "PENDING".equals(status) ? (incoming ? "INCOMING" : "OUTGOING") : "NONE");
        result.put("senderId", relationship.getString("senderId"));
        result.put("senderUsername", relationship.getString("senderUsername"));
        result.put("receiverId", relationship.getString("receiverId"));
        result.put("receiverUsername", relationship.getString("receiverUsername"));
        result.put("createdAt", relationship.get("createdAt"));
        result.put("respondedAt", relationship.get("respondedAt"));
        return result;
    }

    private Map<String, Object> publicUser(User user) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", user.getId());
        result.put("username", user.getUsername());
        result.put("avatarUrl", user.getAvatarUrl());
        result.put("avatarDecoration", user.getAvatarDecoration());
        result.put("reputationScore", user.getReputationScore());
        result.put("premium", user.hasActivePremium());
        return result;
    }

    private Map<String, Object> publicMessage(Document message) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : List.of(
                "id", "conversationId", "senderId", "senderUsername", "recipientId",
                "recipientUsername", "content", "createdAt", "readAt")) {
            result.put(key, message.get(key));
        }
        return result;
    }

    private String pairKey(String userA, String userB) {
        String left = userA.trim().toLowerCase(Locale.ROOT);
        String right = userB.trim().toLowerCase(Locale.ROOT);
        return left.compareTo(right) <= 0 ? left + ":" + right : right + ":" + left;
    }

    private String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
