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
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PointsServiceImpl implements PointsService {

    private static final String LEADERBOARD_KEY = "leaderboard";
    private static final String POINTS_CACHE_PREFIX = "points:user:";

    private final UserPointRecordRepository recordRepository;
    private final UserTotalPointsRepository totalRepository;
    private final StringRedisTemplate redisTemplate;
    private final RocketMQTemplate rocketMQTemplate;

    @Override
    @Transactional
    public UserPointRecord addPoints(AddPointsRequest request) {
        UserPointRecord record = new UserPointRecord(request.getUserId(), request.getAmount(), request.getReason());
        recordRepository.save(record);

        UserTotalPoints total = totalRepository.findById(request.getUserId())
                .orElse(new UserTotalPoints(request.getUserId(), 0L));
        total.setTotalPoints(total.getTotalPoints() + request.getAmount());
        totalRepository.save(total);

        redisTemplate.opsForValue().set(POINTS_CACHE_PREFIX + request.getUserId(),
                String.valueOf(total.getTotalPoints()));
        redisTemplate.opsForZSet().add(LEADERBOARD_KEY, request.getUserId(),
                total.getTotalPoints().doubleValue());

        rocketMQTemplate.convertAndSend("user-points-topic",
                new PointsEventMessage(request.getUserId(), request.getAmount(), request.getReason(), LocalDateTime.now()));

        return record;
    }

    @Override
    public PointsTotalResponse getTotalPoints(String userId) {
        String cached = redisTemplate.opsForValue().get(POINTS_CACHE_PREFIX + userId);
        if (cached != null) {
            return new PointsTotalResponse(userId, Long.parseLong(cached));
        }

        UserTotalPoints total = totalRepository.findById(userId)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + userId));
        redisTemplate.opsForValue().set(POINTS_CACHE_PREFIX + userId, String.valueOf(total.getTotalPoints()));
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
