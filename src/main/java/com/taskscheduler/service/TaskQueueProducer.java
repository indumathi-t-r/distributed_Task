package com.taskscheduler.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

// ─── Producer-Consumer Pattern ────────────────────────────────────────────────
//
// This is one of the most important patterns in distributed systems.
//
// PROBLEM WITHOUT IT:
//   The scheduler finds a task and directly executes it in the same thread.
//   - If execution takes 30 seconds, the scheduler is blocked for 30 seconds.
//   - If 100 tasks become due simultaneously, they execute one at a time.
//   - If execution crashes, it takes the scheduler down too.
//
// THE PATTERN:
//   Producer  → puts work items into a shared queue
//   Queue     → holds the work items (Redis list in our case)
//   Consumer  → takes work items from the queue and does the actual work
//
//   Scheduler (producer)      Redis queue        Worker (consumer)
//       │                         │                    │
//       │   RPUSH task:queue      │                    │
//       │   "task-id-abc"  ──────►│                    │
//       │                         │   LPOP task:queue  │
//       │                         │◄───────────────────│
//       │                         │   "task-id-abc"    │
//       │                         │───────────────────►│
//       │                         │                    │  execute task
//
// WHY THIS DECOUPLES SCHEDULER AND WORKER:
//   - The scheduler's only job: find due tasks, push IDs to Redis, done.
//     It doesn't know or care how tasks are executed.
//   - The worker's only job: pop an ID, fetch the task, execute it.
//     It doesn't know or care how tasks got into the queue.
//   - They never call each other directly. Redis is the only coupling point.
//   - You can run multiple workers in parallel — each pops a different ID.
//   - You can restart the worker without stopping the scheduler.
//   - You can replace Redis with Kafka, SQS, or RabbitMQ later — only this
//     class and TaskWorkerService change, nothing else.
//
// WHY REDIS LIST AS A QUEUE?
//   Redis is a key-value store that supports rich data structures.
//   A Redis LIST is a doubly-linked list of strings with O(1) push/pop.
//
//   We use it as a FIFO queue:
//     RPUSH key value  → push to the RIGHT (tail) of the list  [a, b, c, →new]
//     LPOP  key        → pop  from the LEFT  (head) of the list [oldest←, b, c]
//
//   This gives first-in-first-out order: tasks queued first are executed first.
//
//   Alternatives:
//     Kafka      → durable, replayable, built for millions/sec — overkill here
//     RabbitMQ   → richer routing (exchanges, bindings) — more complex
//     DB table   → polling the DB for QUEUED tasks works but adds load
//     Redis List → fast, simple, good enough for Phase 3

@Service
public class TaskQueueProducer {

    private static final Logger log = LoggerFactory.getLogger(TaskQueueProducer.class);

    // The Redis key for our queue. All task IDs sit under this key as a List.
    // Using a namespace prefix "task:" is a Redis convention — it groups related
    // keys together and avoids collisions if you later add other Redis keys.
    static final String TASK_QUEUE_KEY = "task:queue";

    // ─── Dead-Letter Queue ────────────────────────────────────────────────────
    //
    // A dead-letter queue (DLQ) is a separate queue for messages that have
    // permanently failed processing — in our case, tasks that have exhausted
    // every retry attempt.
    //
    // WHY A SEPARATE KEY INSTEAD OF JUST LEAVING THE TASK AS DEAD IN MYSQL?
    //   The DB record shows the final state, but you need a signal that something
    //   needs human attention RIGHT NOW. The DLQ is that signal.
    //
    // What you do with the DLQ (not built yet, Phase 6+):
    //   - A separate monitoring job polls `task:dlq` and sends an alert (email, Slack, PagerDuty)
    //   - An ops tool lets you inspect the payload and decide: fix and re-queue, or discard
    //   - Metrics: DLQ length is the key reliability SLO metric ("how many tasks are truly broken?")
    //
    // The DLQ uses the same RPUSH / LPOP pattern as the main queue — same Redis
    // primitive, different key, different consumer (not yet built).
    static final String DEAD_LETTER_QUEUE_KEY = "task:dlq";

    // RedisTemplate<String, String> — we configured this bean in RedisConfig.
    // The generic types tell the compiler: both keys AND values are Strings.
    private final RedisTemplate<String, String> redisTemplate;

    public TaskQueueProducer(RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    // Called by SchedulerService once per due task.
    // We only push the task's UUID — not the whole Task object.
    //
    // WHY JUST THE ID, NOT THE WHOLE TASK?
    //   1. The task data might change between enqueue and execution.
    //      If the worker re-fetches from MySQL, it always gets the latest state.
    //   2. UUIDs are tiny (36 bytes). Serializing a full Task object wastes memory.
    //   3. The worker needs a DB fetch anyway (to update status), so the re-fetch
    //      costs nothing extra.
    public void enqueue(String taskId) {
        if (taskId == null) {
            log.warn("[Producer] enqueue() called with null taskId — skipping");
            return;
        }
        // opsForList() returns a ListOperations object — the API for Redis list commands.
        // rightPush(key, value) → RPUSH task:queue <taskId>
        // Returns the new length of the list after the push.
        Long queueLength = redisTemplate.opsForList().rightPush(TASK_QUEUE_KEY, taskId);
        log.info("[Producer] Enqueued task id={} | queue length={}", taskId, queueLength);
    }

    // Called by TaskWorkerService to inspect queue depth for logging.
    public Long queueSize() {
        return redisTemplate.opsForList().size(TASK_QUEUE_KEY);
    }

    // Called by TaskWorkerService when a task exhausts all retries.
    // Pushes the task ID to the dead-letter queue for manual review.
    @SuppressWarnings("null") // same false-positive as enqueue() — Spring @NonNull params
    public void pushDeadLetter(String taskId) {
        if (taskId == null) return;
        Long dlqLength = redisTemplate.opsForList().rightPush(DEAD_LETTER_QUEUE_KEY, taskId);
        log.warn("[Producer] Task id={} pushed to dead-letter queue | dlq length={}", taskId, dlqLength);
    }
}
