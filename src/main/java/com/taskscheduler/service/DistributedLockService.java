package com.taskscheduler.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

// ─── What is a distributed lock? ─────────────────────────────────────────────
//
// A regular Java synchronized block or ReentrantLock only works within ONE JVM.
// Two threads in the same process share memory, so a lock in memory is enough.
//
// A DISTRIBUTED lock works across multiple processes or machines.
// It uses a shared external system — Redis in our case — as the arbiter.
//
// The guarantee: at any moment, at most one worker holds the lock for a given
// task ID. All other workers that try to acquire it fail immediately and skip.
//
// ─── Why Redis SET NX is the right primitive ─────────────────────────────────
//
// Redis is single-threaded — it processes one command at a time.
// That means "check if key exists AND set it" can be done atomically:
//
//   SET task:lock:abc-123 <ownerToken> NX PX 60000
//     NX    → only set if the key does Not eXist (atomic check-and-set)
//     PX ms → set expiry in milliseconds (the TTL)
//
// If the key already exists  → Redis returns null  → lock NOT acquired
// If the key doesn't exist   → Redis sets it and returns "OK" → lock acquired
//
// Because Redis processes this as one atomic command, there is no window
// between "check" and "set" where two workers can both see the key as absent.
//
// ─── Lock TTL — why it matters ───────────────────────────────────────────────
//
// TTL (Time To Live) is a mandatory expiry on the lock key.
//
// Without TTL: if a worker acquires the lock and then crashes before releasing
// it, the lock key stays in Redis forever. No other worker can ever process that
// task again — the system deadlocks on that task.
//
// With TTL: the lock auto-expires after LOCK_TTL_SECONDS even if the holder
// crashes. Another worker can then re-acquire it and retry the task.
//
// TTL must be: longer than the maximum expected task execution time.
// If a task takes 5s and TTL is 3s, the lock expires mid-execution → another
// worker picks it up → duplicate execution. Set TTL conservatively high.
//
// ─── Why exactly-once execution is hard ──────────────────────────────────────
//
// A distributed lock gives you AT-MOST-ONCE execution per lock acquisition
// attempt — but not guaranteed exactly-once across failures.
//
// Consider: Worker acquires lock → sets RUNNING → executes task → task
// completes successfully → worker dies before calling save(SUCCESS).
// The lock expires → another worker picks up the task (still in RUNNING or
// even re-queued in Phase 5) → executes it again.
//
// There is no way to atomically "execute business logic AND record the result"
// across two separate systems (your execution environment + MySQL). This is
// the Two-Phase Commit problem — fundamentally unsolvable without coordination
// protocols that are complex and slow.
//
// ─── Why idempotency is still needed ─────────────────────────────────────────
//
// The correct response to "exactly-once is hard" is: design your task handlers
// to be IDEMPOTENT — safe to run more than once with the same outcome.
//
// Examples:
//   Sending an email    → store a "sent" flag in DB; check before sending
//   Charging a credit card → use the payment API's idempotency key feature
//   Creating a DB record   → use INSERT IGNORE or UPSERT (ON DUPLICATE KEY UPDATE)
//   Generating a report    → write to a content-addressed path; overwrite is safe
//
// With idempotent handlers, duplicate execution is harmless. The distributed
// lock is a performance optimization (avoid wasted work), not a correctness
// guarantee. Safety comes from idempotency.

@Service
public class DistributedLockService {

    private static final Logger log = LoggerFactory.getLogger(DistributedLockService.class);

    // Lock key pattern: "task:lock:<taskId>"
    // Namespaced under "task:" — consistent with "task:queue" in TaskQueueProducer.
    private static final String LOCK_KEY_PREFIX = "task:lock:";

    // How long the lock survives if the holder crashes without releasing it.
    // 60 seconds > our slowest task (3s SLOW type) with a huge safety margin.
    // In production: set this to (expected max execution time) × 3.
    private static final Duration LOCK_TTL = Duration.ofSeconds(60);

    // ─── Lua script for safe lock release ────────────────────────────────────
    //
    // WHY A LUA SCRIPT?
    // To release a lock safely, you need to:
    //   1. GET the key to check the stored owner token
    //   2. If it matches YOUR token, DELETE the key
    //
    // Without Lua, steps 1 and 2 are two separate Redis commands.
    // Between them, your lock's TTL could expire and another worker could
    // acquire a NEW lock on the same key. You'd then delete THEIR lock, not yours.
    //
    //   Worker A: GET task:lock:123  → "token-A"         (A checks its token)
    //   ← A's lock expires here, B acquires a new lock with "token-B" →
    //   Worker A: DEL task:lock:123  → deletes B's lock! ← BUG
    //
    // A Lua script runs atomically in Redis — no other command executes
    // between the GET and the DEL. The check-and-delete is indivisible.
    //
    // KEYS[1] = the lock key         (e.g. "task:lock:abc-123")
    // ARGV[1] = our owner token      (e.g. "550e8400-...")
    private static final RedisScript<Long> UNLOCK_SCRIPT = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "  return redis.call('DEL', KEYS[1]) " +
            "else " +
            "  return 0 " +
            "end",
            Long.class
    );

    private final RedisTemplate<String, String> redisTemplate;

    public DistributedLockService(RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    // ─── tryAcquire ──────────────────────────────────────────────────────────
    //
    // Attempts to acquire the lock for the given task.
    //
    // Returns: the owner token (a UUID string) if the lock was acquired.
    //          null if the lock is already held by another worker.
    //
    // The caller must keep the returned token and pass it to release() later.
    // The token proves ownership — only the holder who set it can release it.
    //
    // IMPORTANT: the caller must ALWAYS call release() in a finally block.
    // If an exception is thrown between acquire and release, the lock will
    // expire on its own after LOCK_TTL — but it's better to release proactively.
    // @SuppressWarnings("null"): Spring Data Redis annotates its parameters with
    // @NonNull (Eclipse null analysis). Our values are provably non-null —
    // UUID.randomUUID().toString() and Duration.ofSeconds() never return null —
    // but the IDE's static analyzer can't prove it without explicit annotations.
    // These are false positives; suppressing them keeps the code uncluttered.
    @SuppressWarnings("null")
    public String tryAcquire(String taskId) {
        String lockKey    = LOCK_KEY_PREFIX + taskId;
        // UUID ensures the token is unique per acquisition attempt.
        // Even if the same worker re-tries a task, it gets a different token
        // each time — preventing stale tokens from accidentally releasing new locks.
        String ownerToken = UUID.randomUUID().toString();

        // setIfAbsent maps to: SET lockKey ownerToken NX PX <ttl-in-ms>
        // Returns true  if the key was absent and is now set (lock acquired).
        // Returns false if the key already existed              (lock NOT acquired).
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(lockKey, ownerToken, LOCK_TTL);

        if (Boolean.TRUE.equals(acquired)) {
            log.debug("[Lock] Acquired lock for task id={} | token={}", taskId, ownerToken);
            return ownerToken;
        }

        // Log who holds the lock (useful for debugging stuck tasks)
        String currentHolder = redisTemplate.opsForValue().get(lockKey);
        log.warn("[Lock] Could NOT acquire lock for task id={} — held by token={}",
                taskId, currentHolder);
        return null;
    }

    // ─── release ─────────────────────────────────────────────────────────────
    //
    // Releases the lock — but only if WE still hold it.
    // Uses the Lua script above to check-and-delete atomically.
    //
    // If our lock already expired (TTL ran out), this is a no-op.
    // We don't want to delete another worker's lock that filled the gap.
    @SuppressWarnings("null") // same reason as tryAcquire — Spring @NonNull params
    public void release(String taskId, String ownerToken) {
        String lockKey = LOCK_KEY_PREFIX + taskId;

        // execute(script, keys, args)
        //   keys = list of Redis keys the script will access (KEYS[1])
        //   args = additional arguments                      (ARGV[1])
        Long deleted = redisTemplate.execute(
                UNLOCK_SCRIPT,
                List.of(lockKey),
                ownerToken
        );

        if (Long.valueOf(1L).equals(deleted)) {
            log.debug("[Lock] Released lock for task id={}", taskId);
        } else {
            // 0 returned = lock had already expired or was held by someone else.
            // This is not an error — it just means the TTL protected us.
            log.warn("[Lock] Lock for task id={} was already expired or not ours — TTL may have been too short", taskId);
        }
    }
}
