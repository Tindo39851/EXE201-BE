package com.gametrust.backend.service;

import com.gametrust.backend.config.OpenAiProperties;
import com.gametrust.backend.dto.platform.PlatformRequests.TournamentRegistrationRequest;
import com.gametrust.backend.exception.BadRequestException;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TournamentRegistrationIntegrityTest {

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
    @DisplayName("First registration succeeds using stable accountId and increments counter")
    void firstRegistrationSucceedsAndStoresAccountId() {
        Document tournament = new Document("id", "tourn_1")
                .append("status", "OPEN")
                .append("maxTeams", 16)
                .append("registeredTeams", 0);
        Document reserved = new Document(tournament).append("registeredTeams", 1);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenReturn(tournament);
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(false);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments")))
                .thenReturn(reserved);

        Map<String, Object> res = platformService.registerTournament(
                "tourn_1",
                new TournamentRegistrationRequest("Saigon Phantom", "cap#1111"),
                "acc-id-1",
                "playerOne"
        );

        assertEquals(true, res.get("success"));
        @SuppressWarnings("unchecked")
        var insertCaptor = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(mongoTemplate).insert(insertCaptor.capture(), eq("tournament_registrations"));
        assertEquals("acc-id-1", insertCaptor.getValue().get("registeredBy"));
        assertEquals("playerOne", insertCaptor.getValue().get("registeredByUsername"));
    }

    @Test
    @DisplayName("Same account registering twice is rejected with BadRequestException without incrementing counter")
    void duplicateAccountRegistrationRejected() {
        Document tournament = new Document("id", "tourn_1")
                .append("status", "OPEN")
                .append("maxTeams", 16)
                .append("registeredTeams", 1);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenReturn(tournament);
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(true);

        assertThrows(BadRequestException.class, () ->
                platformService.registerTournament(
                        "tourn_1",
                        new TournamentRegistrationRequest("Team B", "cap#2222"),
                        "acc-id-1",
                        "renamedUsername"
                ));

        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments"));
        verify(mongoTemplate, never()).insert(any(Map.class), eq("tournament_registrations"));
    }

    @Test
    @DisplayName("Different account can register on the same tournament when capacity allows")
    void differentAccountCanRegister() {
        Document tournament = new Document("id", "tourn_1")
                .append("status", "OPEN")
                .append("maxTeams", 16)
                .append("registeredTeams", 1);
        Document reserved = new Document(tournament).append("registeredTeams", 2);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenReturn(tournament);
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(false);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments")))
                .thenReturn(reserved);

        Map<String, Object> res = platformService.registerTournament(
                "tourn_1",
                new TournamentRegistrationRequest("Team Other", "cap#3333"),
                "acc-id-2",
                "playerTwo"
        );

        assertEquals(true, res.get("success"));
    }

    @Test
    @DisplayName("Rejects registration when tournament already reached maxTeams")
    void rejectsWhenMaxTeamsReached() {
        Document tournament = new Document("id", "tourn_1")
                .append("status", "OPEN")
                .append("maxTeams", 2)
                .append("registeredTeams", 2);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenReturn(tournament);
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(false);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments")))
                .thenReturn(null);

        assertThrows(BadRequestException.class, () ->
                platformService.registerTournament(
                        "tourn_1",
                        new TournamentRegistrationRequest("Late Team", "cap#4444"),
                        "acc-id-3",
                        "playerThree"
                ));

        verify(mongoTemplate, never()).insert(any(Map.class), eq("tournament_registrations"));
    }

    @Test
    @DisplayName("Concurrent registrations with 1 remaining slot allow at most one success")
    void concurrentRegistrationsForSingleRemainingSlotAllowAtMostOneSuccess() throws Exception {
        final Object dbLock = new Object();
        final AtomicInteger registeredCounter = new AtomicInteger(1);
        final int maxTeams = 2;
        final Set<String> registeredAccounts = Collections.synchronizedSet(new HashSet<>(List.of("existing-acc")));

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenAnswer(inv -> {
                    synchronized (dbLock) {
                        return new Document("id", "tourn_race")
                                .append("status", "OPEN")
                                .append("maxTeams", maxTeams)
                                .append("registeredTeams", registeredCounter.get());
                    }
                });
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(false);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments")))
                .thenAnswer(inv -> {
                    Query q = inv.getArgument(0, Query.class);
                    String qJson = q.getQueryObject().toJson();
                    synchronized (dbLock) {
                        if (qJson.contains("$lt") && registeredCounter.get() < maxTeams) {
                            int next = registeredCounter.incrementAndGet();
                            return new Document("id", "tourn_race")
                                    .append("maxTeams", maxTeams)
                                    .append("registeredTeams", next);
                        }
                        return null;
                    }
                });
        when(mongoTemplate.insert(any(Map.class), eq("tournament_registrations")))
                .thenAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> doc = inv.getArgument(0, Map.class);
                    String acc = String.valueOf(doc.get("registeredBy"));
                    if (!registeredAccounts.add(acc)) {
                        throw new DuplicateKeyException("duplicate");
                    }
                    return doc;
                });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger rejections = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final String accId = "racer-" + i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    platformService.registerTournament(
                            "tourn_race",
                            new TournamentRegistrationRequest("Squad " + accId, accId + "#1"),
                            accId,
                            accId
                    );
                    successes.incrementAndGet();
                } catch (BadRequestException ex) {
                    rejections.incrementAndGet();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdownNow();

        assertEquals(1, successes.get());
        assertEquals(1, rejections.get());
        assertEquals(2, registeredCounter.get());
    }

    @Test
    @DisplayName("Insert runtime failure triggers slot compensation so counter is restored")
    void insertFailureCompensatesCounter() {
        Document tournament = new Document("id", "tourn_err")
                .append("status", "OPEN")
                .append("maxTeams", 16)
                .append("registeredTeams", 3);
        Document reserved = new Document(tournament).append("registeredTeams", 4);
        Document compensated = new Document(tournament).append("registeredTeams", 3);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenReturn(tournament);
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(false);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments")))
                .thenReturn(reserved, compensated);
        when(mongoTemplate.insert(any(Map.class), eq("tournament_registrations")))
                .thenThrow(new IllegalStateException("Simulated DB write failure"));

        assertThrows(IllegalStateException.class, () ->
                platformService.registerTournament(
                        "tourn_err",
                        new TournamentRegistrationRequest("Fail Team", "cap#9"),
                        "acc-err",
                        "errUser"
                ));

        verify(mongoTemplate, times(2)).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments"));
    }

    @Test
    @DisplayName("DuplicateKeyException translates to BadRequestException and compensates reserved slot")
    void duplicateKeyExceptionCompensatesAndTranslatesToBadRequest() {
        Document tournament = new Document("id", "tourn_dup")
                .append("status", "OPEN")
                .append("maxTeams", 16)
                .append("registeredTeams", 1);
        Document reserved = new Document(tournament).append("registeredTeams", 2);
        Document compensated = new Document(tournament).append("registeredTeams", 1);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("tournaments")))
                .thenReturn(tournament);
        when(mongoTemplate.exists(any(Query.class), eq("tournament_registrations")))
                .thenReturn(false);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments")))
                .thenReturn(reserved, compensated);
        when(mongoTemplate.insert(any(Map.class), eq("tournament_registrations")))
                .thenThrow(new DuplicateKeyException("E11000 duplicate key"));

        BadRequestException ex = assertThrows(BadRequestException.class, () ->
                platformService.registerTournament(
                        "tourn_dup",
                        new TournamentRegistrationRequest("Dup Team", "cap#8"),
                        "acc-dup",
                        "dupUser"
                ));

        assertTrue(ex.getMessage().contains("đã đăng ký"));
        verify(mongoTemplate, times(2)).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Document.class), eq("tournaments"));
    }
}
