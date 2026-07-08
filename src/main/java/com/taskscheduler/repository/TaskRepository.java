package com.taskscheduler.repository;

import com.taskscheduler.common.enums.TaskStatus;
import com.taskscheduler.domain.Task;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

// @Repository — marks this interface as a Spring Data repository bean.
//   Spring will find it during component scan and register it in the IoC container.
//   Technically optional when extending JpaRepository (Spring detects it anyway),
//   but it's good practice: it signals intent clearly and enables Spring's exception
//   translation (converts raw JDBC SQLExceptions into Spring's DataAccessException hierarchy).
//
// In C# terms, this is like a generic IRepository<T> interface wired up with
// Entity Framework — but Spring generates the entire implementation for you at
// startup. You write zero SQL or implementation code for standard operations.
@Repository
public interface TaskRepository extends JpaRepository<Task, String> {
    // JpaRepository<Task, String> means:
    //   Task   = the entity type this repository manages
    //   String = the type of the primary key (our UUID is stored as a String)
    //
    // By extending JpaRepository, you get these methods for FREE — no implementation needed:
    //
    //   save(task)              → INSERT or UPDATE (upsert based on ID presence)
    //   findById(id)            → SELECT WHERE id = ? → returns Optional<Task>
    //   findAll()               → SELECT * FROM tasks
    //   deleteById(id)          → DELETE WHERE id = ?
    //   existsById(id)          → SELECT COUNT(*) WHERE id = ?
    //   count()                 → SELECT COUNT(*) FROM tasks
    //
    // These are equivalent to DbSet<Task>.Add(), .Find(), .ToList(), .Remove() in EF Core.

    // ─── Custom query methods ─────────────────────────────────────────────────
    //
    // Spring Data JPA uses METHOD NAME PARSING to generate SQL automatically.
    // You don't write a query — Spring reads the method name and figures it out.
    //
    // findByStatus(status)
    //   → Spring sees: find + By + Status
    //   → Generates: SELECT * FROM tasks WHERE status = ?
    //   → Equivalent to: context.Tasks.Where(t => t.Status == status).ToList()
    List<Task> findByStatus(TaskStatus status);

    // findDueTasksForScheduling(now)
    //   → find + By + Status + And + ScheduledTime + LessThanEqual
    //   → SELECT * FROM tasks WHERE status = ? AND scheduled_time <= ?
    //
    // The scheduler calls this every 10 seconds passing:
    //   status        = PENDING
    //   scheduledTime = LocalDateTime.now()
    //
    // "LessThanEqual" maps to SQL's <=.
    // This gives us all PENDING tasks whose scheduled time has arrived or passed.
    //
    // Why not use @Query("SELECT t FROM Task t WHERE ...")?
    //   Method-name parsing is enough here and keeps things readable.
    //   @Query is better for complex joins, GROUP BY, or native SQL — not needed yet.
    List<Task> findByStatusAndScheduledTimeLessThanEqual(TaskStatus status, LocalDateTime scheduledTime);

    // findByStatusAndNextRetryTimeLessThanEqual(status, now)
    //   → SELECT * FROM tasks WHERE status = ? AND next_retry_time <= ?
    //
    // The scheduler calls this every 10 seconds with:
    //   status        = RETRY
    //   nextRetryTime = LocalDateTime.now()
    //
    // This finds tasks whose backoff period has expired and are ready to be
    // re-queued. The scheduler then transitions them to QUEUED and pushes their
    // IDs into Redis — identical to how it handles new PENDING tasks.
    List<Task> findByStatusAndNextRetryTimeLessThanEqual(TaskStatus status, LocalDateTime nextRetryTime);

    // findAllByOrderByCreatedAtDesc()
    //   → find all + order by + createdAt + desc
    //   → Generates: SELECT * FROM tasks ORDER BY created_at DESC
    //   → Returns newest tasks first — what the GET /api/tasks endpoint needs.
    //
    // Naming rules:
    //   findBy<Field>                → WHERE <field> = ?
    //   findAllBy                    → no filter, fetches everything
    //   OrderBy<Field>Asc/Desc       → ORDER BY <field> ASC/DESC
    //   findBy<Field1>And<Field2>    → WHERE field1 = ? AND field2 = ?
    //   findBy<Field>Containing      → WHERE field LIKE '%?%'
    // findByStatusAndLockedUntilLessThan(RUNNING, now)
    //   → SELECT * FROM tasks WHERE status = 'RUNNING' AND locked_until < ?
    //
    // Used by TaskRecoveryService every 30 seconds.
    // A task matches when:
    //   1. It is still in RUNNING state (no worker reported an outcome)
    //   2. Its lockedUntil timestamp has passed (the worker's deadline expired)
    //
    // "LessThan" (not LessThanEqual) means strictly before now, avoiding
    // false positives on tasks whose deadline is exactly the current millisecond.
    List<Task> findByStatusAndLockedUntilLessThan(TaskStatus status, LocalDateTime lockedUntil);

    List<Task> findAllByOrderByCreatedAtDesc();
}
