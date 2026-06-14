package com.example.demo.service.impl;

import com.example.demo.cache.PointsCacheRepository;
import com.example.demo.config.PointsProperties;
import com.example.demo.domain.UserPointRecord;
import com.example.demo.domain.UserTotalPoints;
import com.example.demo.dto.AddPointsRequest;
import com.example.demo.dto.LeaderboardEntry;
import com.example.demo.dto.PointsTotalResponse;
import com.example.demo.dto.UpdateReasonRequest;
import com.example.demo.messaging.PointsEventMessage;
import com.example.demo.repository.UserPointRecordRepository;
import com.example.demo.repository.UserTotalPointsRepository;
import com.example.demo.service.PointsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.NoSuchElementException;

@Slf4j
@Service
@RequiredArgsConstructor
public class PointsServiceImpl implements PointsService {

    private final UserPointRecordRepository recordRepository;
    private final UserTotalPointsRepository totalRepository;
    private final PointsCacheRepository cacheRepository;
    private final RocketMQTemplate rocketMQTemplate;
    private final TransactionTemplate transactionTemplate;
    private final PointsProperties properties;

    @Override
    public UserPointRecord addPoints(AddPointsRequest request) {
        // Step 1: persist to MySQL atomically. MySQL is the source of truth; Redis
        // is a derived cache/index updated afterwards (the two cannot share an ACID
        // transaction). The total is incremented inside the DB to avoid the
        // read-modify-write lost-update under concurrency.
        String userId = request.getUserId();
        long[] newTotal = {0L};
        UserPointRecord saved = transactionTemplate.execute(status -> {
            UserPointRecord record = new UserPointRecord(
                    userId, request.getAmount(), request.getReason());
            recordRepository.save(record);

            totalRepository.upsertAddPoints(userId, request.getAmount());
            // Read the authoritative post-increment total committed by this tx
            newTotal[0] = totalRepository.findById(userId)
                    .map(UserTotalPoints::getTotalPoints)
                    .orElse((long) request.getAmount());
            return record;
        });

        // Step 2 (after commit): invalidate the cached total (the next GET reloads
        // the authoritative value) and update the leaderboard with that total.
        cacheRepository.evictTotal(userId);
        cacheRepository.updateLeaderboardScore(userId, newTotal[0]);

        // Step 3: publish MQ event — broker unavailability must not fail the API.
        // The userId is set as the message KEY so events are queryable/traceable
        // by user (and appear in the console's message list without a body fetch).
        try {
            PointsEventMessage event = new PointsEventMessage(
                    userId, request.getAmount(), request.getReason(), LocalDateTime.now());
            rocketMQTemplate.send(properties.getMq().getTopic(),
                    MessageBuilder.withPayload(event)
                            .setHeader(RocketMQHeaders.KEYS, userId)
                            .build());
        } catch (Exception e) {
            log.warn("MQ publish failed for userId={}: {}", userId, e.getMessage());
        }

        return saved;
    }

    @Override
    public PointsTotalResponse getTotalPoints(String userId) {
        // Cache-aside: serve from Redis, else load from MySQL and populate the cache.
        return cacheRepository.getCachedTotal(userId)
                .map(total -> new PointsTotalResponse(userId, total))
                .orElseGet(() -> {
                    UserTotalPoints total = totalRepository.findById(userId)
                            .orElseThrow(() -> new NoSuchElementException("User not found: " + userId));
                    cacheRepository.cacheTotal(userId, total.getTotalPoints());
                    return new PointsTotalResponse(userId, total.getTotalPoints());
                });
    }

    @Override
    public List<LeaderboardEntry> getLeaderboard() {
        return cacheRepository.topN(properties.getLeaderboard().getSize());
    }

    @Override
    @Transactional
    public void updateReason(Long id, UpdateReasonRequest request) {
        UserPointRecord record = recordRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Record not found: " + id));
        record.setReason(request.getReason());
        recordRepository.save(record);
        // No Redis change: reason is per-record metadata and is not cached, so it
        // cannot affect the cached total or the leaderboard. See docs/CONCURRENCY.md.
    }

    @Override
    @Transactional
    public void deleteUserPoints(String userId) {
        recordRepository.deleteByUserId(userId);
        totalRepository.deleteById(userId);
        cacheRepository.evictTotal(userId);
        cacheRepository.removeFromLeaderboard(userId);
    }
}
