# HELP — Setup, Data Scripts & Design Decisions

## 1. Run it

```bash
docker-compose up -d          # MySQL 3306, Redis 6379, RocketMQ 9876/10911, console 8088
./mvnw spring-boot:run        # app on :8080
```

MySQL (`init.sql` runs automatically on first container start):
- user `taskuser` / pass `taskpass` / db `taskdb`
- creates `app_user`, `user_point_record`, `user_total_points` and **seeds users `user_001`..`user_020`**

> **You must POST points to a seeded user.** `userId`s that are not in `app_user`
> return `404` (see decision 1). The Postman collection uses the seeded users.

### Quick curl

```bash
# Add points (seeded user) -> 201
curl -i -X POST localhost:8080/points \
  -H 'Content-Type: application/json' \
  -d '{"userId":"user_001","amount":100,"reason":"signup_bonus"}'

# Add to unknown user -> 404
curl -i -X POST localhost:8080/points \
  -H 'Content-Type: application/json' \
  -d '{"userId":"nope","amount":100,"reason":"x"}'

# Negative / zero amount -> 400
curl -i -X POST localhost:8080/points \
  -H 'Content-Type: application/json' \
  -d '{"userId":"user_001","amount":-5,"reason":"x"}'

curl -i localhost:8080/points/user_001            # GET total
curl -i localhost:8080/points/leaderboard         # GET top 10
curl -i -X PUT  localhost:8080/points/1 -H 'Content-Type: application/json' -d '{"reason":"fixed"}'
curl -i -X DELETE localhost:8080/points/user_001  # clear points (stays registered)
```

---

## 2. Design decisions (the spec left these open)

The README does not specify user provisioning, unknown-user behavior, or amount
sign. These are the choices made and why.

### Decision 1 — `userId` is pre-provisioned; unknown users are rejected
- A user must exist in the `app_user` registry to receive points. The registry is
  seeded (`init.sql`); **user lifecycle / registration is out of scope** and assumed
  to be handled upstream. `reason: "signup_bonus"` is recorded against an
  already-provisioned user.
- **Why:** with auto-provisioning, a typo'd `userId` (`usr_123` for `user_123`)
  silently creates a phantom user, gives it points, and pollutes the leaderboard
  permanently. Gating on the registry turns that into an immediate `404` and keeps
  balances from being orphaned.
- The registry is consulted **only on the write path** (`POST /points`). Reads and
  deletes do not create balances, so they are not gated.

### Decision 2 — behavior of each endpoint for unknown / point-less users
| Call | Unknown user (not registered) | Registered, no points yet | After DELETE |
|------|-------------------------------|---------------------------|--------------|
| `POST /points` | `404` | `201`, total created | `201` (still registered) |
| `GET /points/{id}` | `404` | `404` (no total row) | `404` |
| `DELETE /points/{id}` | `204` (idempotent) | `204` | `204` (idempotent) |

`GET` reflects *points*, not registration: "no total recorded" → `404`, matching the
spec's "if not found, fall back to MySQL" wording. `DELETE` clears a user's
records + total + cache + leaderboard entry but **keeps the registry row**, so the
user can earn again without re-seeding.

### Decision 3 — amounts must be strictly positive
- `@Positive` on `amount` → negatives **and zero** return `400`.
- **Why:** this is a reward-points system, so accrual-only is the natural model. It
  also keeps per-user totals **monotonically increasing**, which is the property
  that makes the leaderboard's `ZADD GT` correct (decision in §3).

---

## 3. Consistency model (MySQL is the source of truth; Redis is derived)

| Store | Role | Rebuildable from MySQL? |
|-------|------|--------------------------|
| MySQL `user_point_record` | immutable ledger | — (source of truth) |
| MySQL `user_total_points` | running total | derived (`SUM` of records) |
| Redis `points:user:{id}` | total cache | yes (lazy, on GET miss) |
| Redis `leaderboard` (ZSet) | top-N index | yes (lazy, on leaderboard miss) |

Redis and MySQL are never in one transaction. MySQL commits first; Redis is updated
after and is always reconstructable. Key properties of the write path:
- **No lost update** — the total is incremented *in the DB* (`total = total + :amt`),
  not read-modify-write in Java.
- **Cache is invalidated, not written** — `addPoints` `DEL`s the cached total; the
  next `GET` reloads the authoritative value, so two writers can't leave it stale.
- **MQ failure is isolated** — a broker outage logs a warning; it never fails the API
  or rolls back committed points.

### Leaderboard correctness
1. **`ZADD GT`** — leaderboard updates use `ZADD ... GT` (set only if greater). Since
   totals are monotonic (§ decision 3), a late/reordered update carries a `>=` score
   and the highest total wins regardless of arrival order. This eliminates the
   same-user **add-vs-add ordering race**.
2. **Lazy rebuild from MySQL** — `GET /points/leaderboard` rebuilds the sorted set
   from `user_total_points` (top-N, indexed) when the key is absent, with a `30s` TTL
   (`points.leaderboard.rebuild-ttl`). This makes the board self-healing.

### Residuals — what each mechanism covers
| Scenario | Fixed by |
|----------|----------|
| Concurrent adds to the **same user** apply out of order | `ZADD GT` (by construction) |
| Redis flushed/restarted → board empty | lazy rebuild (next read repopulates from MySQL) |
| Deleted user left on the board by a failed post-commit `ZREM` ("ghost") | lazy rebuild (bounded by TTL; rebuild reflects only MySQL) |
| `add`-vs-`delete` ordering re-inserts a deleted user ("resurrection") | lazy rebuild (bounded by TTL) |

`ZADD GT` alone does **not** fix the last three — the lazy rebuild does, bounding any
drift to the TTL. Eliminating even that window would need a single ordered writer
(ordered MQ consumer) or CDC from the binlog; that is intentionally out of scope for
this service's scale.

---

## 4. Tests

```bash
# Unit + web-slice tests (no infrastructure needed):
./mvnw -Dtest=PointsServiceImplTest,PointsControllerValidationTest test
```

- `PointsServiceImplTest` — pure Mockito: write-path invariants, registry gating
  (unknown user → `NoSuchElementException`), cache-aside, leaderboard rebuild.
- `PointsControllerValidationTest` — `@WebMvcTest`: `@Positive` returns `400` for
  negative/zero amounts; valid request returns `201`.
- `DemoApplicationTests.contextLoads` is a `@SpringBootTest` and **requires MySQL +
  Redis + RocketMQ running** (`docker-compose up -d`); it is not part of the
  no-infrastructure run above.

The Postman collection (`postman/`) covers the full API against a running stack; each
suite claims seeded users and `DELETE`s them first so it is re-runnable.
