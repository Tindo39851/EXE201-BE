package com.gametrust.backend.config;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Normalizes legacy default voice room titles ("Squad Room 1 / 2") to game-specific names
 * and repairs corrupted legacy sample player cards on startup even when {@code gametrust.seed.enabled=false}.
 */
@Component
public class DefaultVoiceRoomNormalizationRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DefaultVoiceRoomNormalizationRunner.class);
    private static final String CHANNELS = "community_channels";
    private static final String PLAYER_PROFILES = "player_profiles";
    private static final List<String> LEGACY_DEFAULT_NAMES = List.of("Squad Room 1", "Squad Room 2");
    private static final List<String> SAMPLE_BOT_IDS = List.of("p1", "p2", "p3", "p4", "p5", "p6");
    private static final Set<String> SUPPORTED_GAMES = Set.of(
            "Valorant", "League of Legends", "Liên Quân", "Free Fire"
    );

    private final MongoTemplate mongoTemplate;

    public DefaultVoiceRoomNormalizationRunner(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public void run(String... args) {
        try {
            normalizeDefaultVoiceRooms();
        } catch (Exception ex) {
            log.warn("Could not normalize legacy default voice rooms on startup: {}", ex.getMessage());
        }
        try {
            normalizeLegacySamplePlayerProfiles();
        } catch (Exception ex) {
            log.warn("Could not normalize legacy sample player profiles on startup: {}", ex.getMessage());
        }
    }

    public static Map<String, Document> canonicalSamplePlayerProfiles() {
        Map<String, Document> map = new LinkedHashMap<>();
        map.put("p1", new Document("id", "p1").append("initial", "A").append("username", "AXIOM_V")
                .append("timezone", "TP. Hồ Chí Minh").append("game", "Valorant").append("rank", "Tỏa Sáng")
                .append("status", "LFG").append("description", "Cần thêm 2 đồng đội leo rank tối nay, giao tiếp mic văn minh.")
                .append("roles", List.of("IGL", "Controller")).append("secondaryGames", List.of("Free Fire"))
                .append("repScore", 9.9).append("matches", 842).append("winRate", "62%").append("accentColor", "red")
                .append("micAvailable", true).append("isRealUser", false));
        map.put("p2", new Document("id", "p2").append("initial", "N").append("username", "NULLSHIFT")
                .append("timezone", "Hà Nội").append("game", "Liên Quân").append("rank", "Thách Đấu")
                .append("status", "LFG").append("description", "Top Rừng Thách Đấu, tìm đội 5 người đánh rank tối lịch sự.")
                .append("roles", List.of("Đường Rừng", "Xạ Thủ")).append("secondaryGames", List.of("Valorant"))
                .append("repScore", 9.8).append("matches", 1264).append("winRate", "67%").append("accentColor", "green")
                .append("micAvailable", true).append("isRealUser", false));
        map.put("p3", new Document("id", "p3").append("initial", "C").append("username", "CR4WLER")
                .append("timezone", "Đà Nẵng").append("game", "League of Legends").append("rank", "Thách Đấu")
                .append("status", "LFG").append("description", "Main Jungle tìm duo đường dưới tryhard, ưu tiên có mic.")
                .append("roles", List.of("Jungle", "Mid")).append("secondaryGames", List.of("Liên Quân"))
                .append("repScore", 9.7).append("matches", 621).append("winRate", "71%").append("accentColor", "yellow")
                .append("micAvailable", true).append("isRealUser", false));
        map.put("p4", new Document("id", "p4").append("initial", "V").append("username", "VECTOR_X")
                .append("timezone", "Bình Dương").append("game", "Free Fire").append("rank", "Huyền Thoại")
                .append("status", "LFG").append("description", "Chuyên Tử Chiến & Sinh Tồn săn Booyah cùng team ăn ý.")
                .append("roles", List.of("Rusher", "Sniper")).append("secondaryGames", List.of("Liên Quân"))
                .append("repScore", 9.6).append("matches", 734).append("winRate", "68%").append("accentColor", "purple")
                .append("micAvailable", true).append("isRealUser", false));
        map.put("p5", new Document("id", "p5").append("initial", "G").append("username", "GHOST_RIG")
                .append("timezone", "Hải Phòng").append("game", "Liên Quân").append("rank", "Chiến Tướng")
                .append("status", "LFG").append("description", "Chơi ổn định đường Tà Thần & Trợ Thủ, không toxic.")
                .append("roles", List.of("Đường Tà Thần", "Trợ Thủ")).append("secondaryGames", List.of("Free Fire"))
                .append("repScore", 9.5).append("matches", 536).append("winRate", "62%").append("accentColor", "orange")
                .append("micAvailable", true).append("isRealUser", false));
        map.put("p6", new Document("id", "p6").append("initial", "K").append("username", "KRYPT0N")
                .append("timezone", "Cần Thơ").append("game", "Valorant").append("rank", "Bất Tử")
                .append("status", "LFG").append("description", "Duelist tìm IGL & Controller leo rank Bất Tử.")
                .append("roles", List.of("Duelist", "Flex")).append("secondaryGames", List.of("League of Legends"))
                .append("repScore", 9.4).append("matches", 402).append("winRate", "54%").append("accentColor", "cyan")
                .append("micAvailable", true).append("isRealUser", false));
        return map;
    }

    public int normalizeLegacySamplePlayerProfiles() {
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("id").in(SAMPLE_BOT_IDS),
                new Criteria().orOperator(
                        Criteria.where("userId").exists(false),
                        Criteria.where("userId").is(null)
                )
        ));
        List<Document> sampleDocs = mongoTemplate.find(query, Document.class, PLAYER_PROFILES);
        Map<String, Document> canonical = canonicalSamplePlayerProfiles();
        int updated = 0;

        for (Document doc : sampleDocs) {
            String id = doc.getString("id");
            if (id == null) continue;
            Document target = canonical.get(id);
            if (target == null) continue;

            String game = doc.getString("game");
            String desc = doc.getString("description");
            String rank = doc.getString("rank");
            String lowerDesc = desc == null ? "" : desc.toLowerCase();

            boolean unsupportedGame = game == null || !SUPPORTED_GAMES.contains(game);
            boolean looksCorrupted = lowerDesc.contains("<img")
                    || lowerDesc.contains("<script")
                    || lowerDesc.contains("themadfessor")
                    || ("p1".equals(id) && "Chưa xếp hạng".equals(rank));

            if (!unsupportedGame && !looksCorrupted) {
                continue;
            }

            Update repair = new Update()
                    .set("username", target.getString("username"))
                    .set("initial", target.getString("initial"))
                    .set("timezone", target.getString("timezone"))
                    .set("region", target.getString("timezone"))
                    .set("game", target.getString("game"))
                    .set("rank", target.getString("rank"))
                    .set("status", target.getString("status"))
                    .set("description", target.getString("description"))
                    .set("roles", target.get("roles"))
                    .set("secondaryGames", target.get("secondaryGames"))
                    .set("accentColor", target.getString("accentColor"))
                    .set("isRealUser", false);
            mongoTemplate.updateFirst(Query.query(Criteria.where("id").is(id)), repair, PLAYER_PROFILES);
            updated++;
        }
        return updated;
    }

    public int normalizeDefaultVoiceRooms() {
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("type").is("VOICE"),
                new Criteria().orOperator(
                        Criteria.where("isDefault").is(true),
                        Criteria.where("name").in(LEGACY_DEFAULT_NAMES)
                )
        ));
        List<Document> rooms = mongoTemplate.find(query, Document.class, CHANNELS);
        int updated = 0;
        for (Document room : rooms) {
            if (normalizeExistingVoiceRoom(mongoTemplate, room)) {
                updated++;
            }
        }
        return updated;
    }

    public record DefaultVoiceRoomSpec(
            String name,
            String playMode,
            String description,
            List<String> personalityTags
    ) {
    }

    public static DefaultVoiceRoomSpec defaultVoiceRoomSpec(String gameId, int slot) {
        String safeGameId = gameId == null ? "" : gameId;
        return switch (safeGameId) {
            case "league-of-legends" -> slot == 1
                    ? new DefaultVoiceRoomSpec(
                            "LMHT · Flex 5v5 Leo Rank",
                            "Leo Rank",
                            "Phòng Flex 5v5 leo rank có mic, phối hợp giao tranh và gọi mục tiêu nghiêm túc.",
                            List.of("Tryhard", "Có mic", "Không toxic"))
                    : new DefaultVoiceRoomSpec(
                            "LMHT · ARAM Giao Lưu",
                            "Casual",
                            "Phòng ARAM giải trí nhẹ nhàng, vui vẻ, nói chuyện thoải mái không áp lực.",
                            List.of("Chill", "Vui vẻ", "Nói nhiều"));
            case "valorant" -> slot == 1
                    ? new DefaultVoiceRoomSpec(
                            "Valorant · Đấu Hạng 5v5",
                            "Leo Rank",
                            "Phòng đấu hạng 5v5 tập trung gọi bài, giao tiếp mic rõ ràng, chơi nghiêm túc.",
                            List.of("Tryhard", "Có mic", "Không toxic"))
                    : new DefaultVoiceRoomSpec(
                            "Valorant · Đấu Thường Chill",
                            "Casual",
                            "Phòng đấu thường thư giãn, giao lưu vui vẻ, thân thiện cho mọi bậc rank.",
                            List.of("Chill", "Vui vẻ", "Không toxic"));
            case "lien-quan" -> slot == 1
                    ? new DefaultVoiceRoomSpec(
                            "Liên Quân · Leo Rank 5v5",
                            "Leo Rank",
                            "Phòng leo rank 5 người phối hợp combat, bật mic call lane và giữ thái độ văn minh.",
                            List.of("Tryhard", "Có mic", "Không toxic"))
                    : new DefaultVoiceRoomSpec(
                            "Liên Quân · Đấu Thường Vui Vẻ",
                            "Đấu thường",
                            "Phòng đấu thường giải trí, thử tướng mới, giao lưu thoải mái cùng đồng đội.",
                            List.of("Chill", "Vui vẻ", "Không toxic"));
            case "free-fire" -> slot == 1
                    ? new DefaultVoiceRoomSpec(
                            "Free Fire · Tử Chiến Squad 4",
                            "Tử Chiến (CS)",
                            "Phòng Tử Chiến 4v4 giao tranh nhanh, phối hợp rush và cover bằng voice.",
                            List.of("Tryhard", "Có mic", "Không toxic"))
                    : new DefaultVoiceRoomSpec(
                            "Free Fire · Sinh Tồn Săn Booyah",
                            "Sinh Tồn (BR)",
                            "Phòng Sinh Tồn săn Booyah vui vẻ, di chuyển cùng squad và hỗ trợ đồng đội.",
                            List.of("Vui vẻ", "Có mic", "Chill"));
            default -> slot == 1
                    ? new DefaultVoiceRoomSpec(
                            safeGameId + " · Phòng 1",
                            "Leo Rank",
                            "Phòng leo rank có mic, phối hợp nghiêm túc cùng đồng đội.",
                            List.of("Tryhard", "Có mic", "Không toxic"))
                    : new DefaultVoiceRoomSpec(
                            safeGameId + " · Phòng 2",
                            "Casual",
                            "Phòng giao lưu thoải mái, thân thiện cho mọi người chơi.",
                            List.of("Chill", "Vui vẻ", "Không toxic"));
        };
    }

    public static String[] defaultVoiceRoomConfig(String gameId, int slot) {
        DefaultVoiceRoomSpec spec = defaultVoiceRoomSpec(gameId, slot);
        return new String[]{spec.name(), spec.playMode()};
    }

    public static boolean normalizeExistingVoiceRoom(MongoTemplate mongoTemplate, Document existing) {
        if (existing == null || !"VOICE".equals(existing.getString("type"))) {
            return false;
        }
        String roomId = existing.getString("id");
        if (roomId == null || roomId.isBlank()) {
            return false;
        }
        String gameId = existing.getString("gameId");
        String currentName = existing.getString("name");
        String slug = existing.getString("slug");
        int slot = resolveDefaultSlot(roomId, slug, currentName);
        DefaultVoiceRoomSpec spec = slot > 0 && gameId != null && !gameId.isBlank()
                ? defaultVoiceRoomSpec(gameId, slot)
                : null;
        return normalizeVoiceRoomMetadata(mongoTemplate, existing, spec);
    }

    public static boolean normalizeVoiceRoomMetadata(
            MongoTemplate mongoTemplate,
            Document existing,
            String targetDefaultName,
            String defaultPlayMode) {
        return normalizeVoiceRoomMetadata(
                mongoTemplate,
                existing,
                new DefaultVoiceRoomSpec(targetDefaultName, defaultPlayMode, null, List.of())
        );
    }

    public static boolean normalizeVoiceRoomMetadata(
            MongoTemplate mongoTemplate,
            Document existing,
            DefaultVoiceRoomSpec spec) {
        String roomId = existing.getString("id");
        if (roomId == null || roomId.isBlank()) {
            return false;
        }
        String targetDefaultName = spec != null ? spec.name() : null;
        String defaultPlayMode = spec != null ? spec.playMode() : null;
        String defaultDescription = spec != null ? spec.description() : null;
        List<String> defaultTags = spec != null && spec.personalityTags() != null ? spec.personalityTags() : List.of();

        Update metadata = new Update();
        String currentName = existing.getString("name");
        boolean isDefaultFlag = Boolean.TRUE.equals(existing.getBoolean("isDefault"));
        boolean isSeededDefaultId = roomId.endsWith("_voice_1") || roomId.endsWith("_voice_2");
        boolean wasLegacyDefaultName = "Squad Room 1".equals(currentName) || "Squad Room 2".equals(currentName);

        if (targetDefaultName != null && (isDefaultFlag || isSeededDefaultId) && wasLegacyDefaultName) {
            metadata.set("name", targetDefaultName);
            if (!isDefaultFlag) {
                metadata.set("isDefault", true);
            }
        }
        if (!existing.containsKey("rankRequirement") || "All Ranks".equals(existing.getString("rankRequirement"))) {
            metadata.set("rankRequirement", "Tất cả rank");
        }
        if (defaultPlayMode != null && (!existing.containsKey("playMode") || (wasLegacyDefaultName && (isDefaultFlag || isSeededDefaultId)))) {
            metadata.set("playMode", defaultPlayMode);
        }
        if (defaultDescription != null && !defaultDescription.isBlank() && (isDefaultFlag || isSeededDefaultId)) {
            String existingDescription = existing.getString("description");
            if (existingDescription == null || existingDescription.isBlank()) {
                metadata.set("description", defaultDescription);
            }
        }
        if (!defaultTags.isEmpty() && (isDefaultFlag || isSeededDefaultId)) {
            Object rawTags = existing.get("personalityTags");
            boolean missingOrEmptyTags = !(rawTags instanceof List<?> list) || list.isEmpty();
            if (missingOrEmptyTags) {
                metadata.set("personalityTags", defaultTags);
            }
        }
        if (existing.getString("livekitRoomName") == null || existing.getString("livekitRoomName").isBlank()) {
            metadata.set("livekitRoomName", "voice_" + roomId);
        }
        if (metadata.getUpdateObject().isEmpty()) {
            return false;
        }
        mongoTemplate.updateFirst(Query.query(Criteria.where("id").is(roomId)), metadata, CHANNELS);
        return true;
    }

    private static int resolveDefaultSlot(String roomId, String slug, String currentName) {
        if ("Squad Room 1".equals(currentName) || "squad-room-1".equals(slug) || roomId.endsWith("_voice_1")) {
            return 1;
        }
        if ("Squad Room 2".equals(currentName) || "squad-room-2".equals(slug) || roomId.endsWith("_voice_2")) {
            return 2;
        }
        return 0;
    }
}
