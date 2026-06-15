package com.example.demo.service;

import com.example.demo.cache.PointsCacheRepository;
import com.example.demo.config.PointsProperties;
import com.example.demo.domain.UserPointRecord;
import com.example.demo.domain.UserTotalPoints;
import com.example.demo.dto.AddPointsRequest;
import com.example.demo.dto.LeaderboardEntry;
import com.example.demo.dto.PointsTotalResponse;
import com.example.demo.dto.UpdateReasonRequest;
import com.example.demo.repository.AppUserRepository;
import com.example.demo.repository.UserPointRecordRepository;
import com.example.demo.repository.UserTotalPointsRepository;
import com.example.demo.service.impl.PointsServiceImpl;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.messaging.Message;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the core business logic in {@link PointsServiceImpl}. All
 * collaborators (DB repositories, Redis cache, RocketMQ, transaction template)
 * are mocked so these assert the service's orchestration and invariants in
 * isolation — no Spring context, DB, or broker required.
 */
@ExtendWith(MockitoExtension.class)
class PointsServiceImplTest {

    @Mock
    private UserPointRecordRepository recordRepository;
    @Mock
    private UserTotalPointsRepository totalRepository;
    @Mock
    private AppUserRepository appUserRepository;
    @Mock
    private PointsCacheRepository cacheRepository;
    @Mock
    private RocketMQTemplate rocketMQTemplate;
    @Mock
    private TransactionTemplate transactionTemplate;

    private final PointsProperties properties = new PointsProperties();

    private PointsServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PointsServiceImpl(recordRepository, totalRepository, appUserRepository,
                cacheRepository, rocketMQTemplate, transactionTemplate, properties);
    }

    /** Makes transactionTemplate.execute(...) run the callback inline. */
    private void runTransactionInline() {
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<Object> cb = invocation.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
    }

    private AddPointsRequest addRequest(String userId, int amount, String reason) {
        AddPointsRequest req = new AddPointsRequest();
        req.setUserId(userId);
        req.setAmount(amount);
        req.setReason(reason);
        return req;
    }

    // ---- addPoints ----

    @Test
    void addPoints_incrementsTotalAtomically_evictsCache_updatesLeaderboard_publishes() {
        runTransactionInline();
        when(appUserRepository.existsById("u1")).thenReturn(true);
        when(totalRepository.findById("u1"))
                .thenReturn(Optional.of(new UserTotalPoints("u1", 150L)));

        UserPointRecord saved = service.addPoints(addRequest("u1", 100, "signup_bonus"));

        // record persisted with the request data
        verify(recordRepository).save(any(UserPointRecord.class));
        assertThat(saved.getUserId()).isEqualTo("u1");
        assertThat(saved.getAmount()).isEqualTo(100);
        assertThat(saved.getReason()).isEqualTo("signup_bonus");

        // total incremented inside the DB (no read-modify-write in Java)
        verify(totalRepository).upsertAddPoints("u1", 100L);

        // cache invalidated (not SET) and leaderboard updated with the authoritative total
        verify(cacheRepository).evictTotal("u1");
        verify(cacheRepository).updateLeaderboardScore("u1", 150L);

        // event published to the configured topic
        verify(rocketMQTemplate).send(eq(properties.getMq().getTopic()), any(Message.class));
    }

    @Test
    void addPoints_doesNotSetCacheDirectly() {
        runTransactionInline();
        when(appUserRepository.existsById("u1")).thenReturn(true);
        when(totalRepository.findById("u1"))
                .thenReturn(Optional.of(new UserTotalPoints("u1", 100L)));

        service.addPoints(addRequest("u1", 100, "r"));

        // cache must be invalidated, never written with a computed value on the write path
        verify(cacheRepository).evictTotal("u1");
        verify(cacheRepository, never()).cacheTotal(anyString(), anyLong());
    }

    @Test
    void addPoints_mqPublishFailure_doesNotPropagate_andStateAlreadyPersisted() {
        runTransactionInline();
        when(appUserRepository.existsById("u1")).thenReturn(true);
        when(totalRepository.findById("u1"))
                .thenReturn(Optional.of(new UserTotalPoints("u1", 100L)));
        doThrow(new RuntimeException("broker down"))
                .when(rocketMQTemplate).send(anyString(), any(Message.class));

        // a broker outage must not fail the API call
        UserPointRecord saved = service.addPoints(addRequest("u1", 100, "r"));

        assertThat(saved).isNotNull();
        // DB + cache + leaderboard side effects happened before the failed publish
        verify(totalRepository).upsertAddPoints("u1", 100L);
        verify(cacheRepository).evictTotal("u1");
        verify(cacheRepository).updateLeaderboardScore("u1", 100L);
    }

    @Test
    void addPoints_unknownUser_throwsNotFound_andTouchesNothing() {
        // Not in the registry -> rejected before any state is touched: no transaction,
        // no record, no total increment, no cache/leaderboard write, no MQ publish.
        when(appUserRepository.existsById("ghost")).thenReturn(false);

        assertThatThrownBy(() -> service.addPoints(addRequest("ghost", 100, "r")))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("ghost");

        verifyNoInteractions(transactionTemplate, recordRepository, totalRepository,
                cacheRepository, rocketMQTemplate);
    }

    // ---- getTotalPoints (cache-aside) ----

    @Test
    void getTotalPoints_cacheHit_returnsCached_withoutHittingDb() {
        when(cacheRepository.getCachedTotal("u1")).thenReturn(Optional.of(500L));

        PointsTotalResponse res = service.getTotalPoints("u1");

        assertThat(res.getUserId()).isEqualTo("u1");
        assertThat(res.getTotal()).isEqualTo(500L);
        verifyNoInteractions(totalRepository);
        verify(cacheRepository, never()).cacheTotal(anyString(), anyLong());
    }

    @Test
    void getTotalPoints_cacheMiss_loadsFromDb_andPopulatesCache() {
        when(cacheRepository.getCachedTotal("u1")).thenReturn(Optional.empty());
        when(totalRepository.findById("u1"))
                .thenReturn(Optional.of(new UserTotalPoints("u1", 750L)));

        PointsTotalResponse res = service.getTotalPoints("u1");

        assertThat(res.getTotal()).isEqualTo(750L);
        verify(cacheRepository).cacheTotal("u1", 750L);
    }

    @Test
    void getTotalPoints_unknownUser_throwsNotFound() {
        when(cacheRepository.getCachedTotal("ghost")).thenReturn(Optional.empty());
        when(totalRepository.findById("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getTotalPoints("ghost"))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("ghost");
        verify(cacheRepository, never()).cacheTotal(anyString(), anyLong());
    }

    // ---- getLeaderboard ----

    @Test
    void getLeaderboard_whenPresent_returnsTopNFromCache_withoutRebuild() {
        when(cacheRepository.leaderboardExists()).thenReturn(true);
        List<LeaderboardEntry> top = List.of(
                new LeaderboardEntry("a", 900L),
                new LeaderboardEntry("b", 800L));
        when(cacheRepository.topN(properties.getLeaderboard().getSize())).thenReturn(top);

        List<LeaderboardEntry> result = service.getLeaderboard();

        assertThat(result).isEqualTo(top);
        verify(cacheRepository).topN(10);
        verify(cacheRepository, never()).rebuildLeaderboard(anyList(), any(Duration.class));
        verifyNoInteractions(totalRepository);
    }

    @Test
    void getLeaderboard_whenMissing_rebuildsFromDb_thenReturnsTopN() {
        when(cacheRepository.leaderboardExists()).thenReturn(false);
        when(totalRepository.findAllByOrderByTotalPointsDesc(any(Pageable.class)))
                .thenReturn(List.of(new UserTotalPoints("a", 900L), new UserTotalPoints("b", 800L)));
        List<LeaderboardEntry> top = List.of(
                new LeaderboardEntry("a", 900L),
                new LeaderboardEntry("b", 800L));
        when(cacheRepository.topN(10)).thenReturn(top);

        List<LeaderboardEntry> result = service.getLeaderboard();

        // rebuilt from the DB top-N (mapped to entries) before reading back
        verify(cacheRepository).rebuildLeaderboard(
                eq(List.of(new LeaderboardEntry("a", 900L), new LeaderboardEntry("b", 800L))),
                eq(properties.getLeaderboard().getRebuildTtl()));
        assertThat(result).isEqualTo(top);
    }

    // ---- updateReason ----

    @Test
    void updateReason_existingRecord_updatesAndSaves() {
        UserPointRecord record = new UserPointRecord("u1", 100, "old");
        when(recordRepository.findById(5L)).thenReturn(Optional.of(record));
        UpdateReasonRequest req = new UpdateReasonRequest();
        req.setReason("new_reason");

        service.updateReason(5L, req);

        assertThat(record.getReason()).isEqualTo("new_reason");
        verify(recordRepository).save(record);
    }

    @Test
    void updateReason_missingRecord_throwsNotFound() {
        when(recordRepository.findById(99L)).thenReturn(Optional.empty());
        UpdateReasonRequest req = new UpdateReasonRequest();
        req.setReason("x");

        assertThatThrownBy(() -> service.updateReason(99L, req))
                .isInstanceOf(NoSuchElementException.class);
        verify(recordRepository, never()).save(any());
    }

    // ---- deleteUserPoints ----

    @Test
    void deleteUserPoints_removesFromDbCacheAndLeaderboard() {
        service.deleteUserPoints("u1");

        verify(recordRepository).deleteByUserId("u1");
        verify(totalRepository).deleteById("u1");
        verify(cacheRepository).evictTotal("u1");
        verify(cacheRepository).removeFromLeaderboard("u1");
    }
}
