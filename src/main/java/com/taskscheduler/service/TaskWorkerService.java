package com.taskscheduler.service;

import com.taskscheduler.common.enums.TaskStatus;
import com.taskscheduler.domain.Task;
import com.taskscheduler.repository.TaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

// ─── Why the worker is separate from the scheduler ────────────────────────────
//
// SchedulerService  → asks "what tasks are due?" (DB query, every 10s)
// TaskQueueProducer → knows how to write to Redis
// TaskWorkerService → asks "is there work in the queue?" (Redis poll, every 5s)
//
// Each class has exactly one reason to change:
//   Scheduler changes if polling logic changes (interval, query).
//   Producer changes if the queue technology changes (Redis → Kafka).
//   Worker changes if execution logic changes (retry policy, handlers).
//
// They are connected only through the Redis queue key — no direct method calls
// between scheduler and worker. This is the decoupling the producer-consumer
// pattern provides.

// Java record (Java 16+): a concise immutable data carrier.
// Generates constructor, getters (success(), errorMessage()), equals, hashCode, toString.
// Avoids writing a full class just to return two values from simulateExecution().
record ExecutionResult(boolean success, String errorMessage) {}

@Service
public class TaskWorkerService {

    private static final Logger log = LoggerFactory.getLogger(TaskWorkerService.class);

    // ─── Exponential backoff schedule ────────────────────────────────────────
    //
    // Exponential backoff means each retry waits longer than the last.
    // The idea: if a task failed once, the cause (external API down, DB overload)
    // probably won't resolve in the next second. Give the system time to recover
    // before retrying — and give it more time with each successive failure.
    //
    // Our schedule (fixed rather than purely exponential for predictability):
    //   Attempt 1 failed → wait  1 minute  before retry 1
    //   Attempt 2 failed → wait  5 minutes before retry 2
    //   Attempt 3 failed → wait 15 minutes before retry 3
    //   Attempt 4 failed → maxRetries exhausted → DEAD
    //
    // Index is (retryCount - 1) after incrementing:
    //   retryCount becomes 1 → index 0 → 1 min
    //   retryCount becomes 2 → index 1 → 5 min
    //   retryCount becomes 3 → index 2 → 15 min
    // Beyond index 2, the last value (15 min) is reused if maxRetries > 3.
    private static final long[] BACKOFF_MINUTES = {1, 5, 15};

    // ─── Stuck-task threshold ─────────────────────────────────────────────────
    //
    // How long a task is allowed to remain in RUNNING state before the recovery
    // service considers the worker dead. Written to task.lockedUntil when the
    // worker claims the task (QUEUED → RUNNING).
    //
    // 5 minutes is chosen because:
    //   - Our slowest simulated task (type "SLOW") takes 3 seconds
    //   - Real tasks in early phases might take up to a minute
    //   - 5 minutes gives plenty of headroom without delaying crash detection too long
    //
    // This is separate from the Redis lock TTL (60 seconds):
    //   Redis lock TTL   → "release the concurrency guard after 60s"
    //   STUCK_THRESHOLD  → "declare the worker dead after 5 minutes"
    // A task that takes 2 minutes is fine for STUCK_THRESHOLD but its Redis lock
    // expired long ago. The lock is released in the finally block on completion,
    // so that's not a problem — the Redis lock is not what recovery checks.
    private static final Duration STUCK_THRESHOLD = Duration.ofMinutes(5);

    private final RedisTemplate<String, String> redisTemplate;
    private final TaskRepository taskRepository;
    private final DistributedLockService lockService;
    private final TaskQueueProducer taskQueueProducer;
    private final WorkerHeartbeatService heartbeatService;

    public TaskWorkerService(RedisTemplate<String, String> redisTemplate,
                             TaskRepository taskRepository,
                             DistributedLockService lockService,
                             TaskQueueProducer taskQueueProducer,
                             WorkerHeartbeatService heartbeatService) {
        this.redisTemplate    = redisTemplate;
        this.taskRepository   = taskRepository;
        this.lockService      = lockService;
        this.taskQueueProducer = taskQueueProducer;
        this.heartbeatService  = heartbeatService;
    }

    // ─── The consumer loop ────────────────────────────────────────────────────
    //
    // Runs every 5 seconds (faster than the scheduler's 10s because we want
    // tasks to start executing quickly after being queued).
    //
    // WHY @Scheduled + LPOP instead of blocking BLPOP?
    //   BLPOP blocks the thread until an item arrives — more efficient but:
    //   - Needs a dedicated thread (Spring's scheduler thread pool has one thread
    //     by default — blocking it would freeze all other @Scheduled methods).
    //   - More complex error handling (interrupted exceptions, reconnects).
    //   @Scheduled + LPOP is simpler and sufficient for Phase 3 scale.
    //   Phase 4 could swap in a dedicated listener thread using BLPOP.
    //
    // WHY NO @Transactional here?
    //   The method calls Thread.sleep() during simulated execution.
    //   A @Transactional method holds an open DB connection for its entire duration.
    //   Sleeping inside that transaction would hold the connection for 1–3 seconds
    //   on every task — exhausting the connection pool under any load.
    //   Instead, each taskRepository.save() call runs in its own short transaction
    //   (Spring Data JPA's save() is @Transactional by default on the repository).
    @Scheduled(fixedDelay = 5_000)
    public void processNextTask() {
        // LPOP task:queue — pops one item from the left (head) of the Redis list.
        // Returns null immediately if the queue is empty (non-blocking).
        // This is the consumer side of the RPUSH (producer) in TaskQueueProducer.
        String taskId = redisTemplate.opsForList().leftPop(TaskQueueProducer.TASK_QUEUE_KEY);

        if (taskId == null) {
            log.debug("[Worker] Queue empty — nothing to process");
            return;
        }

        log.info("[Worker] Popped task id={} from queue", taskId);

        // ── Distributed lock ──────────────────────────────────────────────────
        // tryAcquire attempts SET task:lock:<id> <token> NX PX 60000.
        // If another worker already holds the lock, this returns null and we skip.
        // The LPOP above already removed the ID from the queue so it won't be
        // retried unless the scheduler re-queues it — acceptable for Phase 4.
        String lockToken = lockService.tryAcquire(taskId);
        if (lockToken == null) {
            log.warn("[Worker] Skipping task id={} — lock held by another worker", taskId);
            return;
        }

        // finally guarantees release() runs even if an uncaught exception is thrown
        // during DB access or execution — prevents the lock from being stranded
        // until its TTL expires.
        try {
            // ── Step 1: load task from DB ─────────────────────────────────────
            Optional<Task> optional = taskRepository.findById(taskId);
            if (optional.isEmpty()) {
                log.warn("[Worker] Task id={} not found in DB — skipping", taskId);
                return;
            }

            Task task = optional.get();

            // Guard: only process tasks in QUEUED state.
            // Catches duplicate queue entries and tasks cancelled while waiting.
            if (task.getStatus() != TaskStatus.QUEUED) {
                log.warn("[Worker] Task id={} is {} not QUEUED — skipping", taskId, task.getStatus());
                return;
            }

            // ── Step 2: QUEUED → RUNNING ──────────────────────────────────────
            task.setStatus(TaskStatus.RUNNING);

            // Phase 6: stamp ownership so the recovery service can detect crashes.
            // lockedBy  = which JVM is running this task
            // lockedUntil = deadline; if still RUNNING after this time → presumed crashed
            task.setLockedBy(heartbeatService.getWorkerId());
            task.setLockedUntil(LocalDateTime.now().plus(STUCK_THRESHOLD));

            taskRepository.save(task);

            // Tell the heartbeat so GET /api/workers shows "BUSY" + this task ID.
            heartbeatService.markBusy(taskId);

            log.info("[Worker] Task RUNNING — id={} name={} type={} lockedUntil={}",
                    task.getId(), task.getTaskName(), task.getTaskType(), task.getLockedUntil());

            // ── Step 3: execute (simulated) ───────────────────────────────────
            // ExecutionResult is a Java record — a concise immutable data class.
            // Introduced in Java 16. Equivalent to:
            //   class ExecutionResult { final boolean success; final String errorMessage; }
            // but with auto-generated constructor, getters, equals, hashCode, toString.
            // We use it to carry both the success flag AND the error message out of
            // simulateExecution() without changing it to throw exceptions.
            ExecutionResult result = simulateExecution(task);

            // ── Step 4: RUNNING → SUCCESS, RETRY, or DEAD ────────────────────
            if (result.success()) {
                task.setStatus(TaskStatus.SUCCESS);
                task.setErrorMessage(null);
                task.setLockedBy(null);
                task.setLockedUntil(null);
                taskRepository.save(task);
                log.info("[Worker] Task SUCCESS — id={} name={}", task.getId(), task.getTaskName());
            } else {
                handleFailure(task, result.errorMessage());
            }

        } finally {
            // Always release — whether we succeeded, failed, or threw an exception.
            lockService.release(taskId, lockToken);
            // Return heartbeat to IDLE so GET /api/workers reflects the worker is free.
            heartbeatService.markIdle();
        }
    }

    // ─── Fake execution logic ─────────────────────────────────────────────────
    //
    // In a real system, this method would dispatch to a handler based on taskType:
    //   "EMAIL"       → EmailHandler.send(task.getPayload())
    //   "REPORT"      → ReportHandler.generate(task.getPayload())
    //   "MAINTENANCE" → MaintenanceHandler.run(task.getPayload())
    //
    // For Phase 3, we simulate work with a sleep and decide success/failure
    // based on taskType — so you can observe different outcomes by creating
    // tasks with different types.
    //
    // Task types and their simulated behaviour:
    //   "FAIL"    → always fails  (useful for testing the FAILED path)
    //   "SLOW"    → takes 3 seconds (useful for seeing RUNNING state in the UI)
    //   anything  → sleeps 1 second, succeeds 80% of the time
    private ExecutionResult simulateExecution(Task task) {
        String type = task.getTaskType().toUpperCase();

        try {
            switch (type) {
                case "FAIL" -> {
                    log.info("[Worker] Task type=FAIL — simulating failure");
                    Thread.sleep(500);
                    return new ExecutionResult(false, "Simulated failure: task type is FAIL");
                }
                case "SLOW" -> {
                    log.info("[Worker] Task type=SLOW — simulating 3s execution");
                    Thread.sleep(3_000);
                    return new ExecutionResult(true, null);
                }
                default -> {
                    log.info("[Worker] Task type={} — simulating 1s execution", type);
                    Thread.sleep(1_000);
                    boolean ok = Math.random() < 0.8;
                    return new ExecutionResult(ok, ok ? null : "Simulated transient failure");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[Worker] Task id={} interrupted during execution", task.getId());
            return new ExecutionResult(false, "Execution interrupted");
        }
    }

    // ─── Retry / dead-letter logic ────────────────────────────────────────────
    //
    // Called whenever a task execution returns a failure result.
    // Decides: should we retry later (RETRY) or give up forever (DEAD)?
    //
    // Decision flow:
    //   newRetryCount = retryCount + 1
    //   if newRetryCount < maxRetries  → RETRY, set nextRetryTime via backoff schedule
    //   if newRetryCount >= maxRetries → DEAD,  push to dead-letter queue
    //
    // We increment BEFORE comparing so that a task with maxRetries=3 gets exactly
    // three attempts total (retryCount values: 0→1→2→3=dead, not 0→1→2→retry again).
    private void handleFailure(Task task, String errorMessage) {
        int newRetryCount = task.getRetryCount() + 1;
        task.setRetryCount(newRetryCount);
        task.setErrorMessage(errorMessage);
        // Clear lock fields — the task is no longer running on this worker.
        // Whether it goes to RETRY or DEAD, it's not RUNNING anymore.
        task.setLockedBy(null);
        task.setLockedUntil(null);

        if (newRetryCount < task.getMaxRetries()) {
            LocalDateTime nextRetry = calculateNextRetryTime(newRetryCount);
            task.setStatus(TaskStatus.RETRY);
            task.setNextRetryTime(nextRetry);
            taskRepository.save(task);
            log.warn("[Worker] Task RETRY #{} — id={} name={} | next attempt at {} | reason: {}",
                    newRetryCount, task.getId(), task.getTaskName(), nextRetry, errorMessage);
        } else {
            task.setStatus(TaskStatus.DEAD);
            task.setNextRetryTime(null);
            taskRepository.save(task);
            taskQueueProducer.pushDeadLetter(task.getId());
            log.error("[Worker] Task DEAD — id={} name={} | exhausted {} retries | last error: {}",
                    task.getId(), task.getTaskName(), newRetryCount, errorMessage);
        }
    }

    // Maps retry attempt number to a wait duration using the BACKOFF_MINUTES array.
    // retryCount=1 → index 0 → 1 min
    // retryCount=2 → index 1 → 5 min
    // retryCount=3 → index 2 → 15 min
    // retryCount>3 → clamps to last index (15 min) — safe for maxRetries > 3
    private LocalDateTime calculateNextRetryTime(int retryCount) {
        int index = Math.min(retryCount - 1, BACKOFF_MINUTES.length - 1);
        return LocalDateTime.now().plusMinutes(BACKOFF_MINUTES[index]);
    }
}
