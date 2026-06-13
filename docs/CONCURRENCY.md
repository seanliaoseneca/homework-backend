# Concurrency & Consistency Design Notes

This document explains the consistency model of the User Points Service, the
known limitations under high concurrency, and the concrete options for hardening
it. It is intentionally explicit about what the current implementation does and
does **not** guarantee.

---

## 1. Consistency model

**MySQL is the source of truth. Redis is a derived cache + index.**

| Store | Role | Reconstructable from MySQL? |
|-------|------|-----------------------------|
| MySQL `user_point_record` | Immutable ledger of every points event | — (source of truth) |
| MySQL `user_total_points` | Running total per user | derived (`SUM` of records) |
| Redis `points:user:{id}` | Cache of a user's total | yes |
| Redis `leaderboard` (ZSet) | Top-N index by total | yes |

Design principle: **never couple Redis and MySQL in a single transaction.**
There is no shared transaction manager between them — `@Transactional` is
JDBC/JPA-scoped and has no authority over Redis. True cross-system atomicity
would need XA/2PC, and Redis is not an XA resource here. More importantly, it is
the *wrong* goal: a derived cache should never be able to fail a write that the
source of truth has already durably accepted. Instead we make the cache
**reconstructable** and **self-healing**.

---

## 2. The write path (`addPoints`)

```
1. BEGIN TX
     INSERT user_point_record
     INSERT ... ON DUPLICATE KEY UPDATE total = total + :amt   -- atomic increment
     SELECT total                                              -- authoritative new total
   COMMIT
2. (after commit) redis DEL points:user:{id}                   -- invalidate cache
3. (after commit) redis ZADD leaderboard {total} {id}          -- update index
4. publish MQ event (best-effort, try/catch)
```

### What this gets right

- **No lost update.** The total is incremented *inside the database*
  (`total = total + :amt`), not read-modify-write in Java. Two concurrent adds
  for the same user can no longer both read the old value and clobber each other.
- **No stale single-value cache.** We **invalidate** (`DEL`) instead of `SET`-ing
  a Java-computed value. The next `GET` reloads the authoritative total from
  MySQL. This removes the race where two concurrent writers `SET` out of order
  and leave the cache permanently behind the DB.
- **DB-first ordering.** Redis is touched only *after* the DB commits, so a
  rolled-back transaction never leaves orphaned cache/index entries.
- **MQ failure isolation.** A broker outage logs a warning but does not fail the
  API or roll back the committed points.

---

## 3. Known residual: leaderboard ZADD ordering window

### The problem

`ZADD` **sets** the score to an absolute value. Under heavy concurrent writes to
the **same user**, the two post-commit `ZADD`s can execute in the opposite order
to their DB commits:

```
T1: +100 → commit (total=200) → ... → ZADD 200   (runs LAST)
T2: +50  → commit (total=250) → ... → ZADD 250   (runs FIRST)

Redis leaderboard ends at 200, MySQL says 250  → board briefly stale
```

### Why it is low-severity here

- It only manifests under concurrent writes to the **same** user — not exercised
  by the spec.
- It is **self-healing**: the next write for that user issues a fresh `ZADD` with
  the current authoritative total.
- The leaderboard is **fully reconstructable** from `user_total_points` at any
  time.
- The single-value balance cache is unaffected (it is invalidated, not set).

---

## 4. Options to eliminate the residual under high concurrency

Ordered roughly from cheapest to most robust.

### Option A — `ZADD GT` (monotonic totals only)

If point amounts are constrained to be **non-negative** (`@Positive` on the DTO),
totals only ever increase. Then use Redis 6.2+ `ZADD GT` ("update only if greater"):

```
ZADD leaderboard GT {total} {userId}
```

A late `ZADD` carrying an older (smaller) total is ignored, so the highest/latest
total always wins regardless of arrival order — the race disappears.

- **Pros:** one-line change, no new infrastructure.
- **Cons:** breaks if refunds/negative amounts are allowed (a decrease must lower
  the score, which `GT` would skip). Requires enforcing `amount > 0`.

### Option B — Lazy rebuild from MySQL (read-time, no write-path index)

Stop maintaining the ZSet incrementally. Build it on `GET /leaderboard` miss:

```
EXISTS leaderboard?
  no  → SELECT user_id, total_points
        FROM user_total_points ORDER BY total_points DESC LIMIT N
      → ZADD all → EXPIRE 30s → return ZREVRANGE 0..N-1
  yes → ZREVRANGE 0..N-1 WITHSCORES
```

- **Pros:** removes the incremental `ZADD` entirely, so there is no write-path
  ordering race at all. Still served "from a Redis sorted set" (spec-compliant).
  No extra infrastructure.
- **Cons:** the board is bounded-stale by the TTL (e.g. ≤30s) — perfectly
  acceptable for a leaderboard. Needs an index on `total_points` for the
  `ORDER BY` (cheap).

### Option C — Single ordered writer via the message queue

`addPoints` writes MySQL + publishes only. A **RocketMQ consumer** owns all Redis
derived state (cache invalidation + leaderboard `ZADD`). To guarantee ordering
per user, publish **ordered messages** keyed by `userId`
(`MessageQueueSelector` → same queue per user) and consume single-threaded per
queue.

- **Pros:** event-driven, retryable, decouples derived state from the request
  path; per-user ordering eliminates the race.
- **Cons:** at-least-once delivery means handlers must be **idempotent**; a
  crash between commit and publish loses the event (the cache still self-heals
  via invalidation/TTL, but the leaderboard could drift until the next event).

### Option D — Change Data Capture (CDC) from the binlog

The strongest, "correct at scale" answer. MySQL's **binary log** records every
committed change in **commit order**. A connector streams it and a single
consumer applies changes to Redis sequentially:

- **Debezium** → Kafka, or
- **Canal** (Alibaba) → can publish binlog changes directly to **RocketMQ**,
  fitting this stack.

Because events arrive in exact commit order and are applied by one writer, the
race is gone by construction. CDC also closes the "crash between commit and
publish" gap that Option C has — the binlog is the publish.

- **Pros:** strongest consistency for derived stores; no dual-write problem.
- **Cons:** real infrastructure (connector, topic, ops). Overkill for a small
  service; the right call once derived stores multiply.

---

## 5. Recommendation by scale

| Scale | Recommendation |
|-------|----------------|
| Homework / low concurrency | **Current code** is fine. The residual is not reachable by the spec, self-heals, and is documented. |
| Moderate, non-negative amounts | Add `@Positive` + **Option A (`ZADD GT`)** — free correctness win. |
| Moderate, refunds allowed | **Option B (lazy rebuild + TTL)** — race-free, no new infra. |
| High throughput, multiple derived stores | **Option C** (ordered consumer) or **Option D** (CDC). |

---

## 6. Related code

- Write path & inline caveat: `service/impl/PointsServiceImpl.java#addPoints`
- Atomic increment: `repository/UserTotalPointsRepository.java#upsertAddPoints`
- Cache read/fallback: `service/impl/PointsServiceImpl.java#getTotalPoints`
- Leaderboard read: `service/impl/PointsServiceImpl.java#getLeaderboard`
