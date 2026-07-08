package com.taskscheduler.service;

import com.taskscheduler.common.enums.TaskStatus;
import com.taskscheduler.domain.Task;
import com.taskscheduler.repository.TaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

// ─── The worker crash problem ─────────────────────────────────────────────────
//
// Normal execution flow (no crash):
//   1. Worker pops task ID from Redis queue
//   2. Acquires Redis distributed lock (SET NX PX 60000)
//   3. Sets task.status = RUNNING in MySQL
//      + task.lockedBy  = workerId
//      + task.lockedUntil = now + 5 minutes
//   4. Executes the task
//   5. Sets task.status = SUCCESS / RETRY / DEAD in MySQL
//      + clears lockedBy, lockedUntil
//   6. Releases the Redis lock
//
// When the worker crashes between step 3 and step 5:
//   - MySQL:  task.status = RUNNING  ← never updated
//             task.lockedUntil = <past timestamp> ← past its deadline
//   - Redis:  distributed lock expires after 60 seconds (Phase 4 TTL)
//   - Queue:  task ID was already popped — not in Redis queue
//
// Result: task is a "zombie" — permanently stuck in RUNNING. No worker will
// ever finish it because it's not in the queue and not PENDING/QUEUED.
//
// ─── The fix ─────────────────────────────────────────────────────────────────
//
// This recovery service runs every 30 seconds and queries:
//   SELECT * FROM tasks WHERE status = 'RUNNING' AND locked_until < NOW()
//
// A task matching this condition has been in RUNNING state past its deadline —
// the worker that claimed it is presumed dead.
//
// Recovery action: reset status = PENDING, clear lockedBy/lockedUntil.
// The SchedulerService will pick it up in its next 10-second cycle and re-queue it.
//
// ─── Why PENDING instead of QUEUED? ─────────────────────────────────────────
//
// Setting to PENDING lets the SchedulerService follow its normal code path:
//   PENDING → QUEUED → Redis queue → Worker
//
// Setting directly to QUEUED + pushing to Redis bypasses the scheduler,
// coupling RecoveryService to the queue implementation. Better to reuse the
// established path than duplicate the enqueueing logic.
//
// ─── Why NOT increment retryCount? ───────────────────────────────────────────
//
// retryCount represents business logic failures — times the task executed and
// produced a wrong outcome (exception, error response from external API, etc.).
//
// A worker crash is an infrastructure failure, not a task failure. The task
// may not have executed at all. Penalizing it by consuming a retry would:
//   - Potentially exhaust retries before the task ever runs
//   - Mask the real failure count (making it look like the task failed N times
//     when it really just had bad luck with JVM crashes)
//
// Trade-off: if the same task causes the JVM to crash every time (bad input that
// triggers a JVM bug), it will loop forever. A production system would add a
// separate "crash count" field. For Phase 6, PENDING reset without count
// increment is the right default.

@Service
public class TaskRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(TaskRecoveryService.class);

    private final TaskRepository taskRepository;

    public TaskRecoveryService(TaskRepository taskRepository) {
        this.taskRepository = taskRepository;
    }

    // ─── Recovery scan ────────────────────────────────────────────────────────
    //
    // fixedDelay = 30_000 — runs 30 seconds after the previous run finishes.
    // This is longer than the heartbeat interval (10s) but short enough to
    // recover stuck tasks within a minute of a crash.
    //
    // @Transactional — wraps the entire scan + update loop in one transaction.
    // All task resets either commit together or roll back together.
    // This is safe here because:
    //   1. We're only reading and writing task rows (no long external calls)
    //   2. The operation finishes in milliseconds (no sleep, no IO)
    //   3. We need atomicity: don't want half the stuck tasks reset if the
    //      transaction fails partway through
    @Scheduled(fixedDelay = 30_000)
    @Transactional
    public void recoverStuckTasks() {
        LocalDateTime now = LocalDateTime.now();

        // findByStatusAndLockedUntilLessThan(RUNNING, now)
        //   → WHERE status = 'RUNNING' AND locked_until < ?
        // Only tasks past their deadline are returned — tasks actively running
        // (lockedUntil still in the future) are left alone.
        List<Task> stuckTasks = taskRepository
                .findByStatusAndLockedUntilLessThan(TaskStatus.RUNNING, now);

        if (stuckTasks.isEmpty()) {
            log.debug("[Recovery] No stuck tasks at {}", now);
            return;
        }

        log.warn("[Recovery] Found {} stuck task(s) — worker crash suspected", stuckTasks.size());

        for (Task task : stuckTasks) {
            // Capture lockedBy BEFORE clearing it — the setter overwrites it
            // and we want the original value in the log message below.
            String previousWorker = task.getLockedBy();

            // Reset to PENDING — SchedulerService picks this up within 10 seconds
            // and transitions it to QUEUED + pushes to the Redis queue.
            task.setStatus(TaskStatus.PENDING);
            task.setLockedBy(null);
            task.setLockedUntil(null);
            // retryCount intentionally NOT incremented — see class-level comment.

            taskRepository.save(task);

            log.warn("[Recovery] Task PENDING (recovered) — id={} name={} | was locked by worker={}",
                    task.getId(), task.getTaskName(), previousWorker);
        }
    }
}
