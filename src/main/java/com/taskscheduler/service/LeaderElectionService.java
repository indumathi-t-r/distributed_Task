package com.taskscheduler.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

// ─── The problem this class solves ───────────────────────────────────────────
//
// Horizontal scaling (running multiple instances of the same Spring Boot app)
// causes every SchedulerService to poll MySQL independently. All instances find
// the same PENDING tasks at the same time and push each task ID into Redis once
// per instance. With two schedulers, every task gets queued twice — the worker
// deduplicates via the distributed lock (Phase 4), but the wasted work is real.
//
// The solution is the LEADER ELECTION pattern:
//   - One instance is the "leader" and does the scheduling work.
//   - All other instances are "standbys" — they watch for leadership and step
//     up if the leader disappears.
//   - Leadership is represented by a Redis key. Holding the key = being leader.
//
// ─── How Redis-based leader election works ───────────────────────────────────
//
// Redis key:    "scheduler:leader"
// Value:        the winner's schedulerId (UUID)
// TTL:          30 seconds
//
// Every scheduler instance calls tryAcquireLeadership() every ~10 seconds
// (piggybacking on the existing pollAndQueueDueTasks loop).
//
// The Lua script does one of three things atomically:
//
//   1. Key is absent (no current leader):
//      → SET scheduler:leader <myId> PX 30000
//      → return 1 (I am now the leader)
//
//   2. Key exists AND value == my ID (I'm already the leader):
//      → PEXPIRE scheduler:leader 30000   (reset the TTL — "renewal")
//      → return 1 (I remain the leader)
//
//   3. Key exists AND value != my ID (someone else is leader):
//      → do nothing
//      → return 0 (I am NOT the leader)
//
// WHY A LUA SCRIPT?
//   "Check the value THEN act on it" requires two Redis commands.
//   Between those two commands, another instance could change the key.
//   Lua scripts run atomically in Redis — no other command runs between
//   the GET check and the SET/PEXPIRE action. The operation is indivisible.
//   This is the same reason DistributedLockService uses Lua for unlock.
//
// ─── Failover ─────────────────────────────────────────────────────────────────
//
// Normal operation: leader renews every 10s, TTL stays at ~30s. Standbys
// all call tryAcquireLeadership() and get 0 back (someone else is leader).
//
// Leader crashes: last renewal happened before the crash. After 30 seconds
// the key expires. The next standby to call tryAcquireLeadership() wins case 1
// (key absent), sets its own ID, and becomes the new leader.
//
// Maximum gap in scheduling:
//   30s  (TTL before key expires)
//   + 0–10s (next election attempt on the new leader)
//   = up to 40s of no scheduling after a leader crash
//
// This means tasks may execute up to 40 seconds later than their scheduledTime
// in the worst case. Acceptable for most async background job use cases.
//
// ─── Why 30s TTL with 10s renewal? ──────────────────────────────────────────
//
// Same 3× rule as heartbeats:
//   TTL = 3 × renewal_interval
//
// TTL = renewal_interval (1×) → transient Redis hiccup causes key expiry →
//   false failover (healthy leader loses leadership for no reason)
//
// TTL = 10 × renewal_interval → crashed leader appears alive for 100s →
//   long gap in scheduling
//
// 3× absorbs transient failures while detecting real crashes quickly.

@Service
public class LeaderElectionService {

    private static final Logger log = LoggerFactory.getLogger(LeaderElectionService.class);

    static final String LEADER_KEY = "scheduler:leader";

    // Leadership TTL. The leader renews every ~10s (tied to the scheduler's
    // fixedDelay). TTL = 3× renewal interval → 30s / 10s = 3×.
    private static final Duration LEADER_TTL = Duration.ofSeconds(30);

    // ─── Lua script: atomic acquire-or-renew ─────────────────────────────────
    //
    // KEYS[1] = "scheduler:leader"
    // ARGV[1] = this scheduler's UUID (the candidate/current leader ID)
    // ARGV[2] = TTL in milliseconds (30000)
    //
    // Atomicity guarantee: Redis executes this entire script without
    // interleaving any other command. No TOCTOU gap between the GET and SET.
    private static final RedisScript<Long> ACQUIRE_OR_RENEW_SCRIPT = RedisScript.of(
            "local current = redis.call('GET', KEYS[1]) " +
            "if current == false then " +
            // Case 1: no leader — acquire with full TTL
            "  redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2]) " +
            "  return 1 " +
            "elseif current == ARGV[1] then " +
            // Case 2: I'm already leader — reset TTL (keeps value the same)
            "  redis.call('PEXPIRE', KEYS[1], ARGV[2]) " +
            "  return 1 " +
            "else " +
            // Case 3: someone else is leader
            "  return 0 " +
            "end",
            Long.class
    );

    // Unique identity for this JVM instance. Final — never changes.
    // Every running instance has a different UUID, so we can tell them apart.
    private final String schedulerId = UUID.randomUUID().toString();

    // Tracks whether we were leader on the last call — lets us log transitions
    // (acquired, renewed, lost) without spamming DEBUG on every poll.
    // volatile because it's written by the scheduler thread and read by HTTP threads
    // (via LeaderController → isLeader()). Volatile ensures visibility across threads.
    private volatile boolean currentlyLeader = false;

    private final RedisTemplate<String, String> redisTemplate;

    public LeaderElectionService(RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
        log.info("[Election] Scheduler started with id={}", schedulerId);
    }

    // ─── tryAcquireLeadership ─────────────────────────────────────────────────
    //
    // Called by SchedulerService at the start of every poll cycle.
    // Returns true → this instance is the leader; proceed with scheduling.
    // Returns false → another instance is leader; skip this poll cycle.
    //
    // Side effect: logs at INFO when leadership is first acquired or lost.
    // Renewal (leader staying leader) is logged at DEBUG to avoid spam.
    @SuppressWarnings("null") // Spring Data Redis @NonNull false-positive on execute() args
    public boolean tryAcquireLeadership() {
        Long result = redisTemplate.execute(
                ACQUIRE_OR_RENEW_SCRIPT,
                List.of(LEADER_KEY),
                schedulerId,
                String.valueOf(LEADER_TTL.toMillis())
        );

        // execute() can return null if Redis connection fails; treat as not-leader
        boolean isLeader = Long.valueOf(1L).equals(result);

        // ── Transition logging ────────────────────────────────────────────────
        // Log only on state changes — not every renewal — to keep logs readable.
        if (isLeader && !currentlyLeader) {
            log.info("[Election] Scheduler id={} became leader", schedulerId);
        } else if (!isLeader && currentlyLeader) {
            log.warn("[Election] Scheduler id={} lost leadership — another instance took over", schedulerId);
        } else if (isLeader) {
            log.debug("[Election] Leadership renewed by id={}", schedulerId);
        } else {
            log.debug("[Election] id={} is standby — leader is {}",
                    schedulerId, getLeaderId());
        }

        currentlyLeader = isLeader;
        return isLeader;
    }

    // ─── Accessors used by LeaderController ──────────────────────────────────

    // The UUID this JVM generated at startup. Stays constant for the process lifetime.
    public String getSchedulerId() {
        return schedulerId;
    }

    // The scheduler ID currently stored in Redis under "scheduler:leader".
    // Returns null if no leader is elected (key doesn't exist — Redis down or
    // brief gap after the previous leader's TTL expired).
    @SuppressWarnings("null")
    public String getLeaderId() {
        return redisTemplate.opsForValue().get(LEADER_KEY);
    }

    // Convenience check: does the current Redis leader key hold MY id?
    // Used by LeaderController to populate the "isLeader" field in the response.
    // Re-queries Redis rather than trusting currentlyLeader — gives a consistent
    // point-in-time answer rather than the cached state from the last poll.
    public boolean isCurrentLeader() {
        return schedulerId.equals(getLeaderId());
    }

    // How many seconds remain on the current leader's key.
    // Returns null if the key doesn't exist (no leader) or has no TTL.
    // Useful for monitoring: a TTL near 0 means the leader is about to be replaced.
    public Long getLeaderTtlSeconds() {
        Long ttl = redisTemplate.getExpire(LEADER_KEY, TimeUnit.SECONDS);
        // getExpire returns -1 (no expiry) or -2 (key absent) for non-positive cases
        return (ttl != null && ttl > 0) ? ttl : null;
    }
}
