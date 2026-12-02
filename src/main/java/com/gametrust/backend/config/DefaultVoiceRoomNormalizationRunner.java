package com.gametrust.backend.config;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Normalizes legacy default voice room titles ("Squad Room 1 / 2") to game-specific names
 * and purges legacy seeded mock records on startup so production and demo databases only contain real user data.
 */
@Component
public class DefaultVoiceRoomNormalizationRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DefaultVoiceRoomNormalizationRunner.class);
    private static final String CHANNELS = "community_channels";
    private static final String PLAYER_PROFILES = "player_profiles";
    private static final List<String> LEGACY_DEFAULT_NAMES = List.of("Squad Room 1", "Squad Room 2");
    private static final List<String> SAMPLE_BOT_IDS = List.of("p1", "p2", "p3", "p4", "p5", "p6");
    private static final List<String> SAMPLE_USERNAMES = List.of(
            "AXIOM_V", "NULLSHIFT", "CR4WLER", "VECTOR_X", "GHOST_RIG", "KRYPT0N", "DARK_ECHO", "NEON_JADE"
    );
    private static final List<String> SAMPLE_POST_IDS = List.of("post_1", "post_2", "post_3", "post_4");
    private static final List<String> SAMPLE_REPORT_IDS = List.of("#RPT_1041", "#RPT_1040", "#RPT_1039", "#RPT_1038");
    private static final List<String> SAMPLE_REVIEW_IDS = List.of("rev_1", "rev_2", "rev_3");
    private static final List<String> SAMPLE_TOURNAMENT_IDS = List.of("t1", "t2", "t3", "t4");
    private static final List<String> SAMPLE_BRACKET_MATCH_IDS = List.of("m1", "m2", "m3", "m4");
    private static final List<Integer> SAMPLE_CLAN_IDS = List.of(1, 2, 3, 4, 5, 6, 7, 8);
    private static final List<String> SAMPLE_TRENDING_TAGS = List.of(
            "#PhantomSyndicateWin", "#ClarkieMastery", "#NeonCircuitOpen", "#GameTrustSquads"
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
            long removed = purgeLegacyMockData();
            if (removed > 0) {
                log.info("Purged {} legacy seeded mock record(s) from MongoDB on startup", removed);
            }
        } catch (Exception ex) {
            log.warn("Could not purge legacy mock records on startup: {}", ex.getMessage());
        }
        try {
            ensureTournamentRegistrationIndex();
        } catch (Exception ex) {
            log.warn("Could not ensure tournament registration unique index on startup: {}", ex.getMessage());
        }
    }

    public void ensureTournamentRegistrationIndex() {
        mongoTemplate.indexOps("tournament_registrations").ensureIndex(
                new Index()
                        .on("tournamentId", Sort.Direction.ASC)
                        .on("registeredBy", Sort.Direction.ASC)
                        .unique()
                        .named("uniq_tournament_registeredBy")
        );
    }

    /**
     * Deletes legacy seeded sample documents (bots, sample posts, sample clans/tournaments, static mock metrics)
     * while preserving real user accounts, user-created profiles/posts/clans/tournaments, and default community channels.
     */
    public long purgeLegacyMockData() {
        long removed = 0;

        removed += removeMatching(
                Query.query(new Criteria().orOperator(
                        Criteria.where("id").in(SAMPLE_BOT_IDS),
                        new Criteria().andOperator(
                                Criteria.where("isRealUser").is(false),
                                new Criteria().orOperator(
                                        Criteria.where("userId").exists(false),
                                        Criteria.where("userId").is(null)
                                )
                        )
                )),
                PLAYER_PROFILES
        );

        removed += removeMatching(
                Query.query(new Criteria().andOperator(
                        Criteria.where("id").in(SAMPLE_POST_IDS),
                        new Criteria().orOperator(
                                Criteria.where("authorId").exists(false),
                                Criteria.where("authorId").is(null)
                        )
                )),
                "social_posts"
        );

        removed += removeMatching(Query.query(Criteria.where("username").in(SAMPLE_USERNAMES)), "online_players");
        removed += removeMatching(Query.query(Criteria.where("tag").in(SAMPLE_TRENDING_TAGS)), "trending_tags");
        removed += removeMatching(Query.query(Criteria.where("id").in(SAMPLE_REPORT_IDS)), "reputation_reports");
        removed += removeMatching(Query.query(Criteria.where("id").in(SAMPLE_REVIEW_IDS)), "reputation_reviews");
        removed += removeMatching(Query.query(Criteria.where("name").in(SAMPLE_USERNAMES)), "top_rep_players");
        removed += removeMatching(Query.query(Criteria.where("id").in(SAMPLE_TOURNAMENT_IDS)), "tournaments");
        removed += removeMatching(
                Query.query(new Criteria().andOperator(
                        Criteria.where("tournamentId").is("t1"),
                        Criteria.where("id").in(SAMPLE_BRACKET_MATCH_IDS)
                )),
                "tournament_brackets"
        );
        removed += removeMatching(Query.query(Criteria.where("id").in(SAMPLE_CLAN_IDS)), "clans");
        removed += removeMatching(Query.query(Criteria.where("id").is("platform")), "reputation_metrics");

        return removed;
    }

    private long removeMatching(Query query, String collectionName) {
        var result = mongoTemplate.remove(query, collectionName);
        return result != null ? result.getDeletedCount() : 0L;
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
