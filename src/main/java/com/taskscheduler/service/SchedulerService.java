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

// ─── Why is the scheduler a separate class from TaskService? ──────────────────
//
// TaskService is the API's service layer — it responds to HTTP requests.
// It is stateless: a request comes in, work is done, response goes out.
//
// SchedulerService is a background process — it runs on its own timer,
// completely independent of HTTP traffic. No request triggers it.
//
// Keeping them separate means:
//   - TaskService stays focused on request/response logic
//   - SchedulerService stays focused on polling logic
//   - Each can be tested, modified, or even moved to a different server independently
//   - If you later replace polling with a message queue (Kafka, SQS), you only
//     change SchedulerService — TaskService is untouched
//
// ─── Why polling instead of event-driven? ────────────────────────────────────
//
// POLLING (what we're doing):
//   + Simple — no external infrastructure needed
//   + Easy to reason about: "every 10s, check the DB"
//   + Works well for moderate task volumes (hundreds/minute)
//   - Adds DB load even when there's nothing to do
//   - Minimum latency = polling interval (a task due at 10:00:01 runs at 10:00:10)
//   - Doesn't scale beyond a single node without distributed locking (Phase 3)
//
// EVENT-DRIVEN (e.g. Kafka, RabbitMQ — future phase):
//   + Tasks execute within milliseconds of being due
//   + Workers scale horizontally without coordination issues
//   - Requires an external message broker (more infrastructure)
//   - More complex to operate and debug
//
// Polling is the right choice for Phase 2. Switch to event-driven when
// task volume or latency requirements demand it.

@Service
public class SchedulerService {

    // SLF4J Logger — writes timestamped log lines to the console.
    // LoggerFactory.getLogger(SchedulerService.class) creates a logger
    // named after this class, so log output shows exactly which class logged it:
    //   2026-06-22 10:00:10 INFO  c.t.service.SchedulerService - [Scheduler] Found 3 due tasks
    private static final Logger log = LoggerFactory.getLogger(SchedulerService.class);

    private final TaskRepository taskRepository;
    private final TaskQueueProducer taskQueueProducer;
    private final LeaderElectionService leaderElectionService;

    public SchedulerService(TaskRepository taskRepository,
                            TaskQueueProducer taskQueueProducer,
                            LeaderElectionService leaderElectionService) {
        this.taskRepository      = taskRepository;
        this.taskQueueProducer   = taskQueueProducer;
        this.leaderElectionService = leaderElectionService;
    }

    // ─── @Scheduled ───────────────────────────────────────────────────────────
    //
    // @Scheduled marks a method to be run automatically by Spring's task scheduler.
    // Spring creates one background daemon thread at startup (because @EnableScheduling
    // is on the application class). That thread calls this method on the configured schedule.
    //
    // fixedDelay = 10_000  means:
    //   "wait 10,000 milliseconds AFTER this method finishes, then run it again"
    //
    // This is different from fixedRate:
    //   fixedRate  = 10_000 → run every 10s from the START of the previous run
    //                         If the method takes 3s, next run starts 7s later
    //                         If the method takes 15s (overruns), runs immediately
    //   fixedDelay = 10_000 → run every 10s from the END of the previous run
    //                         Always a 10s gap between runs, regardless of duration
    //
    // fixedDelay is safer for DB polling — if the query is slow, you don't stack up runs.
    //
    // Other options you'll see:
    //   cron = "0 * * * * *"  → cron expression (run at second 0 of every minute)
    //   initialDelay = 5_000  → wait 5s after app startup before first run
    @Scheduled(fixedDelay = 10_000)
    @Transactional
    public void pollAndQueueDueTasks() {
        // ── Phase 7: Leader election guard ────────────────────────────────────
        //
        // tryAcquireLeadership() does one of three things via an atomic Lua script:
        //   1. No leader key in Redis   → acquire it (become leader) → return true
        //   2. Leader key == our ID     → renew its TTL (stay leader) → return true
        //   3. Leader key == other ID   → do nothing                  → return false
        //
        // WHY HERE (inside @Transactional) instead of before it?
        //   Spring's @Transactional proxy is lazy about DB connections — it sets up
        //   the transaction context but does NOT acquire a connection from the pool
        //   until the first actual DB call (findByStatus... below). So the Redis
        //   check runs before any DB connection is consumed. The overhead is zero.
        //
        // WHY NOT a separate @Scheduled method for the election?
        //   The scheduler already runs every 10s — piggybacking the election on the
        //   same tick means the leader renews its lock on every cycle automatically.
        //   A separate election job would add a second @Scheduled tick with no benefit.
        if (!leaderElectionService.tryAcquireLeadership()) {
            // Standby instance — skip this poll cycle entirely.
            // The leader is handling scheduling. We just re-try next cycle.
            return;
        }

        LocalDateTime now = LocalDateTime.now();

        // Find all PENDING tasks whose scheduled time has arrived or passed.
        // scheduledTime = null means "run immediately" — those tasks are NOT caught
        // by this query (null is not <= now in SQL). We handle them separately below.
        List<Task> dueTasks = taskRepository
                .findByStatusAndScheduledTimeLessThanEqual(TaskStatus.PENDING, now);

        // Also pick up PENDING tasks with no scheduled time (run-immediately tasks).
        // These were submitted without a scheduledTime — they should be queued right away.
        List<Task> immediateTasks = taskRepository.findByStatus(TaskStatus.PENDING)
                .stream()
                .filter(t -> t.getScheduledTime() == null)
                .toList();  // Java 16+ — like .collect(Collectors.toList())

        // Merge both lists. A task can only appear in one list (has scheduledTime OR doesn't).
        List<Task> toQueue = new java.util.ArrayList<>(dueTasks);
        toQueue.addAll(immediateTasks);

        // ── Phase 5: Pick up RETRY tasks whose backoff window has expired ────────
        //
        // When a task fails, the worker sets status=RETRY and nextRetryTime=now+backoff.
        // The scheduler is responsible for picking these back up once the backoff expires
        // and re-queuing them — exactly the same as new PENDING tasks.
        //
        // This query: SELECT * FROM tasks WHERE status = 'RETRY' AND next_retry_time <= ?
        // The ? is now, so we only pick up tasks whose wait period has elapsed.
        List<Task> retryTasks = taskRepository
                .findByStatusAndNextRetryTimeLessThanEqual(TaskStatus.RETRY, now);

        toQueue.addAll(retryTasks);

        if (toQueue.isEmpty()) {
            // Nothing to do this cycle. Log at DEBUG so it doesn't spam the console
            // every 10 seconds in normal operation. Set logging.level to DEBUG to see it.
            log.debug("[Scheduler] No due tasks found at {}", now);
            return;
        }

        log.info("[Scheduler] Found {} due task(s) at {} — transitioning to QUEUED", toQueue.size(), now);

        for (Task task : toQueue) {
            TaskStatus previousStatus = task.getStatus(); // capture before overwriting
            task.setStatus(TaskStatus.QUEUED);
            task.setNextRetryTime(null); // clear so the field is only set while status=RETRY
            // @UpdateTimestamp on the entity ensures updatedAt refreshes automatically on save.
            taskRepository.save(task);
            log.info("[Scheduler] Task QUEUED — id={} name={} (was {})",
                    task.getId(), task.getTaskName(), previousStatus);

            // Push only the task ID into Redis. The worker fetches the full task
            // from MySQL when it pops the ID — so it always reads the freshest state.
            taskQueueProducer.enqueue(task.getId());
        }
    }
}
