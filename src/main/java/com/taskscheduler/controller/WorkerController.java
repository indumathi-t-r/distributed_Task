package com.taskscheduler.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taskscheduler.dto.response.WorkerStatusResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

// ─── GET /api/workers ─────────────────────────────────────────────────────────
//
// Returns a list of currently live worker JVM instances.
// "Currently live" means their heartbeat key exists in Redis.
// A worker that crashed more than 30 seconds ago will not appear here
// because its key expired automatically.
//
// Response example:
// [
//   {
//     "workerId":      "a1b2c3d4-...",
//     "lastSeen":      "2026-06-23T10:05:02.123",
//     "workerStatus":  "BUSY",
//     "currentTaskId": "550e8400-..."
//   }
// ]
//
// ─── Implementation: KEYS scan ────────────────────────────────────────────────
//
// We use Redis KEYS "worker:heartbeat:*" to find all heartbeat entries.
//
// KEYS is O(N) — it scans the entire key space. In a large Redis instance with
// millions of keys this would be slow. For Phase 6 (handful of workers, thousands
// of task keys at most), it's fine.
//
// In production with a busy Redis you'd use SCAN instead:
//   SCAN 0 MATCH "worker:heartbeat:*" COUNT 100
// SCAN is cursor-based and non-blocking — it yields keys in batches without
// holding up other Redis commands the way KEYS does.
//
// ─── Why no caching? ─────────────────────────────────────────────────────────
//
// The frontend polls this endpoint every 5 seconds (matching the queue monitor
// refresh rate). Caching with @Cacheable would defeat the purpose — the whole
// point is to show the current live state.

@RestController
@RequestMapping("/api/workers")
public class WorkerController {

    private static final Logger log = LoggerFactory.getLogger(WorkerController.class);
    private static final String HEARTBEAT_KEY_PREFIX = "worker:heartbeat:";

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;

    public WorkerController(RedisTemplate<String, String> redisTemplate,
                            ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper  = objectMapper;
    }

    @GetMapping
    @SuppressWarnings("null")
    public List<WorkerStatusResponse> getWorkers() {
        // redisTemplate.keys() — Redis KEYS command.
        // Returns null (not empty set) when no matching keys exist.
        // @SuppressWarnings("null") suppresses the IDE's @NonNull warning on the
        // pattern argument — same false-positive we've seen on other Redis calls.
        Set<String> keys = redisTemplate.keys(HEARTBEAT_KEY_PREFIX + "*");

        if (keys == null || keys.isEmpty()) {
            return List.of();  // no live workers — empty array in the response
        }

        List<WorkerStatusResponse> workers = new ArrayList<>();

        for (String key : keys) {
            String json = redisTemplate.opsForValue().get(key);

            if (json == null) {
                // Key existed when KEYS ran but expired before GET — race condition.
                // This is harmless: the worker just died between our two Redis calls.
                continue;
            }

            try {
                // objectMapper.readValue(json, WorkerStatusResponse.class)
                //   Parses the JSON string back into a WorkerStatusResponse record.
                //   Jackson matches JSON field names to record component names using
                //   the @JsonProperty annotations we put on the record.
                WorkerStatusResponse worker = objectMapper.readValue(json, WorkerStatusResponse.class);
                workers.add(worker);
            } catch (JsonProcessingException e) {
                // Malformed JSON in Redis — log and skip rather than failing the whole request.
                // Could happen if an older worker version wrote a different JSON shape.
                log.warn("[WorkerController] Skipping malformed heartbeat key={} json={}", key, json, e);
            }
        }

        // Sort newest lastSeen first so the primary worker appears at the top.
        // String ISO-8601 comparison is lexicographic, which equals chronological
        // for the format "2026-06-23T10:05:02.123" — no date parsing needed.
        workers.sort(Comparator.comparing(WorkerStatusResponse::lastSeen).reversed());

        return workers;
    }
}
