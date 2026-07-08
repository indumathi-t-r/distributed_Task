package com.taskscheduler.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// ─── What is a heartbeat? ─────────────────────────────────────────────────────
//
// A heartbeat is a periodic signal that says "I am alive."
// It's borrowed from medicine: a heart that stops beating is dead.
//
// In distributed systems, a worker heartbeat serves two purposes:
//
//   1. VISIBILITY  — operations can see which workers exist right now
//   2. LIVENESS    — the system can detect when a worker has died
//
// This service runs on every worker JVM instance. At startup it creates a unique
// ID. Every 10 seconds it writes that ID + current timestamp to Redis.
// The key has a 30-second TTL — three times the heartbeat interval.
//
// If the worker dies:
//   - No more heartbeat writes happen
//   - After 30 seconds, Redis automatically expires and deletes the key
//   - The worker disappears from GET /api/workers
//
// This TTL-based expiry is the key insight: Redis does the cleanup automatically.
// We never need a "worker cleanup" job — absence of the key IS the signal.
//
// ─── Why 30-second TTL with 10-second heartbeat? ─────────────────────────────
//
// TTL = 3 × heartbeat_interval is a standard practice.
//
// If TTL = heartbeat_interval:
//   A momentary Redis hiccup causes the key to expire between heartbeats.
//   The worker appears dead even though it's alive — false positive.
//
// If TTL = 10 × heartbeat_interval:
//   A crashed worker appears "alive" for 100 seconds after death.
//   The recovery window is too wide.
//
// 3× is the sweet spot: survives transient Redis connectivity issues
// while giving fast-enough crash detection for our recovery job.

@Service
public class WorkerHeartbeatService {

    private static final Logger log = LoggerFactory.getLogger(WorkerHeartbeatService.class);

    // Redis key prefix. All worker heartbeats live under "worker:heartbeat:".
    // WorkerController scans "worker:heartbeat:*" to list all live workers.
    static final String HEARTBEAT_KEY_PREFIX = "worker:heartbeat:";

    // TTL for each heartbeat key. If the worker stops writing for 30 seconds,
    // the key expires and the worker is no longer visible via GET /api/workers.
    private static final Duration HEARTBEAT_TTL = Duration.ofSeconds(30);

    // ─── Worker Identity ──────────────────────────────────────────────────────
    //
    // UUID.randomUUID() generates a cryptographically random 128-bit identifier.
    // It's final because the ID never changes during the lifetime of this JVM.
    //
    // In a real system you might use:
    //   - Hostname + PID:  "worker-1.prod.svc:12345" — human readable
    //   - Kubernetes pod name: injected via env var — traceable in logs
    // UUID is fine for Phase 6 — it's unique and stateless.
    private final String workerId = UUID.randomUUID().toString();

    // The task ID currently being processed by this worker.
    //
    // volatile — guarantees visibility across threads.
    // When TaskWorkerService (running in Spring's scheduler thread) sets this field,
    // the sendHeartbeat() method (also on a scheduler thread) will see the update
    // immediately — no CPU cache lag or stale reads.
    //
    // Without volatile, two threads on different CPU cores could each have their own
    // cached copy of this variable, leading to stale "IDLE" heartbeats being sent
    // while the task is actually BUSY.
    //
    // Spring's default scheduler is single-threaded so this specific app wouldn't
    // actually race — but volatile is cheap insurance and good practice for any
    // field shared between scheduled methods.
    private volatile String currentTaskId = null;

    private final RedisTemplate<String, String> redisTemplate;

    // ObjectMapper is the Jackson JSON library's main class.
    // Spring Boot auto-configures an ObjectMapper bean with sensible defaults:
    //   - Handles LocalDateTime via JavaTimeModule
    //   - Ignores unknown properties by default
    //   - Produces compact (non-pretty-printed) JSON
    // We inject it here rather than creating a new instance each heartbeat —
    // ObjectMapper is thread-safe and expensive to construct.
    private final ObjectMapper objectMapper;

    public WorkerHeartbeatService(RedisTemplate<String, String> redisTemplate,
                                  ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper  = objectMapper;
        log.info("[Heartbeat] Worker registered with id={}", workerId);
    }

    // ─── The heartbeat tick ───────────────────────────────────────────────────
    //
    // Runs every 10 seconds. Writes a JSON blob to Redis under the worker's key
    // and resets the 30-second TTL. As long as this method keeps running, the
    // key survives. When the JVM dies, no more writes → key expires → worker gone.
    //
    // fixedDelay vs fixedRate:
    //   fixedDelay = 10_000 means "wait 10s AFTER this method finishes."
    //   If Redis is slow (say 2s response), the next heartbeat fires 12s later.
    //   This is fine — the 30s TTL is wide enough to absorb the extra 2s.
    @Scheduled(fixedDelay = 10_000)
    @SuppressWarnings("null")
    public void sendHeartbeat() {
        try {
            // LinkedHashMap preserves insertion order → consistent JSON field order in logs.
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("workerId",      workerId);
            payload.put("lastSeen",      LocalDateTime.now().toString());
            payload.put("workerStatus",  currentTaskId != null ? "BUSY" : "IDLE");
            payload.put("currentTaskId", currentTaskId);   // null serializes as JSON null

            String json = objectMapper.writeValueAsString(payload);
            String key  = HEARTBEAT_KEY_PREFIX + workerId;

            // set(key, value, Duration) → Redis: SET key value EX 30
            // Each write resets the TTL — the key stays alive as long as writes continue.
            redisTemplate.opsForValue().set(key, json, HEARTBEAT_TTL);

            log.debug("[Heartbeat] id={} status={} task={}",
                    workerId.substring(0, 8), currentTaskId != null ? "BUSY" : "IDLE", currentTaskId);

        } catch (JsonProcessingException e) {
            // JsonProcessingException is checked — we have to handle it.
            // A heartbeat failure is non-fatal: the TTL from the previous write
            // still protects the key. Log and continue.
            log.error("[Heartbeat] Serialization failed — heartbeat not sent", e);
        }
    }

    // ─── State management (called by TaskWorkerService) ───────────────────────

    public String getWorkerId() {
        return workerId;
    }

    // Called just before execution starts — heartbeat will show BUSY + taskId.
    public void markBusy(String taskId) {
        this.currentTaskId = taskId;
    }

    // Called in the finally block after execution — heartbeat returns to IDLE.
    public void markIdle() {
        this.currentTaskId = null;
    }
}
