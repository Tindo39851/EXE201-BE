package com.gametrust.backend.service;

import com.gametrust.backend.dto.community.CommunityRequests.CreateRoomRequest;
import com.gametrust.backend.dto.community.CommunityRequests.SendMessageRequest;
import com.gametrust.backend.dto.community.CommunityRequests.UpdateMessageRequest;
import com.gametrust.backend.dto.community.CommunityRequests.UpdateRoomRequest;
import com.gametrust.backend.dto.community.CommunityRequests.UpdateVoiceMemberRequest;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.exception.ResourceNotFoundException;
import com.gametrust.backend.security.UserPrincipal;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CommunityService {

    private static final String GAME_HUBS = "game_hubs";
    private static final String CHANNELS = "community_channels";
    private static final String MESSAGES = "channel_messages";
    private static final String VOICE_MEMBERS = "voice_room_members";
    private static final String VOICE_MODERATION = "voice_room_moderation";
    private static final Set<String> ROOM_PERSONALITY_TAGS = Set.of(
            "Vui vẻ", "Chill", "Nói nhiều", "Có mic", "Tryhard",
            "Căng thẳng", "Chửi tục nhiều", "Không toxic", "Ít nói"
    );
    private static final Set<String> ROOM_VISIBILITIES = Set.of(
            "Public", "Clan Only", "Rank Tryhard", "Private"
    );
    private static final int MAX_CHAT_IMAGE_BYTES = 307_200;
    private static final Pattern CHAT_IMAGE_DATA_URL = Pattern.compile(
            "^data:image/(png|jpeg|jpg|webp|gif);base64,([A-Za-z0-9+/=\\r\\n]+)$"
    );

    private final MongoTemplate mongoTemplate;
    private final LiveKitRoomAdminService liveKitRoomAdminService;
    private final ContentModerationService contentModerationService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Autowired
    public CommunityService(
            MongoTemplate mongoTemplate,
            LiveKitRoomAdminService liveKitRoomAdminService,
            ContentModerationService contentModerationService) {
        this.mongoTemplate = mongoTemplate;
        this.liveKitRoomAdminService = liveKitRoomAdminService;
        this.contentModerationService = contentModerationService != null
                ? contentModerationService
                : new ContentModerationService(mongoTemplate);
    }

    public CommunityService(MongoTemplate mongoTemplate, LiveKitRoomAdminService liveKitRoomAdminService) {
        this(mongoTemplate, liveKitRoomAdminService, new ContentModerationService(mongoTemplate));
    }

    public List<Map<String, Object>> getGames() {
        Query query = new Query().with(Sort.by(Sort.Direction.ASC, "name"));
        List<Map<String, Object>> games = find(query, GAME_HUBS);
        games.forEach(game -> game.put("channels", getChannels(String.valueOf(game.get("id")))));
        return games;
    }

    public Map<String, Object> getGame(String gameId) {
        Map<String, Object> game = publicDocument(findOne(GAME_HUBS, "id", gameId, "Game not found"));
        game.put("channels", getChannels(gameId));
        return game;
    }

    public List<Map<String, Object>> getChannels(String gameId) {
        findOne(GAME_HUBS, "id", gameId, "Game not found");
        Query query = Query.query(Criteria.where("gameId").is(gameId))
                .with(Sort.by(Sort.Direction.ASC, "position"));
        List<Map<String, Object>> channels = find(query, CHANNELS);
        channels.forEach(channel -> {
            if ("VOICE".equals(channel.get("type"))) {
                String roomId = String.valueOf(channel.get("id"));
                channel.put("onlineCount", mongoTemplate.count(
                        Query.query(Criteria.where("roomId").is(roomId)), VOICE_MEMBERS));
            }
        });
        return channels;
    }

    public List<Map<String, Object>> recommendVoiceRooms(String requestText) {
        String normalizedRequest = normalizeSearchText(requestText);
        List<Document> games = mongoTemplate.findAll(Document.class, GAME_HUBS);
        String requestedGameId = games.stream()
                .filter(game -> containsGameAlias(normalizedRequest, game))
                .map(game -> game.getString("id"))
                .findFirst().orElse(null);
        String requestedRank = findRequestedValue(normalizedRequest, List.of(
                "grandmaster", "challenger", "radiant", "immortal", "ascendant", "diamond", "platinum",
                "emerald", "gold", "silver", "bronze", "iron", "master", "heroic", "kim cuong", "bach kim",
                "tinh anh", "cao thu", "dai cao thu", "chien tuong", "chien than", "thach dau", "bac", "dong"
        ));
        String requestedMode = findRequestedValue(normalizedRequest, List.of(
                "clan internal", "rank tryhard", "tryhard", "leo rank", "climbing", "casual",
                "sinh ton", "battle royale", "booyah", "team deathmatch", "deathmatch"
        ));
        int minimumAvailableSlots = extractMinimumAvailableSlots(normalizedRequest);

        Query query = Query.query(Criteria.where("type").is("VOICE").and("locked").ne(true));
        if (requestedGameId != null) query.addCriteria(Criteria.where("gameId").is(requestedGameId));
        List<Document> rooms = mongoTemplate.find(query, Document.class, CHANNELS);
        List<Map<String, Object>> recommendations = new ArrayList<>();
        for (Document room : rooms) {
            if (Boolean.TRUE.equals(room.getBoolean("hasPassword"))
                    || (room.getString("passwordHash") != null && !room.getString("passwordHash").isBlank())) {
                continue;
            }
            String visibility = room.getString("visibility");
            if ("Private".equalsIgnoreCase(visibility) || "Clan Only".equalsIgnoreCase(visibility)) {
                continue;
            }
            String roomId = room.getString("id");
            if (roomId == null || room.getString("gameId") == null) continue;
            int capacity = room.getInteger("capacity", 10);
            int online = (int) mongoTemplate.count(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MEMBERS);
            int available = Math.max(0, capacity - online);
            if (available < minimumAvailableSlots) continue;

            String rank = room.getString("rankRequirement");
            String mode = room.getString("playMode");
            if (requestedRank != null && !isRankCompatible(rank, requestedRank)) continue;
            if (requestedMode != null && !isCompatibleValue(mode, requestedMode)) continue;

            Document game = games.stream().filter(g -> Objects.equals(room.getString("gameId"), g.getString("id"))).findFirst().orElse(null);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", roomId);
            item.put("roomName", room.getString("name"));
            item.put("gameId", room.getString("gameId"));
            item.put("gameName", game == null ? room.getString("gameId") : game.getString("name"));
            item.put("rankRequirement", rank == null ? "All Ranks" : rank);
            item.put("playMode", mode == null ? "Not specified" : mode);
            item.put("onlineCount", online);
            item.put("capacity", capacity);
            item.put("availableSlots", available);
            item.put("joinUrl", "/voice-lounges?joinRoom=" + roomId);
            recommendations.add(item);
        }
        recommendations.sort((a, b) -> Integer.compare((int) b.get("onlineCount"), (int) a.get("onlineCount")));
        return recommendations.stream().limit(5).toList();
    }

    private boolean containsGameAlias(String request, Document game) {
        String id = normalizeSearchText(game.getString("id"));
        String name = normalizeSearchText(game.getString("name"));
        String shortName = normalizeSearchText(game.getString("shortName"));
        if ((!id.isBlank() && request.contains(id)) || (!name.isBlank() && request.contains(name))
                || (!shortName.isBlank() && request.contains(shortName))) return true;
        return switch (id) {
            case "league-of-legends" -> request.contains("lmht") || request.contains("lol") || request.contains("league");
            case "lien-quan" -> request.contains("lien quan") || request.contains("aov");
            case "free-fire" -> request.contains("free fire") || request.matches(".*\\bff\\b.*");
            case "valorant" -> request.contains("valorant") || request.matches(".*\\bval\\b.*");
            default -> false;
        };
    }

    private String findRequestedValue(String request, List<String> values) {
        return values.stream().filter(value -> request.contains(normalizeSearchText(value)))
                .max((a, b) -> Integer.compare(a.length(), b.length())).orElse(null);
    }

    private int extractMinimumAvailableSlots(String request) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:con|it nhat|toi thieu)\\s*(\\d+)\\s*(?:cho|slot|nguoi)")
                .matcher(request);
        if (!matcher.find()) return 1;
        try {
            return Math.max(1, Math.min(50, Integer.parseInt(matcher.group(1))));
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private boolean isCompatibleValue(String actual, String requested, String... compatibleValues) {
        String normalizedActual = normalizeSearchText(actual);
        if (normalizedActual.isBlank()) return false;
        if (normalizedActual.contains(normalizeSearchText(requested))) return true;
        for (String compatible : compatibleValues) {
            if (normalizedActual.contains(normalizeSearchText(compatible))) return true;
        }
        return false;
    }

    private boolean isRankCompatible(String actual, String requested) {
        String normalizedActual = normalizeSearchText(actual);
        if (normalizedActual.contains("all ranks") || normalizedActual.contains("tat ca rank")) return true;
        if (normalizedActual.contains(normalizeSearchText(requested))) return true;
        return ("kim cuong".equals(requested) && normalizedActual.contains("diamond"))
                || ("bach kim".equals(requested) && normalizedActual.contains("platinum"))
                || ("bac".equals(requested) && normalizedActual.contains("silver"))
                || ("dong".equals(requested) && normalizedActual.contains("bronze"))
                || ("cao thu".equals(requested) && normalizedActual.contains("master"))
                || ("thach dau".equals(requested) && normalizedActual.contains("challenger"));
    }

    private String normalizeSearchText(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").toLowerCase().replace('\u0111', 'd').trim();
    }

    public List<Map<String, Object>> getMessages(String channelId, String before, int requestedLimit) {
        return getMessages(channelId, before, requestedLimit, null);
    }

    public List<Map<String, Object>> getMessages(
            String channelId, String before, int requestedLimit, UserPrincipal user) {
        Document channel = requireMessageableChannel(channelId);
        requireMessageAccess(channel, user);
        Query query = Query.query(Criteria.where("channelId").is(channel.getString("id")));
        if (before != null && !before.isBlank()) {
            try {
                query.addCriteria(Criteria.where("createdAt").lt(Instant.parse(before)));
            } catch (DateTimeParseException ex) {
                throw new BadRequestException("before must be a valid ISO-8601 timestamp");
            }
        }
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        query.with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(limit);
        List<Map<String, Object>> messages = find(query, MESSAGES);
        Collections.reverse(messages);
        return messages;
    }

    public Map<String, Object> sendMessage(String channelId, SendMessageRequest request, UserPrincipal user) {
        Document channel = requireMessageableChannel(channelId);
        requireMessageAccess(channel, user);
        String content = request.content() == null ? "" : request.content().trim();
        String imageUrl = sanitizeChatImageUrl(request.imageUrl());
        if (content.isEmpty() && imageUrl == null) {
            throw new BadRequestException("Vui lòng nhập nội dung hoặc chọn ảnh để gửi");
        }
        if (!content.isEmpty()) {
            contentModerationService.enforceCleanContent(content, user.getUsername(), "CHAT_MESSAGE", "Chat phòng Voice");
        }
        Instant now = Instant.now();
        Document message = new Document()
                .append("id", "msg_" + shortId())
                .append("gameId", channel.getString("gameId"))
                .append("channelId", channelId)
                .append("authorId", user.getId())
                .append("authorUsername", user.getUsername())
                .append("content", content)
                .append("imageUrl", imageUrl)
                .append("createdAt", now)
                .append("editedAt", null);
        mongoTemplate.insert(message, MESSAGES);
        return publicDocument(message);
    }

    private String sanitizeChatImageUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        Matcher matcher = CHAT_IMAGE_DATA_URL.matcher(trimmed);
        if (!matcher.matches()) {
            throw new BadRequestException("Định dạng ảnh không hợp lệ (chỉ hỗ trợ PNG, JPG, WEBP, GIF)");
        }
        String base64Part = matcher.group(2);
        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(base64Part);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Dữ liệu ảnh base64 không hợp lệ");
        }
        if (decoded.length == 0 || decoded.length > MAX_CHAT_IMAGE_BYTES) {
            throw new BadRequestException("Ảnh vượt quá giới hạn 300KB");
        }
        return trimmed;
    }

    public Map<String, Object> updateMessage(String messageId, UpdateMessageRequest request, UserPrincipal user) {
        Document message = findOne(MESSAGES, "id", messageId, "Message not found");
        if (!user.getId().equals(message.getString("authorId"))) {
            throw new AccessDeniedException("Only the message author can edit this message");
        }
        Instant editedAt = Instant.now();
        String content = request.content().trim();
        contentModerationService.enforceCleanContent(content, user.getUsername(), "CHAT_MESSAGE", "Sửa tin nhắn phòng Voice");
        mongoTemplate.updateFirst(Query.query(Criteria.where("id").is(messageId)),
                new Update().set("content", content).set("editedAt", editedAt), MESSAGES);
        message.put("content", content);
        message.put("editedAt", editedAt);
        return publicDocument(message);
    }

    public void deleteMessage(String messageId, UserPrincipal user) {
        Document message = findOne(MESSAGES, "id", messageId, "Message not found");
        Document channel = findOne(CHANNELS, "id", message.getString("channelId"), "Channel not found");
        boolean isAuthor = user.getId().equals(message.getString("authorId"));
        if (!isAuthor && !canManage(channel, user)) {
            throw new AccessDeniedException("Only the author or room manager can delete this message");
        }
        mongoTemplate.remove(Query.query(Criteria.where("id").is(messageId)), MESSAGES);
    }

    public Map<String, Object> createVoiceRoom(String gameId, CreateRoomRequest request, UserPrincipal user) {
        findOne(GAME_HUBS, "id", gameId, "Game not found");
        int capacity = request.capacity() == null ? 10 : request.capacity();
        List<String> personalityTags = sanitizePersonalityTags(request.personalityTags());
        String visibility = optionalTrimmed(request.visibility());
        if (visibility == null) visibility = "Public";
        if (!ROOM_VISIBILITIES.contains(visibility)) {
            throw new BadRequestException("Unsupported room visibility");
        }
        long position = mongoTemplate.count(Query.query(Criteria.where("gameId").is(gameId)), CHANNELS) + 1;
        String rawPassword = optionalTrimmed(request.password());
        String passwordHash = rawPassword != null ? passwordEncoder.encode(rawPassword) : null;
        Document room = new Document()
                .append("id", "room_" + shortId())
                .append("gameId", gameId)
                .append("name", request.name().trim())
                .append("slug", slug(request.name()) + "-" + shortId().substring(0, 4))
                .append("type", "VOICE")
                .append("livekitRoomName", "voice_" + gameId + "_" + shortId())
                .append("ownerId", user.getId())
                .append("ownerUsername", user.getUsername())
                .append("capacity", capacity)
                .append("tag", optionalTrimmed(request.tag()))
                .append("rankRequirement", optionalTrimmed(request.rankRequirement()))
                .append("playMode", optionalTrimmed(request.playMode()))
                .append("visibility", visibility)
                .append("personalityTags", personalityTags)
                .append("description", optionalTrimmed(request.description()))
                .append("passwordHash", passwordHash)
                .append("hasPassword", passwordHash != null)
                .append("locked", false)
                .append("isDefault", false)
                .append("position", position)
                .append("createdAt", Instant.now());
        mongoTemplate.insert(room, CHANNELS);
        Map<String, Object> result = publicDocument(room);
        result.put("onlineCount", 0);
        return result;
    }

    private List<String> sanitizePersonalityTags(List<String> requestedTags) {
        if (requestedTags == null || requestedTags.isEmpty()) return List.of();
        List<String> tags = requestedTags.stream()
                .map(this::optionalTrimmed)
                .filter(tag -> tag != null && !tag.isBlank())
                .distinct()
                .toList();
        if (tags.size() > 5) {
            throw new BadRequestException("A room can have at most 5 personality tags");
        }
        if (!ROOM_PERSONALITY_TAGS.containsAll(tags)) {
            throw new BadRequestException("Unsupported room personality tag");
        }
        return tags;
    }

    private String optionalTrimmed(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public Map<String, Object> updateVoiceRoom(String roomId, UpdateRoomRequest request, UserPrincipal user) {
        Document room = requireChannel(roomId, "VOICE");
        requireManager(room, user);
        if (request.name() == null && request.capacity() == null && request.locked() == null
                && request.rankRequirement() == null && request.playMode() == null) {
            throw new BadRequestException("At least one room field must be provided");
        }
        if (request.capacity() != null) {
            long online = mongoTemplate.count(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MEMBERS);
            if (request.capacity() < online) {
                throw new BadRequestException("Capacity cannot be lower than the current online member count");
            }
        }
        Update update = new Update();
        if (request.name() != null) update.set("name", request.name().trim());
        if (request.capacity() != null) update.set("capacity", request.capacity());
        if (request.locked() != null) update.set("locked", request.locked());
        if (request.rankRequirement() != null) update.set("rankRequirement", request.rankRequirement());
        if (request.playMode() != null) update.set("playMode", request.playMode());
        update.set("updatedAt", Instant.now());
        mongoTemplate.updateFirst(Query.query(Criteria.where("id").is(roomId)), update, CHANNELS);
        return getRoom(roomId);
    }

    public void deleteVoiceRoom(String roomId, UserPrincipal user) {
        Document room = requireChannel(roomId, "VOICE");
        requireManager(room, user);
        if (Boolean.TRUE.equals(room.getBoolean("isDefault"))) {
            throw new BadRequestException("Default voice rooms cannot be deleted");
        }
        mongoTemplate.remove(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MEMBERS);
        mongoTemplate.remove(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MODERATION);
        mongoTemplate.remove(Query.query(Criteria.where("channelId").is(roomId)), MESSAGES);
        mongoTemplate.remove(Query.query(Criteria.where("id").is(roomId)), CHANNELS);
    }

    public Map<String, Object> getRoom(String roomId) {
        Document roomDocument = requireChannel(roomId, "VOICE");
        Query membersQuery = Query.query(Criteria.where("roomId").is(roomId))
                .with(Sort.by(Sort.Direction.ASC, "joinedAt"));
        List<Document> memberDocuments = mongoTemplate.find(membersQuery, Document.class, VOICE_MEMBERS);
        reconcileActiveOwner(roomDocument, memberDocuments);
        Map<String, Object> room = publicDocument(roomDocument);
        List<Map<String, Object>> members = memberDocuments.stream().map(this::publicDocument).toList();
        room.put("onlineCount", members.size());
        room.put("members", members);
        return room;
    }

    public synchronized Map<String, Object> joinVoiceRoom(String roomId, UserPrincipal user) {
        return joinVoiceRoom(roomId, null, user);
    }

    public synchronized Map<String, Object> joinVoiceRoom(String roomId, String password, UserPrincipal user) {
        Document room = requireChannel(roomId, "VOICE");
        if (Boolean.TRUE.equals(room.getBoolean("locked")) && !canManage(room, user)) {
            throw new BadRequestException("Phòng này hiện đang bị khóa");
        }
        Query currentQuery = Query.query(Criteria.where("userId").is(user.getId()));
        Document current = mongoTemplate.findOne(currentQuery, Document.class, VOICE_MEMBERS);
        if (current != null && roomId.equals(current.getString("roomId"))) {
            return getRoom(roomId);
        }
        String passwordHash = room.getString("passwordHash");
        if (passwordHash != null && !passwordHash.isBlank() && !canManage(room, user)) {
            String provided = optionalTrimmed(password);
            if (provided == null) {
                throw new BadRequestException("Phòng này yêu cầu mật khẩu");
            }
            if (!passwordEncoder.matches(provided, passwordHash)) {
                throw new BadRequestException("Mật khẩu phòng không chính xác");
            }
        }
        int capacity = room.getInteger("capacity", 10);
        long online = mongoTemplate.count(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MEMBERS);
        if (online >= capacity) {
            throw new BadRequestException("This voice room is full");
        }
        String previousRoomId = current != null ? current.getString("roomId") : null;
        mongoTemplate.remove(currentQuery, VOICE_MEMBERS);
        if (previousRoomId != null && !previousRoomId.equals(roomId)) {
            transferOwnershipIfNeeded(previousRoomId, user.getId());
            cleanupEmptyCustomVoiceRoom(previousRoomId);
        }
        Document member = new Document()
                .append("id", "presence_" + shortId())
                .append("roomId", roomId)
                .append("gameId", room.getString("gameId"))
                .append("userId", user.getId())
                .append("username", user.getUsername())
                .append("muted", false)
                .append("joinedAt", Instant.now());
        try {
            mongoTemplate.insert(member, VOICE_MEMBERS);
        } catch (DuplicateKeyException ex) {
            Document concurrentJoin = mongoTemplate.findOne(currentQuery, Document.class, VOICE_MEMBERS);
            if (concurrentJoin != null && roomId.equals(concurrentJoin.getString("roomId"))) {
                return getRoom(roomId);
            }
            throw new BadRequestException("You are already connected to a voice room");
        }
        return getRoom(roomId);
    }

    public synchronized void leaveVoiceRoom(String roomId, UserPrincipal user) {
        requireChannel(roomId, "VOICE");
        Query query = new Query(new Criteria().andOperator(
                Criteria.where("roomId").is(roomId),
                Criteria.where("userId").is(user.getId())
        ));
        mongoTemplate.remove(query, VOICE_MEMBERS);
        transferOwnershipIfNeeded(roomId, user.getId());
        cleanupEmptyCustomVoiceRoom(roomId);
    }

    public Map<String, Object> updateVoiceMember(
            String roomId, String memberUserId, UpdateVoiceMemberRequest request, UserPrincipal user) {
        Document room = requireChannel(roomId, "VOICE");
        requireManager(room, user);
        if (request.muted() == null) {
            throw new BadRequestException("muted is required");
        }
        Query query = new Query(new Criteria().andOperator(
                Criteria.where("roomId").is(roomId),
                Criteria.where("userId").is(memberUserId)
        ));
        Document member = mongoTemplate.findOne(query, Document.class, VOICE_MEMBERS);
        if (member == null) throw new ResourceNotFoundException("Voice member not found");
        if (request.muted()) {
            liveKitRoomAdminService.muteMicrophone(liveKitRoomName(room), memberUserId);
            mongoTemplate.upsert(query, new Update()
                    .set("roomId", roomId)
                    .set("userId", memberUserId)
                    .set("serverMuted", true)
                    .set("moderatedBy", user.getId())
                    .set("updatedAt", Instant.now()), VOICE_MODERATION);
            mongoTemplate.updateFirst(query, new Update().set("muted", true).set("serverMuted", true), VOICE_MEMBERS);
            member.put("muted", true);
            member.put("serverMuted", true);
        } else {
            // A moderator only removes the server restriction. The participant must unmute their own microphone.
            mongoTemplate.remove(query, VOICE_MODERATION);
            mongoTemplate.updateFirst(query, Update.update("serverMuted", false), VOICE_MEMBERS);
            member.put("serverMuted", false);
        }
        return publicDocument(member);
    }

    public synchronized void kickVoiceMember(String roomId, String memberUserId, UserPrincipal user) {
        Document room = requireChannel(roomId, "VOICE");
        requireManager(room, user);
        if (user.getId().equals(memberUserId)) {
            throw new BadRequestException("Hãy dùng chức năng rời phòng thay vì tự kick chính mình");
        }
        Query query = new Query(new Criteria().andOperator(
                Criteria.where("roomId").is(roomId),
                Criteria.where("userId").is(memberUserId)
        ));
        if (!mongoTemplate.exists(query, VOICE_MEMBERS)) {
            throw new ResourceNotFoundException("Voice member not found");
        }
        liveKitRoomAdminService.removeParticipant(liveKitRoomName(room), memberUserId);
        mongoTemplate.remove(query, VOICE_MEMBERS);
        mongoTemplate.remove(query, VOICE_MODERATION);
        transferOwnershipIfNeeded(roomId, memberUserId);
        cleanupEmptyCustomVoiceRoom(roomId);
    }

    private void transferOwnershipIfNeeded(String roomId, String departingUserId) {
        if (roomId == null || roomId.isBlank() || departingUserId == null || departingUserId.isBlank()) {
            return;
        }
        Document room = mongoTemplate.findOne(Query.query(Criteria.where("id").is(roomId)), Document.class, CHANNELS);
        if (room == null
                || !"VOICE".equals(room.getString("type"))
                || !departingUserId.equals(room.getString("ownerId"))) {
            return;
        }

        Query nextOwnerQuery = Query.query(Criteria.where("roomId").is(roomId))
                .with(Sort.by(Sort.Direction.ASC, "joinedAt"));
        Document nextOwner = mongoTemplate.findOne(nextOwnerQuery, Document.class, VOICE_MEMBERS);
        if (nextOwner == null) {
            return;
        }

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("id").is(roomId).and("ownerId").is(departingUserId)),
                new Update()
                        .set("ownerId", nextOwner.getString("userId"))
                        .set("ownerUsername", nextOwner.getString("username"))
                        .set("updatedAt", Instant.now()),
                CHANNELS);
    }

    private void reconcileActiveOwner(Document room, List<Document> members) {
        if (room == null
                || members == null
                || members.isEmpty()) {
            return;
        }
        String ownerId = room.getString("ownerId");
        boolean ownerPresent = members.stream().anyMatch(member -> ownerId != null && ownerId.equals(member.getString("userId")));
        if (ownerPresent) {
            return;
        }
        Document nextOwner = members.get(0);
        String nextOwnerId = nextOwner.getString("userId");
        String nextOwnerUsername = nextOwner.getString("username");
        if (nextOwnerId == null || nextOwnerId.isBlank()) {
            return;
        }
        Query ownerQuery = Query.query(Criteria.where("id").is(room.getString("id")));
        if (ownerId != null) {
            ownerQuery.addCriteria(Criteria.where("ownerId").is(ownerId));
        }
        mongoTemplate.updateFirst(ownerQuery, new Update()
                .set("ownerId", nextOwnerId)
                .set("ownerUsername", nextOwnerUsername)
                .set("updatedAt", Instant.now()), CHANNELS);
        room.put("ownerId", nextOwnerId);
        room.put("ownerUsername", nextOwnerUsername);
    }

    private void cleanupEmptyCustomVoiceRoom(String roomId) {
        if (roomId == null || roomId.isBlank()) {
            return;
        }
        Document room = mongoTemplate.findOne(Query.query(Criteria.where("id").is(roomId)), Document.class, CHANNELS);
        if (room == null || !"VOICE".equals(room.getString("type")) || Boolean.TRUE.equals(room.getBoolean("isDefault"))) {
            return;
        }
        long remaining = mongoTemplate.count(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MEMBERS);
        if (remaining == 0) {
            mongoTemplate.remove(Query.query(Criteria.where("roomId").is(roomId)), VOICE_MODERATION);
            mongoTemplate.remove(Query.query(Criteria.where("channelId").is(roomId)), MESSAGES);
            mongoTemplate.remove(Query.query(Criteria.where("id").is(roomId)), CHANNELS);
        }
    }

    private Document requireMessageableChannel(String channelId) {
        Document channel = findOne(CHANNELS, "id", channelId, "Channel not found");
        String type = channel.getString("type");
        if (!"TEXT".equals(type) && !"VOICE".equals(type)) {
            throw new BadRequestException("Channel does not support messages");
        }
        return channel;
    }

    private void requireMessageAccess(Document channel, UserPrincipal user) {
        if (!"VOICE".equals(channel.getString("type"))) {
            return;
        }
        boolean locked = Boolean.TRUE.equals(channel.getBoolean("locked"));
        String passwordHash = channel.getString("passwordHash");
        boolean hasPassword = passwordHash != null && !passwordHash.isBlank();
        if (!locked && !hasPassword) {
            return;
        }
        if (user == null) {
            throw new AccessDeniedException("Bạn cần tham gia phòng Voice để xem hoặc gửi tin nhắn.");
        }
        if (canManage(channel, user)) {
            return;
        }
        boolean isMember = mongoTemplate.exists(Query.query(new Criteria().andOperator(
                Criteria.where("roomId").is(channel.getString("id")),
                Criteria.where("userId").is(user.getId())
        )), VOICE_MEMBERS);
        if (!isMember) {
            throw new AccessDeniedException("Bạn cần tham gia phòng Voice để xem hoặc gửi tin nhắn.");
        }
    }

    private String liveKitRoomName(Document room) {
        return LiveKitRoomNames.resolve(room);
    }

    private Document requireChannel(String channelId, String expectedType) {
        Document channel = findOne(CHANNELS, "id", channelId, "Channel not found");
        if (!expectedType.equals(channel.getString("type"))) {
            throw new BadRequestException("Channel is not a " + expectedType.toLowerCase() + " channel");
        }
        return channel;
    }

    private void requireManager(Document room, UserPrincipal user) {
        if (!canManage(room, user)) {
            throw new AccessDeniedException("Only the room owner, moderator or admin can manage this room");
        }
    }

    private boolean canManage(Document room, UserPrincipal user) {
        boolean privileged = user.getAuthorities().stream().anyMatch(authority ->
                "ROLE_ADMIN".equals(authority.getAuthority()) || "ROLE_MODERATOR".equals(authority.getAuthority()));
        String ownerUsername = room.getString("ownerUsername");
        return privileged
                || user.getId().equals(room.getString("ownerId"))
                || (ownerUsername != null && user.getUsername().equalsIgnoreCase(ownerUsername));
    }

    private Document findOne(String collection, String field, Object value, String error) {
        Document document = mongoTemplate.findOne(Query.query(Criteria.where(field).is(value)), Document.class, collection);
        if (document == null) throw new ResourceNotFoundException(error);
        return document;
    }

    private List<Map<String, Object>> find(Query query, String collection) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Document document : mongoTemplate.find(query, Document.class, collection)) {
            result.add(publicDocument(document));
        }
        return result;
    }

    private Map<String, Object> publicDocument(Document document) {
        Map<String, Object> copy = new LinkedHashMap<>(document);
        copy.remove("_id");
        Object rawHash = copy.remove("passwordHash");
        if ("VOICE".equals(copy.get("type"))) {
            copy.put("hasPassword", rawHash instanceof String s && !s.isBlank());
        }
        return copy;
    }

    private String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private String slug(String value) {
        String result = value.trim().toLowerCase()
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        return result.isBlank() ? "voice-room" : result;
    }
}
