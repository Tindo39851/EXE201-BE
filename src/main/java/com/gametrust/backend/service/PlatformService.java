package com.gametrust.backend.service;

import com.gametrust.backend.dto.platform.PlatformRequests.CreatePostRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.CreateReportRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.CreateReviewRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.MatchmakingRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.TournamentRegistrationRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.UpdateSquadProfileRequest;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.exception.ResourceNotFoundException;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.gametrust.backend.config.OpenAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class PlatformService {

    private static final Logger log = LoggerFactory.getLogger(PlatformService.class);
    private static final Set<String> ROOM_SEARCH_STOP_WORDS = Set.of(
            "toi", "muon", "tim", "phong", "choi", "voi", "mot", "nhung", "cac",
            "co", "la", "va", "de", "cho", "cua", "minh", "nao", "kieu"
    );

    private final MongoTemplate mongoTemplate;
    private final OpenAiProperties openAiProperties;
    private final RestClient restClient;
    private final SocialFeedEventService socialFeedEvents;

    public PlatformService(
            MongoTemplate mongoTemplate,
            OpenAiProperties openAiProperties,
            RestClient.Builder restClientBuilder,
            SocialFeedEventService socialFeedEvents) {
        this.mongoTemplate = mongoTemplate;
        this.openAiProperties = openAiProperties;
        this.restClient = restClientBuilder.baseUrl(openAiProperties.getBaseUrl()).build();
        this.socialFeedEvents = socialFeedEvents;
    }

    private String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    public Map<String, Object> getMySquadProfile(String username) {
        if (username == null || username.isBlank()) {
            throw new BadRequestException("Vui lòng đăng nhập để xem hồ sơ");
        }
        Document profile = mongoTemplate.findOne(
                Query.query(Criteria.where("username").is(username)),
                Document.class,
                "player_profiles"
        );
        if (profile != null) {
            return publicDocument(profile);
        }

        Document userDoc = mongoTemplate.findOne(
                Query.query(Criteria.where("username").is(username)),
                Document.class,
                "users"
        );
        boolean isPremium = userDoc != null && Boolean.TRUE.equals(userDoc.getBoolean("isPremium"));
        double repScore = (userDoc != null && userDoc.get("reputationScore") != null)
                ? ((Number) userDoc.get("reputationScore")).doubleValue() : 98.0;

        Map<String, Object> defaultProfile = new LinkedHashMap<>();
        defaultProfile.put("id", userDoc != null ? "p_" + userDoc.getString("id") : "p_" + username);
        defaultProfile.put("username", username);
        defaultProfile.put("initial", username.substring(0, 1).toUpperCase());
        defaultProfile.put("game", "Valorant");
        defaultProfile.put("rank", "Chưa xếp hạng");
        defaultProfile.put("status", "LFG");
        defaultProfile.put("description", "Đang tìm đồng đội leo rank cùng GameTrust!");
        defaultProfile.put("roles", List.of("Flex"));
        defaultProfile.put("repScore", repScore);
        defaultProfile.put("winRate", "60%");
        defaultProfile.put("matches", 12);
        defaultProfile.put("accentColor", isPremium ? "yellow" : "cyan");
        defaultProfile.put("micAvailable", true);
        defaultProfile.put("timezone", "VN");
        defaultProfile.put("isPremium", isPremium);
        defaultProfile.put("isRealUser", true);
        return defaultProfile;
    }

    public Map<String, Object> updateMySquadProfile(UpdateSquadProfileRequest request, String username) {
        if (username == null || username.isBlank()) {
            throw new BadRequestException("Vui lòng đăng nhập để cập nhật hồ sơ");
        }
        Document userDoc = mongoTemplate.findOne(
                Query.query(Criteria.where("username").is(username)),
                Document.class,
                "users"
        );
        if (userDoc == null) {
            throw new BadRequestException("Không tìm thấy thông tin tài khoản");
        }

        String userId = userDoc.getString("id");
        boolean isPremium = Boolean.TRUE.equals(userDoc.getBoolean("isPremium"));
        double repScore = userDoc.get("reputationScore") != null
                ? ((Number) userDoc.get("reputationScore")).doubleValue() : 98.0;

        Document doc = mongoTemplate.findOne(
                Query.query(new Criteria().orOperator(
                        Criteria.where("userId").is(userId),
                        Criteria.where("username").is(username)
                )),
                Document.class,
                "player_profiles"
        );

        boolean isNew = (doc == null);
        if (isNew) {
            doc = new Document();
            doc.put("id", "p_" + (userId != null ? userId : username));
            doc.put("userId", userId);
            doc.put("username", username);
            doc.put("initial", username.substring(0, 1).toUpperCase());
            doc.put("repScore", repScore);
            doc.put("matches", 24);
            doc.put("winRate", "65%");
            doc.put("createdAt", Instant.now());
        }

        if (request.game() != null && !request.game().isBlank()) doc.put("game", request.game().trim());
        if (request.rank() != null && !request.rank().isBlank()) doc.put("rank", request.rank().trim());
        if (request.roles() != null && !request.roles().isEmpty()) doc.put("roles", request.roles());
        if (request.region() != null && !request.region().isBlank()) {
            doc.put("timezone", request.region().trim());
            doc.put("region", request.region().trim());
        }
        if (request.micAvailable() != null) doc.put("micAvailable", request.micAvailable());
        if (request.bio() != null && !request.bio().isBlank()) doc.put("description", request.bio().trim());
        if (request.lookingForSquad() != null) {
            doc.put("status", request.lookingForSquad() ? "LFG" : "Online");
        }

        doc.put("isPremium", isPremium);
        doc.put("accentColor", isPremium ? "yellow" : "cyan");
        doc.put("isRealUser", true);
        doc.put("updatedAt", Instant.now());

        if (isNew) {
            mongoTemplate.insert(doc, "player_profiles");
        } else {
            mongoTemplate.save(doc, "player_profiles");
        }

        return publicDocument(doc);
    }

    public List<Map<String, Object>> getPlayers(String game, String rank, String role, String region, Boolean micRequired, String currentUsername) {
        Query query = new Query();
        if (currentUsername != null && !currentUsername.isBlank()) {
            query.addCriteria(Criteria.where("username").ne(currentUsername));
        }
        addExactFilter(query, "game", game);
        addExactFilter(query, "rank", rank);
        addExactFilter(query, "roles", role);
        addExactFilter(query, "timezone", region);
        if (micRequired != null && micRequired) {
            query.addCriteria(Criteria.where("micAvailable").is(true));
        }
        // Ưu tiên: isRealUser DESC, isPremium DESC, repScore DESC
        query.with(Sort.by(Sort.Direction.DESC, "isRealUser")
                .and(Sort.by(Sort.Direction.DESC, "isPremium"))
                .and(Sort.by(Sort.Direction.DESC, "repScore")));
        return find(query, "player_profiles");
    }

    public Map<String, Object> matchmake(MatchmakingRequest request, String username) {
        String rawGame = request.gameId() != null ? request.gameId().toLowerCase() : "valorant";
        String normalizedGame = rawGame.contains("val") ? "valorant" :
                (rawGame.contains("lol") || rawGame.contains("league") ? "league-of-legends" : rawGame);

        // 1. Tìm phòng voice đang mở cho tựa game này và còn chỗ
        Query roomQuery = Query.query(Criteria.where("type").is("VOICE")
                .and("locked").is(false)
                .and("gameId").regex(Pattern.compile("^" + Pattern.quote(normalizedGame) + "$", Pattern.CASE_INSENSITIVE)));

        List<Document> availableRooms = mongoTemplate.find(roomQuery, Document.class, "community_channels");
        Document selectedRoom = null;
        for (Document r : availableRooms) {
            String rId = r.getString("id");
            long online = mongoTemplate.count(Query.query(Criteria.where("roomId").is(rId)), "voice_room_members");
            int capacity = r.getInteger("capacity", 5);
            if (online < capacity) {
                selectedRoom = r;
                break;
            }
        }

        // 2. Nếu không có phòng nào còn chỗ, tự động tạo phòng mới cho Squad
        if (selectedRoom == null) {
            String newRoomId = "room_squad_" + shortId();
            selectedRoom = new Document()
                    .append("id", newRoomId)
                    .append("gameId", normalizedGame)
                    .append("name", "⚡ " + request.primaryRole() + " Squad - " + request.rank())
                    .append("slug", "squad-" + newRoomId)
                    .append("type", "VOICE")
                    .append("livekitRoomName", "voice_" + normalizedGame + "_" + newRoomId)
                    .append("ownerId", username != null ? username : "guest")
                    .append("ownerUsername", username != null ? username : "guest")
                    .append("capacity", 5)
                    .append("locked", false)
                    .append("isDefault", false)
                    .append("position", 99L)
                    .append("createdAt", Instant.now());
            mongoTemplate.insert(selectedRoom, "community_channels");
        }

        String actualRoomId = selectedRoom.getString("id");
        String actualRoomName = selectedRoom.getString("name");

        return doc(
                "lobbyId", actualRoomId,
                "roomId", actualRoomId,
                "game", normalizedGame,
                "roomName", actualRoomName,
                "voiceChannelUrl", "/voice-lounges?joinRoom=" + actualRoomId,
                "status", "MATCHED"
        );
    }

    public Map<String, Object> invitePlayer(String playerId, String roomId, String username) {
        Document target = mongoTemplate.findOne(
                Query.query(new Criteria().orOperator(
                        Criteria.where("id").is(playerId),
                        Criteria.where("username").is(playerId)
                )),
                Document.class,
                "player_profiles"
        );
        String recipientUsername = target != null ? target.getString("username") : playerId;
        if (username != null && (username.equalsIgnoreCase(recipientUsername) || username.equalsIgnoreCase(playerId))) {
            throw new BadRequestException("Bạn không thể tự gửi lời mời cho chính mình.");
        }

        String id = "inv_" + shortId();
        Map<String, Object> invite = doc(
                "id", id,
                "playerId", playerId,
                "recipientUsername", recipientUsername,
                "invitedBy", username,
                "roomId", roomId,
                "status", "PENDING",
                "createdAt", Instant.now()
        );
        mongoTemplate.insert(invite, "player_invites");
        return doc("success", true, "message", "Đã gửi lời mời tới " + recipientUsername, "id", id, "roomId", roomId);
    }

    public List<Map<String, Object>> getMyInvites(String username) {
        Query query = new Query();
        query.addCriteria(new Criteria().orOperator(
                Criteria.where("recipientUsername").regex(Pattern.compile("^" + Pattern.quote(username) + "$", Pattern.CASE_INSENSITIVE)),
                Criteria.where("playerId").regex(Pattern.compile("^" + Pattern.quote(username) + "$", Pattern.CASE_INSENSITIVE)),
                Criteria.where("invitedBy").is(username)
        ));
        query.with(Sort.by(Sort.Direction.DESC, "createdAt"));
        return find(query, "player_invites");
    }

    public Map<String, Object> respondToInvite(String inviteId, boolean accept, String username) {
        Document invite = findOne("player_invites", "id", inviteId, "Invite not found");
        String currentStatus = invite.getString("status");
        if (currentStatus != null && !"PENDING".equalsIgnoreCase(currentStatus)) {
            throw new BadRequestException("Lời mời này đã được xử lý trước đó.");
        }
        String recipient = (String) invite.get("recipientUsername");
        if (recipient == null) recipient = (String) invite.get("playerId");
        String inviter = (String) invite.get("invitedBy");

        boolean isRecipient = username != null && username.equalsIgnoreCase(recipient);
        boolean isInviter = username != null && username.equalsIgnoreCase(inviter);
        if (!isRecipient && !isInviter) {
            throw new BadRequestException("Bạn không có quyền xử lý lời mời này.");
        }
        if (accept && !isRecipient) {
            throw new BadRequestException("Chỉ người được mời mới có thể chấp nhận lời mời này.");
        }

        String nextStatus = accept ? "ACCEPTED" : (isRecipient ? "DECLINED" : "CANCELLED");
        String responseMessage = accept
                ? "Đã chấp nhận lời mời! Đang vào phòng đội."
                : (isRecipient ? "Đã từ chối lời mời." : "Đã hủy lời mời.");

        Query query = Query.query(Criteria.where("id").is(inviteId));
        Update update = new Update().set("status", nextStatus).set("updatedAt", Instant.now());
        mongoTemplate.updateFirst(query, update, "player_invites");
        String roomId = (String) invite.get("roomId");
        return doc(
                "success", true,
                "message", responseMessage,
                "roomId", roomId,
                "status", nextStatus
        );
    }

    public List<Map<String, Object>> getTournaments(String status, String game) {
        Query query = new Query();
        addExactFilter(query, "status", status);
        addExactFilter(query, "game", game);
        List<Map<String, Object>> list = find(query, "tournaments");
        for (Map<String, Object> t : list) {
            // Chuẩn hóa 2 schema cũ và mới để client đọc trường nào cũng có giá trị
            if (!t.containsKey("title") && t.containsKey("name")) t.put("title", t.get("name"));
            if (!t.containsKey("name") && t.containsKey("title")) t.put("name", t.get("title"));
            if (!t.containsKey("prizePool") && t.containsKey("prize")) t.put("prizePool", t.get("prize"));
            if (!t.containsKey("prize") && t.containsKey("prizePool")) t.put("prize", t.get("prizePool"));
            if (!t.containsKey("startDate") && t.containsKey("countdown")) t.put("startDate", t.get("countdown"));
            if (!t.containsKey("countdown") && t.containsKey("startDate")) t.put("countdown", t.get("startDate"));
        }
        return list;
    }

    public Map<String, Object> getTournament(String id) {
        Map<String, Object> t = publicDocument(findOne("tournaments", "id", id, "Tournament not found"));
        if (!t.containsKey("title") && t.containsKey("name")) t.put("title", t.get("name"));
        if (!t.containsKey("name") && t.containsKey("title")) t.put("name", t.get("title"));
        if (!t.containsKey("prizePool") && t.containsKey("prize")) t.put("prizePool", t.get("prize"));
        if (!t.containsKey("prize") && t.containsKey("prizePool")) t.put("prize", t.get("prizePool"));
        return t;
    }

    public List<Map<String, Object>> getBracket(String tournamentId) {
        findOne("tournaments", "id", tournamentId, "Tournament not found");
        Query query = Query.query(Criteria.where("tournamentId").is(tournamentId));
        List<Map<String, Object>> bracket = find(query, "tournament_brackets");
        bracket.forEach(node -> node.remove("tournamentId"));
        return bracket;
    }

    public Map<String, Object> createTournament(Map<String, Object> payload) {
        String id = "tourn_" + UUID.randomUUID().toString().substring(0, 8);
        String title = (String) payload.getOrDefault("title", payload.getOrDefault("name", "New Esports Tournament"));
        String prize = (String) payload.getOrDefault("prizePool", payload.getOrDefault("prize", "$1,000 USD"));
        int maxTeams = payload.get("maxTeams") != null ? ((Number) payload.get("maxTeams")).intValue() : 16;
        String startDate = (String) payload.getOrDefault("startDate", payload.getOrDefault("countdown", "TBD"));

        Document doc = new Document();
        doc.put("id", id);
        doc.put("title", title);
        doc.put("name", title); // Schema cũ
        doc.put("game", payload.getOrDefault("game", "VALORANT"));
        doc.put("format", payload.getOrDefault("format", "5v5 Single Elimination"));
        doc.put("prizePool", prize);
        doc.put("prize", prize); // Schema cũ
        doc.put("maxTeams", maxTeams);
        doc.put("teams", "0 / " + maxTeams); // Schema cũ
        doc.put("registeredTeams", 0);
        doc.put("status", payload.getOrDefault("status", "UPCOMING"));
        doc.put("startDate", startDate);
        doc.put("countdown", startDate); // Schema cũ
        doc.put("bannerUrl", payload.getOrDefault("bannerUrl", "https://images.unsplash.com/photo-1542751371-adc38448a05e?auto=format&fit=crop&w=800&q=80"));
        doc.put("createdAt", Instant.now());
        mongoTemplate.insert(doc, "tournaments");
        return publicDocument(doc);
    }

    public Map<String, Object> updateTournamentStatus(String id, String status) {
        Document found = findOne("tournaments", "id", id, "Tournament not found");
        Query q = Query.query(Criteria.where("id").is(id));
        Update u = Update.update("status", status.toUpperCase());
        mongoTemplate.updateFirst(q, u, "tournaments");
        found.put("status", status.toUpperCase());
        return publicDocument(found);
    }

    public void deleteTournament(String id) {
        findOne("tournaments", "id", id, "Tournament not found");
        mongoTemplate.remove(Query.query(Criteria.where("id").is(id)), "tournaments");
        mongoTemplate.remove(Query.query(Criteria.where("tournamentId").is(id)), "tournament_registrations");
        mongoTemplate.remove(Query.query(Criteria.where("tournamentId").is(id)), "tournament_brackets");
    }

    public Map<String, Object> registerTournament(String tournamentId, TournamentRegistrationRequest request, String username) {
        Document tournament = findOne("tournaments", "id", tournamentId, "Tournament not found");
        String status = tournament.getString("status");
        if (status != null && (status.equalsIgnoreCase("COMPLETED") || status.equalsIgnoreCase("CANCELLED"))) {
            throw new BadRequestException("Giải đấu đã ở trạng thái " + status + " và không còn tiếp nhận đăng ký mới.");
        }

        int maxTeams = tournament.getInteger("maxTeams", 16);
        int currentRegistered = tournament.getInteger("registeredTeams", 0);
        if (currentRegistered >= maxTeams) {
            throw new BadRequestException("Giải đấu đã đạt giới hạn tối đa số đội tham gia (" + maxTeams + " đội).");
        }

        mongoTemplate.insert(doc(
                "tournamentId", tournamentId,
                "teamName", request.teamName(),
                "captainDiscord", request.captainDiscord(),
                "registeredBy", username,
                "status", "CONFIRMED",
                "createdAt", Instant.now()
        ), "tournament_registrations");

        int updatedCount = currentRegistered + 1;
        Query tq = Query.query(Criteria.where("id").is(tournamentId));
        Update tu = new Update().set("registeredTeams", updatedCount).set("teams", updatedCount + " / " + maxTeams);
        mongoTemplate.updateFirst(tq, tu, "tournaments");

        return doc("success", true, "message", "Squad successfully registered for tournament");
    }

    public List<Map<String, Object>> getMyTournaments(String username) {
        Query query = Query.query(Criteria.where("registeredBy").is(username));
        query.with(Sort.by(Sort.Direction.DESC, "createdAt"));
        return find(query, "tournament_registrations");
    }

    public List<Map<String, Object>> getClans(String tier, String region) {
        Query query = new Query();
        addExactFilter(query, "tier", tier);
        addExactFilter(query, "region", region);
        query.with(Sort.by(Sort.Direction.DESC, "rating"));
        return find(query, "clans");
    }

    public Map<String, Object> getClan(int id) {
        return publicDocument(findOne("clans", "id", id, "Clan not found"));
    }

    public void deleteClan(String id) {
        Query q = new Query();
        try {
            int intId = Integer.parseInt(id);
            q.addCriteria(new Criteria().orOperator(Criteria.where("id").is(intId), Criteria.where("id").is(id)));
        } catch (NumberFormatException e) {
            q.addCriteria(Criteria.where("id").is(id));
        }
        mongoTemplate.remove(q, "clans");
    }

    public Map<String, Object> requestJoinClan(int clanId, String username) {
        findOne("clans", "id", clanId, "Clan not found");
        mongoTemplate.insert(doc(
                "clanId", clanId,
                "username", username,
                "status", "PENDING",
                "createdAt", Instant.now()
        ), "clan_join_requests");
        return doc("success", true, "message", "Membership application submitted successfully");
    }

    public Map<String, Object> getMetrics() {
        return publicDocument(findOne("reputation_metrics", "id", "platform", "Metrics not found"));
    }

    public List<Map<String, Object>> getReports() {
        return find(new Query(), "reputation_reports");
    }

    public List<Map<String, Object>> getReviews() {
        return find(new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")), "reputation_reviews");
    }

    public Map<String, Object> createReview(CreateReviewRequest request, String author) {
        String id = "rev_" + UUID.randomUUID().toString().substring(0, 8);
        int stars = Math.min(5, Math.max(1, request.stars() <= 0 ? 5 : request.stars()));
        String badge = request.badge() != null && !request.badge().isBlank() ? request.badge() : "Team Player";
        String badgeColor = stars >= 5 ? "cyan" : stars >= 4 ? "green" : "magenta";

        Map<String, Object> review = doc(
                "id", id,
                "user", request.user().trim().toUpperCase(),
                "stars", stars,
                "quote", request.quote().trim(),
                "author", author,
                "time", "Just now",
                "badge", badge,
                "badgeColor", badgeColor,
                "createdAt", Instant.now()
        );
        mongoTemplate.insert(review, "reputation_reviews");
        review.remove("createdAt");
        return review;
    }

    public Map<String, Object> createReport(CreateReportRequest request, String reporter) {
        String id = "#RPT_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String type = request.type().trim().toUpperCase();
        String badgeColor = "TOXICITY".equals(type) || "CHEATING".equals(type) ? "red" : "yellow";

        Map<String, Object> report = doc(
                "id", id,
                "type", type,
                "user", request.user().trim().toUpperCase(),
                "reason", request.reason() != null ? request.reason().trim() : "",
                "status", "PENDING",
                "badgeColor", badgeColor,
                "reporter", reporter,
                "createdAt", Instant.now()
        );
        mongoTemplate.insert(report, "reputation_reports");
        report.remove("createdAt");
        return report;
    }

    public Map<String, Object> resolveReport(String reportId, String action) {
        Document found = findOne("reputation_reports", "id", reportId, "Report not found");
        String currentStatus = found.getString("status");
        if (!"PENDING".equalsIgnoreCase(currentStatus)) {
            throw new BadRequestException("Báo cáo vi phạm này đã được xử lý trước đó (trạng thái: " + currentStatus + ")");
        }

        String reportedUser = found.getString("user");
        String resolutionNote;

        if ("BAN".equalsIgnoreCase(action)) {
            resolutionNote = "Account Suspended";
        } else {
            resolutionNote = "Penalized (-20 REP)";
        }

        // Atomically chuyển trạng thái report từ PENDING -> RESOLVED
        Query rq = Query.query(new Criteria().andOperator(
                Criteria.where("id").is(reportId),
                Criteria.where("status").is("PENDING")
        ));
        Update ru = new Update().set("status", "RESOLVED").set("resolution", resolutionNote);
        var updateResult = mongoTemplate.updateFirst(rq, ru, "reputation_reports");
        if (updateResult.getModifiedCount() == 0) {
            throw new BadRequestException("Báo cáo vi phạm này đã được xử lý bởi một phiên khác.");
        }

        // Thi hành án phạt
        Query uq = Query.query(Criteria.where("username").regex("^" + Pattern.quote(reportedUser) + "$", "i"));
        if ("BAN".equalsIgnoreCase(action)) {
            mongoTemplate.updateFirst(uq, new Update().set("isActive", false).set("active", false), "users");
        } else {
            Document userDoc = mongoTemplate.findOne(uq, Document.class, "users");
            if (userDoc != null) {
                int currentScore = userDoc.getInteger("reputationScore", 100);
                int newScore = Math.max(0, currentScore - 20); // Đảm bảo điểm không âm
                mongoTemplate.updateFirst(uq, new Update().set("reputationScore", newScore), "users");
            }
        }

        found.put("status", "RESOLVED");
        found.put("resolution", resolutionNote);
        return publicDocument(found);
    }

    public Map<String, Object> dismissReport(String reportId) {
        Document found = findOne("reputation_reports", "id", reportId, "Report not found");
        String currentStatus = found.getString("status");
        if (!"PENDING".equalsIgnoreCase(currentStatus)) {
            throw new BadRequestException("Báo cáo vi phạm này đã được xử lý trước đó (trạng thái: " + currentStatus + ")");
        }

        Query rq = Query.query(new Criteria().andOperator(
                Criteria.where("id").is(reportId),
                Criteria.where("status").is("PENDING")
        ));
        Update ru = new Update().set("status", "DISMISSED").set("resolution", "Dismissed (No violation)");
        var updateResult = mongoTemplate.updateFirst(rq, ru, "reputation_reports");
        if (updateResult.getModifiedCount() == 0) {
            throw new BadRequestException("Báo cáo vi phạm này đã được xử lý bởi một phiên khác.");
        }

        found.put("status", "DISMISSED");
        found.put("resolution", "Dismissed (No violation)");
        return publicDocument(found);
    }

    public List<Map<String, Object>> getTopPlayers() {
        return find(new Query().with(Sort.by(Sort.Direction.ASC, "rank")), "top_rep_players");
    }

    public List<Map<String, Object>> getPosts(String category, String currentUserId) {
        Query query = new Query();
        if (hasFilter(category)) {
            query.addCriteria(Criteria.where("tag").regex(Pattern.compile(Pattern.quote(category), Pattern.CASE_INSENSITIVE)));
        }
        query.with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(30);
        List<Document> rawPosts = mongoTemplate.find(query, Document.class, "social_posts");
        if (rawPosts.isEmpty()) {
            return List.of();
        }

        Instant now = Instant.now();
        List<Map<String, Object>> posts = new ArrayList<>(rawPosts.size());
        List<String> postIds = new ArrayList<>(rawPosts.size());
        for (Document doc : rawPosts) {
            Instant createdAt = extractInstant(doc.get("createdAt"));
            Map<String, Object> post = publicDocument(doc);
            String postId = String.valueOf(post.get("id"));
            postIds.add(postId);

            if (createdAt != null) {
                post.put("createdAt", createdAt.toString());
                post.put("time", formatRelativeTime(createdAt, now, String.valueOf(post.getOrDefault("time", ""))));
            }
            if ("NOW".equalsIgnoreCase(String.valueOf(post.get("timezone")))) {
                post.put("timezone", "");
            }
            if ("Active".equalsIgnoreCase(String.valueOf(post.get("game")))) {
                post.put("game", "");
            }
            posts.add(post);
        }

        Query likesQuery = Query.query(Criteria.where("postId").in(postIds));
        likesQuery.fields().include("postId").include("_id");
        List<Document> likeDocs = mongoTemplate.find(likesQuery, Document.class, "social_post_likes");
        Map<String, Long> likeCounts = new HashMap<>();
        Set<String> likeDocIds = new HashSet<>();
        for (Document likeDoc : likeDocs) {
            String pid = likeDoc.getString("postId");
            if (pid != null) {
                likeCounts.merge(pid, 1L, Long::sum);
            }
            Object idObj = likeDoc.get("_id");
            if (idObj != null) {
                likeDocIds.add(String.valueOf(idObj));
            }
        }

        Query commentsQuery = Query.query(Criteria.where("postId").in(postIds));
        commentsQuery.fields().include("postId");
        List<Document> commentDocs = mongoTemplate.find(commentsQuery, Document.class, "social_post_comments");
        Map<String, Long> commentCounts = new HashMap<>();
        for (Document commentDoc : commentDocs) {
            String pid = commentDoc.getString("postId");
            if (pid != null) {
                commentCounts.merge(pid, 1L, Long::sum);
            }
        }

        for (Map<String, Object> post : posts) {
            String postId = String.valueOf(post.get("id"));
            post.put("likes", likeCounts.getOrDefault(postId, 0L));
            post.put("comments", commentCounts.getOrDefault(postId, 0L));
            post.put("liked", currentUserId != null && likeDocIds.contains(likeId(postId, currentUserId)));
        }
        return posts;
    }

    public Map<String, Object> createPost(CreatePostRequest request, String username, String userId) {
        String id = "post_" + UUID.randomUUID().toString().substring(0, 8);
        String normalizedTag = normalizeSocialTag(request.tag());
        String normalizedGame = request.game() == null ? "" : request.game().trim();
        Instant now = Instant.now();
        Map<String, Object> post = doc(
                "id", id,
                "authorId", userId,
                "username", username,
                "initial", username.substring(0, 1).toUpperCase(),
                "avatarColor", "bg-gt-cyan text-black border-gt-cyan",
                "timezone", "",
                "tag", normalizedTag,
                "tagColor", socialTagColor(normalizedTag),
                "game", normalizedGame,
                "time", "Vừa xong",
                "content", request.content().trim(),
                "likes", 0,
                "liked", false,
                "comments", 0,
                "bottomGradient", "from-gt-cyan to-gt-magenta",
                "createdAt", now
        );
        mongoTemplate.insert(post, "social_posts");
        post.remove("_id");
        post.put("createdAt", now.toString());
        socialFeedEvents.publish("POST_CREATED", id);
        return post;
    }

    static String normalizeSocialTag(String rawTag) {
        if (rawTag == null || rawTag.isBlank()) {
            return "LFG";
        }
        String upper = rawTag.trim().toUpperCase();
        return switch (upper) {
            case "LFG", "TOURNAMENT", "RECRUIT", "ACHIEVEMENT" -> upper;
            default -> "LFG";
        };
    }

    static String socialTagColor(String tag) {
        return switch (tag) {
            case "TOURNAMENT" -> "text-gt-yellow border-gt-yellow/50 bg-gt-yellow/10";
            case "RECRUIT" -> "text-gt-magenta border-gt-magenta/50 bg-gt-magenta/10";
            case "ACHIEVEMENT" -> "text-gt-green border-gt-green/50 bg-gt-green/10";
            default -> "text-gt-cyan border-gt-cyan/50 bg-gt-cyan/10";
        };
    }

    public static Instant extractInstant(Object raw) {
        if (raw instanceof Instant instant) {
            return instant;
        }
        if (raw instanceof java.util.Date date) {
            return date.toInstant();
        }
        if (raw instanceof String str && !str.isBlank()) {
            try {
                return Instant.parse(str.trim());
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    public static String formatRelativeTime(Instant createdAt, Instant now, String fallback) {
        if (createdAt == null || now == null) {
            return fallback != null && !fallback.isBlank() ? fallback : "";
        }
        long seconds = java.time.Duration.between(createdAt, now).getSeconds();
        if (seconds < 60) {
            return "Vừa xong";
        }
        long minutes = seconds / 60;
        if (minutes < 60) {
            return minutes + " phút trước";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return hours + " giờ trước";
        }
        long days = hours / 24;
        if (days < 30) {
            return days + " ngày trước";
        }
        long months = days / 30;
        if (months < 12) {
            return months + " tháng trước";
        }
        long years = days / 365;
        return years + " năm trước";
    }

    public Map<String, Object> setPostLike(String postId, String userId, boolean liked) {
        findOne("social_posts", "id", postId, "Post not found");
        String likeId = likeId(postId, userId);
        Query likeQuery = Query.query(Criteria.where("_id").is(likeId));
        Document existingLike = mongoTemplate.findOne(likeQuery, Document.class, "social_post_likes");
        if (liked && existingLike == null) {
            Document likeDocument = new Document("_id", likeId)
                    .append("postId", postId)
                    .append("userId", userId)
                    .append("createdAt", Instant.now());
            try {
                mongoTemplate.insert(likeDocument, "social_post_likes");
            } catch (DuplicateKeyException concurrentLike) {
                // The deterministic id makes repeated/concurrent likes idempotent.
            }
        } else if (!liked && existingLike != null) {
            mongoTemplate.remove(likeQuery, "social_post_likes");
        }
        long count = mongoTemplate.count(Query.query(Criteria.where("postId").is(postId)), "social_post_likes");
        boolean currentUserLiked = mongoTemplate.exists(likeQuery, "social_post_likes");
        socialFeedEvents.publish("POST_UPDATED", postId);
        return doc("liked", currentUserLiked, "count", count);
    }

    public List<Map<String, Object>> getPostComments(String postId) {
        findOne("social_posts", "id", postId, "Post not found");
        Query query = Query.query(Criteria.where("postId").is(postId))
                .with(Sort.by(Sort.Direction.ASC, "createdAt")).limit(100);
        List<Document> rawComments = mongoTemplate.find(query, Document.class, "social_post_comments");
        Instant now = Instant.now();
        List<Map<String, Object>> result = new ArrayList<>(rawComments.size());
        for (Document doc : rawComments) {
            Instant createdAt = extractInstant(doc.get("createdAt"));
            Map<String, Object> item = publicDocument(doc);
            if (createdAt != null) {
                item.put("createdAt", createdAt.toString());
                item.put("time", formatRelativeTime(createdAt, now, ""));
            }
            result.add(item);
        }
        return result;
    }

    public Map<String, Object> createPostComment(String postId, String content, String username, String userId) {
        findOne("social_posts", "id", postId, "Post not found");
        Instant now = Instant.now();
        Document comment = new Document()
                .append("id", "comment_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .append("postId", postId)
                .append("authorId", userId)
                .append("username", username)
                .append("content", content.trim())
                .append("createdAt", now);
        mongoTemplate.insert(comment, "social_post_comments");
        socialFeedEvents.publish("COMMENT_CREATED", postId);
        Map<String, Object> result = publicDocument(comment);
        result.put("createdAt", now.toString());
        result.put("time", formatRelativeTime(now, now, "Vừa xong"));
        return result;
    }

    public void deletePost(String postId, String username, String userId, boolean moderator) {
        Document post = findOne("social_posts", "id", postId, "Post not found");
        boolean isAuthor = userId.equals(post.getString("authorId"))
                || (post.getString("authorId") == null && username.equalsIgnoreCase(post.getString("username")));
        if (!isAuthor && !moderator) {
            throw new org.springframework.security.access.AccessDeniedException("Only the author or a moderator can delete this post");
        }
        mongoTemplate.remove(Query.query(Criteria.where("postId").is(postId)), "social_post_likes");
        mongoTemplate.remove(Query.query(Criteria.where("postId").is(postId)), "social_post_comments");
        mongoTemplate.remove(Query.query(Criteria.where("id").is(postId)), "social_posts");
        socialFeedEvents.publish("POST_DELETED", postId);
    }

    private String likeId(String postId, String userId) {
        return postId + ":" + userId;
    }

    public List<Map<String, Object>> getOnlinePlayers() {
        return find(new Query(), "online_players");
    }

    public List<Map<String, Object>> getTrendingTags() {
        return find(new Query(), "trending_tags");
    }

    private void addExactFilter(Query query, String field, String value) {
        if (hasFilter(value)) {
            query.addCriteria(Criteria.where(field).regex(Pattern.compile("^" + Pattern.quote(value) + "$", Pattern.CASE_INSENSITIVE)));
        }
    }

    private boolean hasFilter(String value) {
        return value != null && !value.isBlank() && !"ALL".equalsIgnoreCase(value);
    }

    private List<Map<String, Object>> find(Query query, String collection) {
        List<Document> documents = mongoTemplate.find(query, Document.class, collection);
        List<Map<String, Object>> result = new ArrayList<>(documents.size());
        for (Document document : documents) {
            result.add(publicDocument(document));
        }
        return result;
    }

    private Document findOne(String collection, String field, Object value, String message) {
        Document document = mongoTemplate.findOne(
                Query.query(Criteria.where(field).is(value)),
                Document.class,
                collection
        );
        if (document == null) {
            throw new ResourceNotFoundException(message);
        }
        return document;
    }

    private Map<String, Object> publicDocument(Document document) {
        Map<String, Object> result = new LinkedHashMap<>(document);
        result.remove("_id");
        result.remove("createdAt");
        return result;
    }

    public Map<String, Object> getAiRoomRecommendations(String username, String game, String preference) {
        String cleanPreference = preference == null ? "" : preference.trim();
        if (cleanPreference.length() > 300) {
            throw new BadRequestException("Mô tả phòng mong muốn không được vượt quá 300 ký tự.");
        }

        boolean isPremium = false;
        if (username != null && !username.isBlank()) {
            Document userDoc = mongoTemplate.findOne(
                    new Query(Criteria.where("username").is(username)),
                    Document.class,
                    "users"
            );
            if (userDoc != null) {
                Boolean p = userDoc.getBoolean("isPremium");
                isPremium = p != null && p;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("isPremium", isPremium);
        result.put("game", game != null ? game : "Valorant");
        result.put("requestedPreference", cleanPreference);

        if (!isPremium) {
            result.put("unlocked", false);
            result.put("message", "Tính năng AI Room Recommendation chỉ dành riêng cho tài khoản GameTrust Premium. Nâng cấp ngay để mở khóa gợi ý phòng theo mô tả và dữ liệu phòng thực tế!");
            result.put("features", List.of(
                    "Đề xuất phòng Voice thực tế theo mô tả, bậc rank, chế độ chơi và chỗ trống",
                    "Hiển thị đúng số người đang hoạt động và điểm uy tín thật từ hồ sơ chủ phòng",
                    "Bộ lọc đồng đội theo phong cách chơi, rank, khu vực, vai trò và ngôn ngữ",
                    "Ưu tiên kết nối phòng voice LiveKit trực tiếp theo tình trạng chỗ trống"
            ));
            result.put("recommendations", List.of());
            return result;
        }

        String searchGame = null;
        if (game != null && !game.isBlank() && !"ALL".equalsIgnoreCase(game)) {
            String lower = game.toLowerCase();
            if (lower.contains("val")) searchGame = "valorant";
            else if (lower.contains("lol") || lower.contains("league")) searchGame = "league-of-legends";
            else if (lower.contains("lien") || lower.contains("quan")) searchGame = "lien-quan";
            else if (lower.contains("free") || lower.contains("fire")) searchGame = "free-fire";
            else searchGame = lower;
        }

        Query roomQuery = Query.query(Criteria.where("type").is("VOICE").and("locked").is(false));
        if (searchGame != null) {
            roomQuery.addCriteria(Criteria.where("gameId").regex(Pattern.compile("^" + Pattern.quote(searchGame) + "$", Pattern.CASE_INSENSITIVE)));
        }

        List<Document> realRooms = mongoTemplate.find(roomQuery, Document.class, "community_channels");
        if (realRooms.isEmpty() && searchGame != null) {
            // Nếu tựa game chưa có phòng nào, fallback quét toàn bộ phòng voice để test
            realRooms = mongoTemplate.find(Query.query(Criteria.where("type").is("VOICE").and("locked").is(false)), Document.class, "community_channels");
        }

        boolean liveAi = openAiProperties.isConfigured();
        result.put("unlocked", true);
        result.put("aiEngine", liveAi ? ("OpenAI " + openAiProperties.getModel() + " Neural Matcher") : "GameTrust Neural Room Matcher v2.1");
        result.put("liveOpenAiPowered", liveAi);
        result.put("analyzedRoomsCount", realRooms.size());

        if (realRooms.isEmpty()) {
            result.put("recommendations", List.of());
            result.put("emptyMessage", "Hiện chưa có phòng Voice nào đang hoạt động. Hãy tạo phòng Voice đầu tiên!");
            return result;
        }

        List<Map<String, Object>> scoredRooms = new ArrayList<>();
        for (Document r : realRooms) {
            String roomId = r.getString("id");
            String roomName = r.getString("name");
            String rGameId = r.getString("gameId");
            int capacity = r.getInteger("capacity", 5);
            long online = mongoTemplate.count(Query.query(Criteria.where("roomId").is(roomId)), "voice_room_members");

            String rankTarget = roomString(r, "rankRequirement");
            if (rankTarget.isBlank()) rankTarget = "Tất cả rank";
            String playMode = roomString(r, "playMode");
            if (playMode.isBlank()) playMode = "Giao lưu";
            boolean isDefaultRoom = Boolean.TRUE.equals(r.getBoolean("isDefault"));

            String ownerUsername = roomString(r, "ownerUsername");
            Double ownerRepScore = null;
            if (!ownerUsername.isBlank()) {
                Document ownerProfile = mongoTemplate.findOne(Query.query(Criteria.where("username").is(ownerUsername)), Document.class, "player_profiles");
                if (ownerProfile != null && ownerProfile.get("repScore") != null) {
                    double raw = ((Number) ownerProfile.get("repScore")).doubleValue();
                    ownerRepScore = Math.round((raw <= 10.0 ? raw * 10.0 : raw) * 10.0) / 10.0;
                }
            }

            String description = roomString(r, "description");
            List<String> personalityTags = roomStringList(r, "personalityTags");

            double qualityScore = 0.0;
            if (online > 0 && online < capacity) qualityScore += 40.0;
            else if (online < capacity) qualityScore += 10.0;
            if (ownerRepScore != null) qualityScore += ownerRepScore * 0.3;
            if (!description.isBlank() || !personalityTags.isEmpty()) qualityScore += 10.0;

            PreferenceMatch preferenceMatch = scoreRoomPreference(cleanPreference, r);
            double compositeScore = cleanPreference.isBlank()
                    ? qualityScore
                    : (qualityScore * 0.55) + (preferenceMatch.score() * 0.45);

            boolean hasVerifiedHistory = ownerRepScore != null && !isDefaultRoom;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", roomId);
            item.put("realRoomId", roomId);
            item.put("roomName", roomName != null ? roomName : "Phòng Voice GameTrust");
            item.put("game", rGameId != null ? rGameId : (game != null ? game : "Valorant"));
            item.put("rankTarget", rankTarget);
            item.put("playMode", playMode);
            item.put("onlineCount", (int) online);
            item.put("capacity", capacity);
            item.put("slotsAvailable", online + "/" + capacity);
            item.put("ownerUsername", ownerUsername.isBlank() ? "Hệ thống" : ownerUsername);
            item.put("ownerRepScore", ownerRepScore);
            item.put("isDefaultRoom", isDefaultRoom);
            item.put("hasVerifiedHistory", hasVerifiedHistory);
            item.put("dataSource", "Dữ liệu trực tiếp từ phòng Voice");
            item.put("voiceStatus", "LiveKit Voice");
            item.put("description", description);
            item.put("personalityTags", personalityTags);
            item.put("preferenceMatchScore", Math.round(preferenceMatch.score() * 10.0) / 10.0);
            item.put("matchedTraits", preferenceMatch.matchedTraits());
            item.put("compositeScore", compositeScore);
            scoredRooms.add(item);
        }

        scoredRooms.sort((a, b) -> Double.compare((Double) b.get("compositeScore"), (Double) a.get("compositeScore")));
        List<Map<String, Object>> top3 = scoredRooms.stream().limit(3).toList();

        for (Map<String, Object> rec : top3) {
            String rName = (String) rec.get("roomName");
            String rankTarget = (String) rec.get("rankTarget");
            String playMode = (String) rec.get("playMode");
            int online = (Integer) rec.get("onlineCount");
            int capacity = (Integer) rec.get("capacity");
            Double ownerRepScore = (Double) rec.get("ownerRepScore");
            @SuppressWarnings("unchecked")
            List<String> traits = (List<String>) rec.getOrDefault("matchedTraits", List.of());
            @SuppressWarnings("unchecked")
            List<String> personalityTags = (List<String>) rec.getOrDefault("personalityTags", List.of());
            String aiReason = callOpenAiForReasoning(
                    username,
                    (String) rec.get("game"),
                    rName,
                    rankTarget,
                    playMode,
                    online,
                    capacity,
                    ownerRepScore,
                    cleanPreference,
                    (String) rec.getOrDefault("description", ""),
                    personalityTags
            );
            if (aiReason == null || aiReason.isBlank()) {
                if (!traits.isEmpty()) {
                    aiReason = String.format("Khớp tiêu chí: %s · %s · %d/%d người.", String.join(", ", traits), rankTarget, online, capacity);
                } else if (online > 0) {
                    aiReason = String.format("Phòng đang hoạt động với %d/%d thành viên (%s · %s).", online, capacity, rankTarget, playMode);
                } else {
                    aiReason = String.format("Phòng đang mở sẵn sàng ghép đội (%s · %s). Chưa có lịch sử đánh giá.", rankTarget, playMode);
                }
            }
            rec.put("aiReason", aiReason);
        }

        result.put("recommendations", top3);
        return result;
    }

    private String callOpenAiForReasoning(
            String username,
            String game,
            String roomName,
            String rankTarget,
            String playMode,
            int online,
            int capacity,
            Double ownerRepScore,
            String preference,
            String description,
            List<String> personalityTags) {
        if (!openAiProperties.isConfigured()) {
            return null;
        }

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", openAiProperties.getModel());
            payload.put("instructions", "You are GameTrust Neural Matcher AI. Explain concisely in Vietnamese (1 sentence, max 30 words) why this room fits the user. Strictly cite only the provided real room metadata (rank, play mode, online/capacity, description, personality tags, owner reputation if present); never invent percentages or match history.");
            payload.put("input", List.of(Map.of(
                    "role", "user",
                    "content", String.format("User: %s, Game: %s, Wanted room: %s, Room: %s, Rank: %s, Mode: %s, Members: %d/%d, OwnerRep: %s, Room description: %s, Personality tags: %s",
                            username != null ? username : "Người chơi",
                            game != null ? game : "Valorant",
                            preference.isBlank() ? "Không nêu" : preference,
                            roomName,
                            rankTarget,
                            playMode,
                            online,
                            capacity,
                            ownerRepScore != null ? String.valueOf(ownerRepScore) : "Chưa có dữ liệu",
                            description.isBlank() ? "Không có" : description,
                            personalityTags)
            )));
            payload.put("max_output_tokens", 100);

            JsonNode response = restClient.post()
                    .uri("/responses")
                    .header("Authorization", "Bearer " + openAiProperties.getApiKey())
                    .body(payload)
                    .retrieve()
                    .body(JsonNode.class);

            if (response != null) {
                for (JsonNode output : response.path("output")) {
                    for (JsonNode content : output.path("content")) {
                        if ("output_text".equals(content.path("type").asText())) {
                            String text = content.path("text").asText().trim();
                            if (!text.isBlank()) return text;
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("[AI_RECOMMENDATION] OpenAI real-time reasoning call failed: {}. Falling back to heuristic reasoning.", ex.getMessage());
        }
        return null;
    }

    private PreferenceMatch scoreRoomPreference(String preference, Document room) {
        if (preference == null || preference.isBlank()) {
            return new PreferenceMatch(0.0, List.of());
        }

        String normalizedPreference = normalizeSearchText(preference);
        List<String> allTerms = List.of(normalizedPreference.split("\\s+"));
        List<String> terms = allTerms.stream()
                .filter(term -> term.length() >= 2 && !ROOM_SEARCH_STOP_WORDS.contains(term))
                .distinct()
                .toList();
        if (terms.isEmpty()) {
            terms = allTerms.stream().filter(term -> term.length() >= 2).distinct().toList();
        }

        List<String> personalityTags = roomStringList(room, "personalityTags");
        List<String> searchableParts = new ArrayList<>();
        searchableParts.add(roomString(room, "name"));
        searchableParts.add(roomString(room, "description"));
        searchableParts.add(roomString(room, "playMode"));
        searchableParts.add(roomString(room, "rankRequirement"));
        searchableParts.add(roomString(room, "tag"));
        searchableParts.addAll(personalityTags);
        String searchable = normalizeSearchText(String.join(" ", searchableParts));

        long matchedTermCount = terms.stream().filter(searchable::contains).count();
        double score = terms.isEmpty() ? 0.0 : (matchedTermCount * 85.0 / terms.size());
        if (!normalizedPreference.isBlank() && searchable.contains(normalizedPreference)) {
            score += 15.0;
        }

        Set<String> matchedTraits = new HashSet<>();
        for (String tag : personalityTags) {
            String normalizedTag = normalizeSearchText(tag);
            if (terms.stream().anyMatch(normalizedTag::contains)
                    || (!normalizedTag.isBlank() && normalizedPreference.contains(normalizedTag))) {
                matchedTraits.add(tag);
            }
        }
        for (String field : List.of("playMode", "rankRequirement", "tag")) {
            String value = roomString(room, field);
            String normalizedValue = normalizeSearchText(value);
            if (!value.isBlank() && terms.stream().anyMatch(normalizedValue::contains)) {
                matchedTraits.add(value);
            }
        }
        if (!roomString(room, "description").isBlank() && matchedTermCount > 0) {
            matchedTraits.add("mô tả phòng");
        }

        return new PreferenceMatch(Math.min(100.0, score), matchedTraits.stream().sorted().toList());
    }

    private String normalizeSearchText(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase()
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
    }

    private String roomString(Document room, String field) {
        Object value = room.get(field);
        return value == null ? "" : String.valueOf(value).trim();
    }

    private List<String> roomStringList(Document room, String field) {
        Object value = room.get(field);
        if (!(value instanceof List<?> values)) {
            return List.of();
        }
        return values.stream()
                .filter(item -> item != null && !String.valueOf(item).isBlank())
                .map(item -> String.valueOf(item).trim())
                .toList();
    }

    private record PreferenceMatch(double score, List<String> matchedTraits) {
    }

    public static Map<String, Object> doc(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            map.put(String.valueOf(pairs[index]), pairs[index + 1]);
        }
        return map;
    }
}
