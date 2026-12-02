package com.gametrust.backend.config;

import com.gametrust.backend.entity.Role;
import com.gametrust.backend.entity.User;
import com.gametrust.backend.repository.UserRepository;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.List;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Component
@ConditionalOnProperty(prefix = "gametrust.seed", name = "enabled", havingValue = "true")
public class DatabaseSeeder implements CommandLineRunner {

    private static final List<String> COMMUNITY_GAME_IDS = List.of(
            "free-fire", "league-of-legends", "lien-quan", "valorant"
    );

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String seedAdminPassword;

    public DatabaseSeeder(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${gametrust.seed.admin-password:}") String seedAdminPassword) {
        this.mongoTemplate = mongoTemplate;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.seedAdminPassword = seedAdminPassword;
    }

    @Override
    public void run(String... args) {
        seedUsers();
        seedCommunity();
    }

    private void seedUsers() {
        if (!userRepository.existsByUsername("admin") && seedAdminPassword != null && !seedAdminPassword.isBlank()) {
            User admin = new User("admin", "admin@gametrust.local", passwordEncoder.encode(seedAdminPassword), Role.ADMIN);
            admin.setReputationScore(99);
            userRepository.save(admin);
        }
        User demo = userRepository.findByUsername("demo")
                .orElseGet(() -> new User(
                        "demo",
                        "demo@gametrust.local",
                        passwordEncoder.encode("Demo123!"),
                        Role.MEMBER
                ));
        demo.setReputationScore(91);
        demo.setPremium(true);
        demo.setPremiumTier("PREMIUM");
        if (demo.getPremiumExpiresAt() == null || !demo.getPremiumExpiresAt().isAfter(Instant.now())) {
            demo.setPremiumExpiresAt(Instant.now().plus(365, ChronoUnit.DAYS));
        }
        demo.touch();
        userRepository.save(demo);
    }

    private void seedCommunity() {
        String adminId = userRepository.findByUsername("admin")
                .map(User::getId)
                .orElse("system");
        List<Document> games = List.of(
                d("id", "valorant", "name", "Valorant", "shortName", "VAL"),
                d("id", "league-of-legends", "name", "League of Legends", "shortName", "LOL"),
                d("id", "lien-quan", "name", "Liên Quân", "shortName", "AOV"),
                d("id", "free-fire", "name", "Free Fire", "shortName", "FF")
        );

        removeUnsupportedCommunityGames();

        for (Document game : games) {
            String gameId = game.getString("id");
            if (!mongoTemplate.exists(Query.query(Criteria.where("id").is(gameId)), "game_hubs")) {
                game.append("ownerId", adminId).append("createdAt", Instant.now());
                mongoTemplate.insert(game, "game_hubs");
            } else {
                mongoTemplate.updateFirst(
                        Query.query(Criteria.where("id").is(gameId)),
                        new Update()
                                .set("name", game.getString("name"))
                                .set("shortName", game.getString("shortName")),
                        "game_hubs"
                );
            }
            DefaultVoiceRoomNormalizationRunner.DefaultVoiceRoomSpec voiceRoom1 =
                    DefaultVoiceRoomNormalizationRunner.defaultVoiceRoomSpec(gameId, 1);
            DefaultVoiceRoomNormalizationRunner.DefaultVoiceRoomSpec voiceRoom2 =
                    DefaultVoiceRoomNormalizationRunner.defaultVoiceRoomSpec(gameId, 2);
            seedDefaultChannel(gameId + "_general", gameId, "general", "general", "TEXT", adminId, 1, null, null);
            seedDefaultChannel(gameId + "_voice_1", gameId, voiceRoom1.name(), "squad-room-1", "VOICE", adminId, 2, 10, voiceRoom1);
            seedDefaultChannel(gameId + "_voice_2", gameId, voiceRoom2.name(), "squad-room-2", "VOICE", adminId, 3, 10, voiceRoom2);
        }

        mongoTemplate.indexOps("game_hubs").ensureIndex(new Index().on("id", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("community_channels").ensureIndex(new Index().on("id", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("community_channels").ensureIndex(
                new Index().on("gameId", Sort.Direction.ASC).on("slug", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("channel_messages").ensureIndex(new Index().on("id", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("channel_messages").ensureIndex(
                new Index().on("channelId", Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC));
        mongoTemplate.indexOps("voice_room_members").ensureIndex(new Index().on("id", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("voice_room_members").ensureIndex(new Index().on("userId", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("voice_room_members").ensureIndex(
                new Index().on("roomId", Sort.Direction.ASC).on("userId", Sort.Direction.ASC).unique());
        mongoTemplate.indexOps("voice_session_audit").ensureIndex(
                new Index().on("roomId", Sort.Direction.ASC).on("userId", Sort.Direction.ASC).on("joinedAt", Sort.Direction.DESC));
        mongoTemplate.indexOps("voice_room_moderation").ensureIndex(
                new Index().on("roomId", Sort.Direction.ASC).on("userId", Sort.Direction.ASC).unique());
    }

    private void removeUnsupportedCommunityGames() {
        Query unsupportedChannels = Query.query(Criteria.where("gameId").nin(COMMUNITY_GAME_IDS));
        List<String> channelIds = mongoTemplate
                .find(unsupportedChannels, Document.class, "community_channels")
                .stream()
                .map(channel -> channel.getString("id"))
                .filter(id -> id != null && !id.isBlank())
                .toList();

        if (!channelIds.isEmpty()) {
            mongoTemplate.remove(Query.query(Criteria.where("channelId").in(channelIds)), "channel_messages");
            mongoTemplate.remove(Query.query(Criteria.where("roomId").in(channelIds)), "voice_room_members");
            mongoTemplate.remove(Query.query(Criteria.where("roomId").in(channelIds)), "voice_session_audit");
            mongoTemplate.remove(Query.query(Criteria.where("roomId").in(channelIds)), "voice_room_moderation");
        }
        mongoTemplate.remove(unsupportedChannels, "community_channels");
        mongoTemplate.remove(Query.query(Criteria.where("id").nin(COMMUNITY_GAME_IDS)), "game_hubs");
    }

    private void seedDefaultChannel(String id, String gameId, String name, String slug, String type,
                                    String ownerId, int position, Integer capacity,
                                    DefaultVoiceRoomNormalizationRunner.DefaultVoiceRoomSpec spec) {
        Query channelQuery = Query.query(Criteria.where("id").is(id));
        Document existing = mongoTemplate.findOne(channelQuery, Document.class, "community_channels");
        if (existing != null) {
            if ("VOICE".equals(type)) {
                DefaultVoiceRoomNormalizationRunner.normalizeVoiceRoomMetadata(mongoTemplate, existing, spec);
            }
            return;
        }
        String defaultPlayMode = spec != null ? spec.playMode() : "Casual";
        Document channel = d(
                "id", id,
                "gameId", gameId,
                "name", name,
                "slug", slug,
                "type", type,
                "livekitRoomName", "VOICE".equals(type) ? "voice_" + id : null,
                "ownerId", ownerId,
                "ownerUsername", "admin",
                "locked", false,
                "isDefault", true,
                "rankRequirement", "Tất cả rank",
                "playMode", defaultPlayMode,
                "position", position,
                "createdAt", Instant.now()
        );
        if ("VOICE".equals(type) && spec != null) {
            if (spec.description() != null && !spec.description().isBlank()) {
                channel.append("description", spec.description());
            }
            if (spec.personalityTags() != null && !spec.personalityTags().isEmpty()) {
                channel.append("personalityTags", spec.personalityTags());
            }
        }
        if (capacity != null) channel.append("capacity", capacity);
        mongoTemplate.insert(channel, "community_channels");
    }

    private static Document d(Object... values) {
        Document document = new Document();
        for (int index = 0; index < values.length; index += 2) {
            Object value = values[index + 1];
            if (value instanceof java.util.Map<?, ?> map) {
                value = new Document((java.util.Map<String, Object>) map);
            }
            document.append(String.valueOf(values[index]), value);
        }
        return document;
    }
}
