package com.gametrust.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gametrust.backend.dto.payment.CreatePaymentRequest;
import com.gametrust.backend.dto.payment.PaymentResponse;
import com.gametrust.backend.entity.User;
import com.gametrust.backend.entity.WalletTransaction;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.exception.UnauthorizedException;
import com.gametrust.backend.repository.UserRepository;
import com.gametrust.backend.repository.WalletTransactionRepository;
import com.mongodb.client.result.UpdateResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import vn.payos.PayOS;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PayOS payOS;

    @Mock
    private WalletTransactionRepository transactionRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private Environment environment;

    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        paymentService = new PaymentService(
                payOS,
                transactionRepository,
                userRepository,
                mongoTemplate,
                new ObjectMapper(),
                environment
        );
    }

    @Test
    @DisplayName("Should reject deposit amount less than 10,000 VND (10k)")
    void shouldRejectDepositAmountLessThanTenThousandVnd() {
        CreatePaymentRequest request = new CreatePaymentRequest();
        request.setAmountVnd(5000L); // 5k < 10k

        assertThrows(BadRequestException.class, () ->
                paymentService.createPaymentLink(request, "user123", "User")
        );
    }

    @Test
    @DisplayName("Should reject deposit amount exceeding 50,000,000 VND limit")
    void shouldRejectDepositAmountExceedingLimit() {
        CreatePaymentRequest request = new CreatePaymentRequest();
        request.setAmountVnd(60000000L);

        assertThrows(BadRequestException.class, () ->
                paymentService.createPaymentLink(request, "user123", "User")
        );
    }

    @Test
    @DisplayName("Should create a fixed 49,000 VND direct Premium PayOS order")
    void shouldCreateDirectPremiumOrder() {
        when(transactionRepository.countByUserIdAndStatusAndCreatedAtAfter(anyString(), eq("PENDING"), any(Instant.class)))
                .thenReturn(0L);
        when(transactionRepository.findByOrderCode(anyLong())).thenReturn(Optional.empty());
        when(transactionRepository.findByDescription(anyString())).thenReturn(Optional.empty());
        when(environment.getProperty("app.frontend.url", "http://localhost:3000")).thenReturn("http://localhost:3000");
        when(environment.getProperty("payos.client-id", "")).thenReturn("");
        when(environment.getProperty("payos.checksum-key", "")).thenReturn("");

        PaymentResponse response = paymentService.createPremiumPaymentLink("user123", "User");

        ArgumentCaptor<WalletTransaction> transactionCaptor = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(transactionRepository).save(transactionCaptor.capture());
        WalletTransaction transaction = transactionCaptor.getValue();
        assertEquals(49000, response.getAmountVnd());
        assertEquals(49000, transaction.getAmountVnd());
        assertEquals(PaymentService.PURPOSE_PREMIUM_SUBSCRIPTION, transaction.getPurpose());
        assertEquals("PENDING", transaction.getStatus());
    }

    @Test
    @DisplayName("Should reject direct Premium order when user already has active Premium")
    void shouldRejectDirectPremiumOrderWhenUserAlreadyHasActivePremium() {
        User activePremiumUser = new User();
        activePremiumUser.setId("user123");
        activePremiumUser.setPremium(true);
        activePremiumUser.setPremiumExpiresAt(Instant.now().plusSeconds(86400));
        when(userRepository.findById("user123")).thenReturn(Optional.of(activePremiumUser));

        assertThrows(BadRequestException.class,
                () -> paymentService.createPremiumPaymentLink("user123", "User"));

        verify(transactionRepository, never()).save(any(WalletTransaction.class));
    }

    @Test
    @DisplayName("Successful Premium payment grants entitlement without crediting wallet")
    void shouldFulfillPremiumPaymentWithoutCreditingWallet() {
        WalletTransaction tx = new WalletTransaction(889900L, "owner-id", "Owner", 1.93, 49000, "GT889900");
        tx.setPurpose(PaymentService.PURPOSE_PREMIUM_SUBSCRIPTION);
        tx.setStatus("SUCCESS");

        User user = new User();
        user.setId("owner-id");
        user.setUsername("Owner");
        user.setWalletBalance(125000);
        when(userRepository.findById("owner-id")).thenReturn(Optional.of(user));
        when(mongoTemplate.updateFirst(any(), any(), eq(User.class)))
                .thenReturn(UpdateResult.acknowledged(1L, 1L, null));
        when(mongoTemplate.updateFirst(any(), any(), eq(WalletTransaction.class)))
                .thenReturn(UpdateResult.acknowledged(1L, 1L, null));

        paymentService.ensureUserBalanceCredited(tx);

        ArgumentCaptor<Update> userUpdateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(any(), userUpdateCaptor.capture(), eq(User.class));
        org.bson.Document updateDocument = userUpdateCaptor.getValue().getUpdateObject();
        org.bson.Document setDocument = updateDocument.get("$set", org.bson.Document.class);
        org.bson.Document incDocument = updateDocument.get("$inc", org.bson.Document.class);
        assertEquals(Boolean.TRUE, setDocument.get("isPremium"));
        assertEquals("PREMIUM", setDocument.get("premiumTier"));
        assertTrue(incDocument == null || !incDocument.containsKey("walletBalance"));
        assertTrue(tx.isCredited());
        assertFalse(updateDocument.isEmpty());
    }

    @Test
    @DisplayName("Should reject creation when pending orders limit reached (Anti-Spam)")
    void shouldRejectWhenPendingOrdersLimitReached() {
        CreatePaymentRequest request = new CreatePaymentRequest();
        request.setAmountVnd(50000L);

        when(transactionRepository.countByUserIdAndStatusAndCreatedAtAfter(anyString(), eq("PENDING"), any(Instant.class)))
                .thenReturn(5L);

        assertThrows(BadRequestException.class, () ->
                paymentService.createPaymentLink(request, "user123", "User")
        );
    }

    @Test
    @DisplayName("Should not expose another user's payment status")
    void shouldRejectPaymentStatusForDifferentUser() {
        WalletTransaction transaction = new WalletTransaction(123456L, "owner-id", "Owner", 1.97, 50000, "GT123456");
        when(transactionRepository.findByOrderCode(123456L)).thenReturn(Optional.of(transaction));

        assertThrows(UnauthorizedException.class, () ->
                paymentService.checkPaymentStatus(123456L, "attacker-id", false)
        );
    }

    @Test
    @DisplayName("Should not let a user simulate success for another user's payment")
    void shouldRejectSimulationForDifferentUser() {
        WalletTransaction transaction = new WalletTransaction(654321L, "owner-id", "Owner", 1.97, 50000, "GT654321");
        when(environment.acceptsProfiles(any(org.springframework.core.env.Profiles.class))).thenReturn(false);
        when(environment.getProperty("PAYMENT_DEV_SIMULATION_ENABLED", Boolean.class)).thenReturn(true);
        when(transactionRepository.findByOrderCode(654321L)).thenReturn(Optional.of(transaction));

        assertThrows(UnauthorizedException.class, () ->
                paymentService.simulateSuccess(654321L, "attacker-id", false)
        );
    }

    @Test
    @DisplayName("Should reject payment simulation unless explicitly enabled")
    void shouldRejectSimulationWhenDisabled() {
        when(environment.acceptsProfiles(any(org.springframework.core.env.Profiles.class))).thenReturn(false);
        when(environment.getProperty("PAYMENT_DEV_SIMULATION_ENABLED", Boolean.class)).thenReturn(false);
        assertThrows(BadRequestException.class, () ->
                paymentService.simulateSuccess(654321L, "owner-id", false)
        );
    }

    @Test
    @DisplayName("Should allow owner to cancel a pending order")
    void shouldAllowOwnerToCancelPendingOrder() {
        WalletTransaction tx = new WalletTransaction(777888L, "owner-id", "Owner", 1.97, 50000, "GT777888");
        tx.setStatus("PENDING");
        when(transactionRepository.findByOrderCode(777888L)).thenReturn(Optional.of(tx));
        when(mongoTemplate.updateFirst(any(), any(), eq(WalletTransaction.class)))
                .thenReturn(UpdateResult.acknowledged(1L, 1L, null));

        assertTrue(paymentService.cancelPendingOrder(777888L, "owner-id", false));
        verify(mongoTemplate).updateFirst(any(), any(), eq(WalletTransaction.class));
    }

    @Test
    @DisplayName("Should reject cancelling when order transitioned concurrently")
    void shouldRejectCancelWhenOrderTransitionedConcurrently() {
        WalletTransaction tx = new WalletTransaction(777888L, "owner-id", "Owner", 1.97, 50000, "GT777888");
        tx.setStatus("PENDING");
        when(transactionRepository.findByOrderCode(777888L)).thenReturn(Optional.of(tx));
        when(mongoTemplate.updateFirst(any(), any(), eq(WalletTransaction.class)))
                .thenReturn(UpdateResult.acknowledged(0L, 0L, null));

        assertThrows(BadRequestException.class, () ->
                paymentService.cancelPendingOrder(777888L, "owner-id", false)
        );
    }

    @Test
    @DisplayName("Should never credit CANCELLED or FAILED transaction")
    void shouldNeverCreditCancelledOrFailedTransaction() {
        WalletTransaction cancelledTx = new WalletTransaction(777889L, "owner-id", "Owner", 1.97, 50000, "GT777889");
        cancelledTx.setStatus("CANCELLED");
        WalletTransaction failedTx = new WalletTransaction(777890L, "owner-id", "Owner", 1.97, 50000, "GT777890");
        failedTx.setStatus("FAILED");

        paymentService.ensureUserBalanceCredited(cancelledTx);
        paymentService.ensureUserBalanceCredited(failedTx);

        verify(mongoTemplate, never()).updateFirst(any(), any(), eq(com.gametrust.backend.entity.User.class));
        verify(mongoTemplate, never()).updateFirst(any(), any(), eq(WalletTransaction.class));
    }

    @Test
    @DisplayName("Should reject cancelling another user's pending order")
    void shouldRejectCancellingAnotherUsersPendingOrder() {
        WalletTransaction tx = new WalletTransaction(777888L, "owner-id", "Owner", 1.97, 50000, "GT777888");
        tx.setStatus("PENDING");
        when(transactionRepository.findByOrderCode(777888L)).thenReturn(Optional.of(tx));

        assertThrows(UnauthorizedException.class, () ->
                paymentService.cancelPendingOrder(777888L, "other-user", false)
        );
    }

    @Test
    @DisplayName("Should reject cancelling an already completed order")
    void shouldRejectCancellingAlreadyCompletedOrder() {
        WalletTransaction tx = new WalletTransaction(777888L, "owner-id", "Owner", 1.97, 50000, "GT777888");
        tx.setStatus("SUCCESS");
        when(transactionRepository.findByOrderCode(777888L)).thenReturn(Optional.of(tx));

        assertThrows(BadRequestException.class, () ->
                paymentService.cancelPendingOrder(777888L, "owner-id", false)
        );
    }

    @Test
    @DisplayName("Wallet Premium purchase rejects active Premium user without touching wallet")
    void shouldRejectWalletSubscribeWhenAlreadyActivePremium() {
        User activeUser = new User("member", "m@gt.vn", "pw", com.gametrust.backend.entity.Role.MEMBER);
        activeUser.setId("u-prem");
        activeUser.setWalletBalance(200_000.0);
        activeUser.setPremium(true);
        activeUser.setPremiumTier("PREMIUM");
        activeUser.setPremiumExpiresAt(Instant.now().plus(15, ChronoUnit.DAYS));
        when(userRepository.findById("u-prem")).thenReturn(Optional.of(activeUser));

        assertThrows(BadRequestException.class,
                () -> paymentService.subscribePremium("u-prem", "member"));

        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(User.class));
        verify(transactionRepository, never()).save(any(WalletTransaction.class));
        assertEquals(200_000.0, activeUser.getWalletBalance());
    }

    @Test
    @DisplayName("Wallet Premium purchase succeeds for eligible non-Premium user with sufficient balance")
    void shouldDeductWalletAndActivatePremiumWhenEligible() {
        User eligible = new User("member", "m@gt.vn", "pw", com.gametrust.backend.entity.Role.MEMBER);
        eligible.setId("u-ok");
        eligible.setWalletBalance(100_000.0);
        eligible.setPremium(false);
        when(userRepository.findById("u-ok")).thenReturn(Optional.of(eligible));

        User updated = new User("member", "m@gt.vn", "pw", com.gametrust.backend.entity.Role.MEMBER);
        updated.setId("u-ok");
        updated.setWalletBalance(51_000.0);
        updated.setPremium(true);
        updated.setPremiumTier("PREMIUM");
        updated.setPremiumExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));

        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(User.class)))
                .thenReturn(updated);

        var response = paymentService.subscribePremium("u-ok", "member");

        assertTrue(response.isPremium());
        assertEquals(51_000.0, response.getWalletBalance());

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).findAndModify(queryCaptor.capture(), any(Update.class), any(FindAndModifyOptions.class), eq(User.class));
        String serializedQuery = queryCaptor.getValue().getQueryObject().toString();
        assertTrue(serializedQuery.contains("walletBalance"));
        assertTrue(serializedQuery.contains("isPremium"));
        verify(transactionRepository, times(1)).save(any(WalletTransaction.class));
    }

    @Test
    @DisplayName("Wallet Premium purchase fails without activating Premium when balance is insufficient")
    void shouldRejectWalletSubscribeWhenBalanceInsufficient() {
        User poorUser = new User("poor", "p@gt.vn", "pw", com.gametrust.backend.entity.Role.MEMBER);
        poorUser.setId("u-poor");
        poorUser.setWalletBalance(10_000.0);
        poorUser.setPremium(false);
        when(userRepository.findById("u-poor")).thenReturn(Optional.of(poorUser));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(User.class)))
                .thenReturn(null);

        assertThrows(BadRequestException.class,
                () -> paymentService.subscribePremium("u-poor", "poor"));

        assertFalse(poorUser.isPremium());
        verify(transactionRepository, never()).save(any(WalletTransaction.class));
    }

    @Test
    @DisplayName("Concurrent wallet Premium purchases allow at most one success and deduct wallet only once")
    void shouldAllowAtMostOneSuccessUnderConcurrentWalletSubscribe() throws Exception {
        final Object dbLock = new Object();
        User sharedUser = new User("race", "r@gt.vn", "pw", com.gametrust.backend.entity.Role.MEMBER);
        sharedUser.setId("u-race");
        sharedUser.setWalletBalance(120_000.0);
        sharedUser.setPremium(false);

        when(userRepository.findById("u-race")).thenAnswer(inv -> {
            synchronized (dbLock) {
                User copy = new User(sharedUser.getUsername(), sharedUser.getEmail(), "pw", sharedUser.getRole());
                copy.setId(sharedUser.getId());
                copy.setWalletBalance(sharedUser.getWalletBalance());
                copy.setPremium(sharedUser.isPremium());
                copy.setPremiumTier(sharedUser.getPremiumTier());
                copy.setPremiumExpiresAt(sharedUser.getPremiumExpiresAt());
                return Optional.of(copy);
            }
        });

        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(User.class)))
                .thenAnswer(inv -> {
                    Query q = inv.getArgument(0, Query.class);
                    Update u = inv.getArgument(1, Update.class);
                    String qText = q.getQueryObject().toString();
                    synchronized (dbLock) {
                        // Simulate MongoDB atomic filter: walletBalance >= 49000 AND not active premium
                        boolean hasBalance = sharedUser.getWalletBalance() >= 49_000.0;
                        boolean notActive = !sharedUser.hasActivePremium();
                        if (!qText.contains("isPremium") || !hasBalance || !notActive) {
                            return null;
                        }
                        sharedUser.setWalletBalance(sharedUser.getWalletBalance() - 49_000.0);
                        sharedUser.setPremium(true);
                        sharedUser.setPremiumTier("PREMIUM");
                        Instant expires = u.getUpdateObject().get("$set", org.bson.Document.class).get("premiumExpiresAt", Instant.class);
                        sharedUser.setPremiumExpiresAt(expires);

                        User snapshot = new User(sharedUser.getUsername(), sharedUser.getEmail(), "pw", sharedUser.getRole());
                        snapshot.setId(sharedUser.getId());
                        snapshot.setWalletBalance(sharedUser.getWalletBalance());
                        snapshot.setPremium(true);
                        snapshot.setPremiumTier("PREMIUM");
                        snapshot.setPremiumExpiresAt(sharedUser.getPremiumExpiresAt());
                        return snapshot;
                    }
                });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger rejections = new AtomicInteger(0);
        AtomicReference<Throwable> unexpected = new AtomicReference<>();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    paymentService.subscribePremium("u-race", "race");
                    successes.incrementAndGet();
                } catch (BadRequestException expected) {
                    rejections.incrementAndGet();
                } catch (Throwable t) {
                    unexpected.set(t);
                }
            }));
        }
        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdownNow();

        assertEquals(null, unexpected.get());
        assertEquals(1, successes.get());
        assertEquals(1, rejections.get());
        assertEquals(71_000.0, sharedUser.getWalletBalance());
        assertTrue(sharedUser.hasActivePremium());
        assertTrue(sharedUser.getPremiumExpiresAt().isBefore(Instant.now().plus(31, ChronoUnit.DAYS)));
        verify(transactionRepository, times(1)).save(any(WalletTransaction.class));
    }
}
