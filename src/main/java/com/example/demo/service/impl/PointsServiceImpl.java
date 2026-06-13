package com.example.demo.service.impl;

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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PointsServiceImpl implements PointsService {

    private static final String LEADERBOARD_KEY = "leaderboard";
    private static final String POINTS_CACHE_PREFIX = "points:user:";

    private final UserPointRecordRepository recordRepository;
    private final UserTotalPointsRepository totalRepository;
    private final StringRedisTemplate redisTemplate;
    private final RocketMQTemplate rocketMQTemplate;
    private final TransactionTemplate transactionTemplate;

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

        // Step 2 (after commit): invalidate the cached total rather than SET-ing a
        // computed value — this sidesteps the write-ordering race where two
        // concurrent writers leave the cache permanently stale. The next GET
        // reloads the authoritative value from MySQL. The leaderboard has no cheap
        // reload path, so ZADD the authoritative committed total directly.
        redisTemplate.delete(POINTS_CACHE_PREFIX + userId);
        // CAVEAT (high concurrency): ZADD *sets* the score, so under heavy concurrent
        // writes to the SAME user, two ZADDs can apply out of commit order and leave
        // the board briefly behind MySQL. The leaderboard self-heals on the next write
        // and is fully reconstructable from MySQL. Eliminating the window requires a
        // single ordered writer (CDC/ordered-consumer) or a lazy rebuild-from-DB.
        // See docs/CONCURRENCY.md for the full analysis and options.
        redisTemplate.opsForZSet().add(LEADERBOARD_KEY, userId, (double) newTotal[0]);

        // Step 3: publish MQ event — broker unavailability must not fail the API
        try {
            rocketMQTemplate.convertAndSend("user-points-topic",
                    new PointsEventMessage(userId, request.getAmount(),
                            request.getReason(), LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("MQ publish failed for userId={}: {}", userId, e.getMessage());
        }

        return saved;
    }

    @Override
    public PointsTotalResponse getTotalPoints(String userId) {
        String cached = redisTemplate.opsForValue().get(POINTS_CACHE_PREFIX + userId);
        if (cached != null) {
            return new PointsTotalResponse(userId, Long.parseLong(cached));
        }

        UserTotalPoints total = totalRepository.findById(userId)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + userId));
        redisTemplate.opsForValue().set(POINTS_CACHE_PREFIX + userId,
                String.valueOf(total.getTotalPoints()));
        return new PointsTotalResponse(userId, total.getTotalPoints());
    }

    @Override
    public List<LeaderboardEntry> getLeaderboard() {
        Set<ZSetOperations.TypedTuple<String>> tuples =
                redisTemplate.opsForZSet().reverseRangeWithScores(LEADERBOARD_KEY, 0, 9);
        if (tuples == null) return Collections.emptyList();
        return tuples.stream()
                .map(t -> new LeaderboardEntry(t.getValue(), t.getScore().longValue()))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void updateReason(Long id, UpdateReasonRequest request) {
        UserPointRecord record = recordRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Record not found: " + id));
        record.setReason(request.getReason());
        recordRepository.save(record);
    }

    @Override
    @Transactional
    public void deleteUserPoints(String userId) {
        recordRepository.deleteByUserId(userId);
        totalRepository.deleteById(userId);
        redisTemplate.delete(POINTS_CACHE_PREFIX + userId);
        redisTemplate.opsForZSet().remove(LEADERBOARD_KEY, userId);
    }
}
