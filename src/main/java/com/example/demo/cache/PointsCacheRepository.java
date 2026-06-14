package com.example.demo.cache;

import com.example.demo.config.PointsProperties;
import com.example.demo.dto.LeaderboardEntry;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Repository;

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
     * Sets a user's leaderboard score to their authoritative total.
     * <p>
     * CAVEAT (high concurrency): ZADD <em>sets</em> the score, so under heavy
     * concurrent writes to the SAME user, two updates can apply out of commit
     * order and leave the board briefly behind MySQL. It self-heals on the next
     * write and is fully reconstructable from MySQL. Eliminating the window
     * requires a single ordered writer (CDC/ordered-consumer) or a lazy
     * rebuild-from-DB. See docs/CONCURRENCY.md.
     */
    public void updateLeaderboardScore(String userId, long total) {
        redis.opsForZSet().add(LEADERBOARD_KEY, userId, (double) total);
    }

    /** Removes a user from the leaderboard (ranks of the rest adjust on read). */
    public void removeFromLeaderboard(String userId) {
        redis.opsForZSet().remove(LEADERBOARD_KEY, userId);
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
