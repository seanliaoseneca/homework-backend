package com.example.demo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Externalized configuration for the points service. Replaces values that were
 * previously hard-coded in the service/cache layer (cache TTL, leaderboard size,
 * MQ topic), bound from the {@code points.*} block in application.yaml.
 */
@ConfigurationProperties(prefix = "points")
public class PointsProperties {

    private final Cache cache = new Cache();
    private final Leaderboard leaderboard = new Leaderboard();
    private final Mq mq = new Mq();

    public Cache getCache() {
        return cache;
    }

    public Leaderboard getLeaderboard() {
        return leaderboard;
    }

    public Mq getMq() {
        return mq;
    }

    public static class Cache {
        /** Time-to-live for the per-user total cache entry; bounds staleness. */
        private Duration ttl = Duration.ofMinutes(5);

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }
    }

    public static class Leaderboard {
        /** Number of top users returned by GET /points/leaderboard. */
        private int size = 10;

        /**
         * TTL applied to the leaderboard sorted set when it is rebuilt from MySQL
         * on a cache miss. Bounds how long the board can drift from the source of
         * truth before the next read reconciles it; incremental {@code ZADD GT}
         * keeps it fresh in between.
         */
        private Duration rebuildTtl = Duration.ofSeconds(30);

        public int getSize() {
            return size;
        }

        public void setSize(int size) {
            this.size = size;
        }

        public Duration getRebuildTtl() {
            return rebuildTtl;
        }

        public void setRebuildTtl(Duration rebuildTtl) {
            this.rebuildTtl = rebuildTtl;
        }
    }

    public static class Mq {
        /** Topic that point-update events are published to. */
        private String topic = "user-points-topic";

        public String getTopic() {
            return topic;
        }

        public void setTopic(String topic) {
            this.topic = topic;
        }
    }
}
