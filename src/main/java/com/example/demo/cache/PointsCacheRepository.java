package com.example.demo.cache;

import com.example.demo.config.PointsProperties;
import com.example.demo.dto.LeaderboardEntry;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Encapsulates all Redis access for the points service: the per-user total cache
 * and the leaderboard sorted set. The service layer depends on this abstraction
 * and never touches {@link StringRedisTemplate}, raw key strings, or Redis data
 * structures directly.
 */
@Repository
public class PointsCacheRepository {

    private static final String LEADERBOARD_KEY = "leaderboard";
    private static final String TOTAL_CACHE_PREFIX = "points:user:";

    /**
     * {@code ZADD key GT score member}: set the member's score only if the new
     * score is GREATER than the current one (a non-existent member is still
     * added). Spring Data Redis' high-level {@code ZSetOperations} has no GT flag,
     * so it is issued as a one-line server-side script. Because amounts are
     * strictly positive, totals only increase — so a late/reordered update always
     * carries a >= score and the highest total wins regardless of arrival order,
     * eliminating the same-user add-ordering race.
     */
    private static final RedisScript<Long> ZADD_GT =
            RedisScript.of("return redis.call('ZADD', KEYS[1], 'GT', ARGV[1], ARGV[2])", Long.class);

    private final StringRedisTemplate redis;
    private final PointsProperties properties;

    public PointsCacheRepository(StringRedisTemplate redis, PointsProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    // ---- per-user total cache (cache-aside) ----

    /** Returns the cached total for a user, or empty on cache miss. */
    public Optional<Long> getCachedTotal(String userId) {
        String value = redis.opsForValue().get(totalKey(userId));
        return value == null ? Optional.empty() : Optional.of(Long.parseLong(value));
    }

    /** Populates the cache on a read miss, with a bounded TTL so it self-heals. */
    public void cacheTotal(String userId, long total) {
        redis.opsForValue().set(totalKey(userId), String.valueOf(total),
                properties.getCache().getTtl());
    }

    /**
     * Invalidates the cached total. Used on write instead of SET-ing a computed
     * value, so the next read reloads the authoritative total from MySQL and two
     * concurrent writers cannot leave the cache permanently stale.
     */
    public void evictTotal(String userId) {
        redis.delete(totalKey(userId));
    }

    // ---- leaderboard sorted set ----

    /**
     * Updates a user's leaderboard score to their authoritative total using
     * {@code ZADD GT}, so a smaller (older) score from a reordered post-commit
     * write is ignored and the highest total always wins. Relies on totals being
     * monotonic (amounts are validated {@code > 0}). See {@link #ZADD_GT}.
     */
    public void updateLeaderboardScore(String userId, long total) {
        redis.execute(ZADD_GT, List.of(LEADERBOARD_KEY), String.valueOf(total), userId);
    }

    /** Removes a user from the leaderboard (ranks of the rest adjust on read). */
    public void removeFromLeaderboard(String userId) {
        redis.opsForZSet().remove(LEADERBOARD_KEY, userId);
    }

    /** Whether the leaderboard sorted set currently exists in Redis. */
    public boolean leaderboardExists() {
        return Boolean.TRUE.equals(redis.hasKey(LEADERBOARD_KEY));
    }

    /**
     * Replaces the leaderboard with the given authoritative entries and applies a
     * TTL. Called on a cache miss to rebuild from MySQL — the source of truth — so
     * a cold/flushed Redis self-heals and any stale ghost/resurrected entry is
     * dropped. A no-op when there is nothing to rank.
     */
    public void rebuildLeaderboard(List<LeaderboardEntry> entries, Duration ttl) {
        if (entries.isEmpty()) {
            return;
        }
        Set<ZSetOperations.TypedTuple<String>> tuples = entries.stream()
                .map(e -> ZSetOperations.TypedTuple.of(e.getUserId(), (double) e.getTotal()))
                .collect(Collectors.toSet());
        redis.opsForZSet().add(LEADERBOARD_KEY, tuples);
        redis.expire(LEADERBOARD_KEY, ttl);
    }

    /** Returns the top-N users by score, highest first. */
    public List<LeaderboardEntry> topN(int n) {
        Set<ZSetOperations.TypedTuple<String>> tuples =
                redis.opsForZSet().reverseRangeWithScores(LEADERBOARD_KEY, 0, n - 1);
        if (tuples == null) {
            return Collections.emptyList();
        }
        return tuples.stream()
                .map(t -> new LeaderboardEntry(t.getValue(), t.getScore().longValue()))
                .collect(Collectors.toList());
    }

    private String totalKey(String userId) {
        return TOTAL_CACHE_PREFIX + userId;
    }
}
