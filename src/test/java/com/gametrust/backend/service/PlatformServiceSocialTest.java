package com.gametrust.backend.service;

import com.gametrust.backend.config.OpenAiProperties;
import com.gametrust.backend.dto.platform.PlatformRequests.CreateFeedbackRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.CreatePostRequest;
import com.gametrust.backend.dto.platform.PlatformRequests.CreateReportRequest;
import com.gametrust.backend.exception.BadRequestException;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PlatformServiceSocialTest {

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private SocialFeedEventService socialFeedEvents;

    private PlatformService platformService;

    @BeforeEach
    void setUp() {
        OpenAiProperties props = new OpenAiProperties();
        props.setBaseUrl("https://api.openai.com/v1");
        platformService = new PlatformService(mongoTemplate, props, RestClient.builder(), socialFeedEvents);
    }

    @Test
    void formatRelativeTime_CoversAllIntervals() {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");

        assertEquals("Vừa xong", PlatformService.formatRelativeTime(now.minusSeconds(20), now, "fallback"));
        assertEquals("5 phút trước", PlatformService.formatRelativeTime(now.minus(5, ChronoUnit.MINUTES), now, "fallback"));
        assertEquals("3 giờ trước", PlatformService.formatRelativeTime(now.minus(3, ChronoUnit.HOURS), now, "fallback"));
        assertEquals("12 ngày trước", PlatformService.formatRelativeTime(now.minus(12, ChronoUnit.DAYS), now, "fallback"));
        assertEquals("1 tháng trước", PlatformService.formatRelativeTime(now.minus(35, ChronoUnit.DAYS), now, "fallback"));
        assertEquals("1 năm trước", PlatformService.formatRelativeTime(now.minus(400, ChronoUnit.DAYS), now, "fallback"));
        assertEquals("fallback", PlatformService.formatRelativeTime(null, now, "fallback"));
    }

    @Test
    void getPosts_RecomputesTimeAndCleansLegacyNowAndActive() {
        Instant oldCreatedAt = Instant.now().minus(35, ChronoUnit.DAYS);
        Document oldPost = new Document()
                .append("id", "post_old1")
                .append("authorId", "u1")
                .append("username", "toanbui")
                .append("timezone", "NOW")
                .append("game", "Active")
                .append("tag", "LFG")
                .append("time", "Just now")
                .append("content", "test old post")
                .append("createdAt", Date.from(oldCreatedAt));

        Document likeDoc = new Document("_id", "post_old1:u2").append("postId", "post_old1");
        Document commentDoc = new Document("postId", "post_old1");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_posts")))
                .thenReturn(List.of(oldPost));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_post_likes")))
                .thenReturn(List.of(likeDoc));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_post_comments")))
                .thenReturn(List.of(commentDoc));

        List<Map<String, Object>> posts = platformService.getPosts("ALL", "u2");

        assertEquals(1, posts.size());
        Map<String, Object> post = posts.get(0);
        assertEquals("1 tháng trước", post.get("time"));
        assertEquals("", post.get("timezone"));
        assertEquals("", post.get("game"));
        assertEquals(oldCreatedAt.truncatedTo(ChronoUnit.MILLIS).toString(), post.get("createdAt"));
        assertEquals(1L, post.get("likes"));
        assertEquals(1L, post.get("comments"));
        assertEquals(true, post.get("liked"));
    }

    @Test
    void createPost_RemovesInternalMongoIdAndPreservesBusinessFields() {
        CreatePostRequest req = new CreatePostRequest("Tìm team đánh giải", "tournament", "Valorant");
        when(mongoTemplate.insert(any(Map.class), eq("social_posts"))).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> inserted = invocation.getArgument(0);
            inserted.put("_id", "mongo_internal_object_id");
            return inserted;
        });

        Map<String, Object> created = platformService.createPost(req, "tin", "u1");

        assertFalse(created.containsKey("_id"), "Response must not expose internal MongoDB _id");
        assertNotNull(created.get("id"));
        assertTrue(String.valueOf(created.get("id")).startsWith("post_"));
        assertEquals("u1", created.get("authorId"));
        assertEquals("tin", created.get("username"));
        assertEquals("TOURNAMENT", created.get("tag"));
        assertEquals("Valorant", created.get("game"));
        assertEquals("", created.get("timezone"));
        assertEquals("Vừa xong", created.get("time"));
        assertNotNull(created.get("createdAt"));
        verify(mongoTemplate).insert(any(Map.class), eq("social_posts"));
        verify(socialFeedEvents).publish(eq("POST_CREATED"), anyString());
    }

    @Test
    void createPost_NoGameUsesEmptyGameAndChosenTag() {
        CreatePostRequest req = new CreatePostRequest("Tìm team đánh giải", "tournament", "   ");

        Map<String, Object> created = platformService.createPost(req, "tin", "u1");

        assertFalse(created.containsKey("_id"));
        assertEquals("TOURNAMENT", created.get("tag"));
        assertEquals("", created.get("game"));
        assertEquals("", created.get("timezone"));
        assertEquals("Vừa xong", created.get("time"));
        assertNotNull(created.get("createdAt"));
        verify(mongoTemplate).insert(any(Map.class), eq("social_posts"));
        verify(socialFeedEvents).publish(eq("POST_CREATED"), anyString());
    }

    @Test
    void deletePost_AdminCanDeleteOtherUsersPost() {
        Document existing = new Document("id", "post_spam").append("authorId", "other_user").append("username", "spammer");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("social_posts"))).thenReturn(existing);

        platformService.deletePost("post_spam", "admin", "admin_id", true);

        verify(mongoTemplate).remove(any(Query.class), eq("social_post_likes"));
        verify(mongoTemplate).remove(any(Query.class), eq("social_post_comments"));
        verify(mongoTemplate).remove(any(Query.class), eq("social_posts"));
        verify(socialFeedEvents).publish("POST_DELETED", "post_spam");
    }

    @Test
    void deletePost_NonOwnerNonModeratorThrowsAccessDenied() {
        Document existing = new Document("id", "post_other").append("authorId", "owner_id").append("username", "owner");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("social_posts"))).thenReturn(existing);

        assertThrows(AccessDeniedException.class,
                () -> platformService.deletePost("post_other", "random", "random_id", false));
        verify(mongoTemplate, never()).remove(any(Query.class), eq("social_posts"));
    }

    @Test
    void getPostComments_IncludesServerComputedTimeAndPreservesCreatedAt() {
        Instant commentTime = Instant.now().minus(3, ChronoUnit.HOURS);
        Document post = new Document("id", "post_1");
        Document comment = new Document("id", "comment_1")
                .append("postId", "post_1")
                .append("username", "tin")
                .append("content", "ok")
                .append("createdAt", Date.from(commentTime));

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("social_posts"))).thenReturn(post);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_post_comments")))
                .thenReturn(List.of(comment));

        List<Map<String, Object>> comments = platformService.getPostComments("post_1");

        assertEquals(1, comments.size());
        assertEquals(commentTime.truncatedTo(ChronoUnit.MILLIS).toString(), comments.get(0).get("createdAt"));
        assertEquals("3 giờ trước", comments.get(0).get("time"));
        assertFalse(comments.get(0).containsKey("_id"));
    }

    @Test
    void createPostComment_IncludesTimeWithoutPersistingRelativeTimeToMongo() {
        Document post = new Document("id", "post_1");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("social_posts"))).thenReturn(post);

        org.mockito.ArgumentCaptor<Document> captor = org.mockito.ArgumentCaptor.forClass(Document.class);
        Map<String, Object> created = platformService.createPostComment("post_1", "GGWP!", "tin", "u1");

        verify(mongoTemplate).insert(captor.capture(), eq("social_post_comments"));
        Document persisted = captor.getValue();
        assertFalse(persisted.containsKey("time"), "Relative display time must not be persisted in MongoDB");
        assertNotNull(persisted.get("createdAt"));

        assertEquals("Vừa xong", created.get("time"));
        assertNotNull(created.get("createdAt"));
        assertFalse(created.containsKey("_id"));
        verify(socialFeedEvents).publish("COMMENT_CREATED", "post_1");
    }

    @Test
    void getPostsAndComments_BatchHydrateUserAvatarsWithoutNPlusOne() {
        Document post1 = new Document("id", "post_a").append("username", "UserOne").append("content", "hi");
        Document post2 = new Document("id", "post_b").append("username", "UserTwo").append("content", "yo");
        Document post3 = new Document("id", "post_c").append("username", "UserOne").append("content", "gg");

        Document u1 = new Document("username", "UserOne")
                .append("avatarUrl", "data:image/png;base64,AQID")
                .append("avatarDecoration", "gold-crown");
        Document u2 = new Document("username", "UserTwo")
                .append("avatarUrl", "bg-gt-cyan/20 border-gt-cyan text-gt-cyan");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_posts")))
                .thenReturn(List.of(post1, post2, post3));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_post_likes")))
                .thenReturn(List.of());
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("social_post_comments")))
                .thenReturn(List.of());
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("users")))
                .thenReturn(List.of(u1, u2));

        List<Map<String, Object>> posts = platformService.getPosts("ALL", "u1");
        assertEquals(3, posts.size());
        assertEquals("data:image/png;base64,AQID", posts.get(0).get("avatarUrl"));
        assertEquals("gold-crown", posts.get(0).get("avatarDecoration"));
        assertEquals("bg-gt-cyan/20 border-gt-cyan text-gt-cyan", posts.get(1).get("avatarUrl"));
        assertEquals("data:image/png;base64,AQID", posts.get(2).get("avatarUrl"));

        verify(mongoTemplate, times(1)).find(any(Query.class), eq(Document.class), eq("users"));
    }

    @Test
    void feedback_CreateListAndUpdateStatus_WorksAndRejectsInvalidStatus() {
        CreateFeedbackRequest req = new CreateFeedbackRequest(
                "bug",
                "Lỗi nút mời đội",
                "Khi bấm mời đội lần 2 cần thông báo rõ ràng hơn.",
                "/squad-finder"
        );
        Map<String, Object> created = platformService.createFeedback(req, "tin", "u1");

        assertTrue(String.valueOf(created.get("id")).startsWith("FB-"));
        assertEquals("BUG", created.get("category"));
        assertEquals("OPEN", created.get("status"));
        assertEquals("tin", created.get("username"));
        assertEquals("/squad-finder", created.get("pageUrl"));
        verify(mongoTemplate).insert(any(Document.class), eq("user_feedback"));

        Document stored = new Document("id", "FB-12345678")
                .append("username", "tin")
                .append("category", "BUG")
                .append("title", "Lỗi nút mời đội")
                .append("status", "OPEN")
                .append("createdAt", Date.from(Instant.now()));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("user_feedback")))
                .thenReturn(stored);

        Map<String, Object> updated = platformService.updateFeedbackStatus("FB-12345678", "resolved");
        assertEquals("RESOLVED", updated.get("status"));

        assertThrows(BadRequestException.class,
                () -> platformService.updateFeedbackStatus("FB-12345678", "INVALID_STATE"));
    }

    @Test
    void createPost_BlocksProfanityAndLogsAutoModerationReport() {
        CreatePostRequest req = new CreatePostRequest("Chơi như thằng chó dmm", "LFG", "Valorant");

        assertThrows(BadRequestException.class,
                () -> platformService.createPost(req, "toxicPoster", "u99"));

        verify(mongoTemplate, never()).insert(any(Map.class), eq("social_posts"));
        verify(mongoTemplate).insert(any(Map.class), eq("reputation_reports"));
    }

    @Test
    void createReport_NormalizesTargetTypeAndSetsUserReportSource() {
        Map<String, Object> clanReport = platformService.createReport(
                new CreateReportRequest("bad_clan", "TOS_VIOLATION", "Quảng cáo lừa đảo nạp lậu", "clan"),
                "reporterOne"
        );
        assertEquals("CLAN", clanReport.get("targetType"));
        assertEquals("USER_REPORT", clanReport.get("source"));
        assertEquals("red", clanReport.get("badgeColor"));

        Map<String, Object> fallbackReport = platformService.createReport(
                new CreateReportRequest("some_player", "AFK", "Thoát trận giữa chừng", "UNKNOWN_TARGET"),
                "reporterOne"
        );
        assertEquals("PLAYER", fallbackReport.get("targetType"));
    }

    @Test
    void getMetrics_ComputesLiveValuesAndZeroFallback() {
        when(mongoTemplate.findAll(Document.class, "users")).thenReturn(List.of());
        when(mongoTemplate.findAll(Document.class, "voice_room_members")).thenReturn(List.of());
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("player_profiles"))).thenReturn(List.of());
        when(mongoTemplate.findAll(Document.class, "reputation_reports")).thenReturn(List.of());
        when(mongoTemplate.findAll(Document.class, "reputation_reviews")).thenReturn(List.of());

        Map<String, Object> emptyMetrics = platformService.getMetrics();
        assertEquals(0.0, emptyMetrics.get("avgRepScore"));
        assertEquals(0L, emptyMetrics.get("squadsFormed"));
        assertEquals(0L, emptyMetrics.get("activeNow"));
        assertEquals(0.0, emptyMetrics.get("toxicityRate"));
        assertEquals(0, emptyMetrics.get("totalReviews"));

        when(mongoTemplate.findAll(Document.class, "users")).thenReturn(List.of(
                new Document("_id", "u1").append("username", "demo").append("reputationScore", 95),
                new Document("_id", "u2").append("username", "tin").append("reputationScore", 85)
        ));
        when(mongoTemplate.count(any(Query.class), eq("player_invites"))).thenReturn(3L);
        when(mongoTemplate.count(any(Query.class), eq("community_channels"))).thenReturn(2L);
        when(mongoTemplate.findAll(Document.class, "reputation_reviews")).thenReturn(List.of(
                new Document("id", "r1").append("stars", 5),
                new Document("id", "r2").append("stars", 3)
        ));

        Map<String, Object> liveMetrics = platformService.getMetrics();
        assertEquals(9.0, liveMetrics.get("avgRepScore"));
        assertEquals(5L, liveMetrics.get("squadsFormed"));
        assertEquals(2, liveMetrics.get("totalReviews"));
        @SuppressWarnings("unchecked")
        Map<String, Long> starCounts = (Map<String, Long>) liveMetrics.get("starCounts");
        assertEquals(1L, starCounts.get("5"));
        assertEquals(1L, starCounts.get("3"));
    }

    @Test
    void getTopPlayers_RanksRealUsersWithProfileInfo() {
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("users"))).thenReturn(List.of(
                new Document("_id", "u1").append("username", "demo").append("reputationScore", 98)
        ));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("player_profiles"))).thenReturn(List.of(
                new Document("userId", "u1").append("game", "Valorant").append("rank", "Kim Cương")
        ));

        List<Map<String, Object>> top = platformService.getTopPlayers();
        assertEquals(1, top.size());
        assertEquals("demo", top.get(0).get("name"));
        assertEquals("Valorant", top.get(0).get("game"));
        assertEquals("Kim Cương", top.get(0).get("tier"));
        assertEquals("9.8", top.get(0).get("rep"));
    }

    @Test
    void getPublicReportSummaries_StripsReporterAndReasonFields() {
        Document sensitiveDoc = new Document()
                .append("id", "#RPT_999")
                .append("type", "TOXICITY")
                .append("targetType", "PLAYER")
                .append("source", "USER_REPORT")
                .append("user", "TARGET_USER")
                .append("status", "PENDING")
                .append("badgeColor", "red")
                .append("reporter", "secret_reporter_username")
                .append("reason", "Private abuse reason details")
                .append("resolution", "Internal admin note");

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("reputation_reports")))
                .thenReturn(List.of(sensitiveDoc));

        var summaries = platformService.getPublicReportSummaries();
        assertEquals(1, summaries.size());
        assertEquals("#RPT_999", summaries.get(0).id());
        assertEquals("TARGET_USER", summaries.get(0).user());
        assertEquals("red", summaries.get(0).badgeColor());
    }
}
