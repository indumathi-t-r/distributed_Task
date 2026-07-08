package com.taskscheduler.domain;

import com.taskscheduler.common.enums.TaskStatus;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

// @Entity — tells Hibernate: "this class maps to a database table."
//   Hibernate will generate/manage the schema for it.
//   Like the [Table] attribute in Entity Framework.
//
// @Table(name = "tasks") — explicitly names the database table.
//   Without this, Hibernate defaults to the class name in lowercase.
//   Being explicit avoids surprises if you rename the class.
@Entity
@Table(name = "tasks")
public class Task {

    // @Id — marks this as the primary key. Every JPA entity must have one.
    //
    // @GeneratedValue(strategy = GenerationType.UUID)
    //   Tells Hibernate to auto-generate a UUID before INSERT.
    //   UUIDs look like "550e8400-e29b-41d4-a716-446655440000".
    //   Better than auto-increment integers for distributed systems —
    //   two different servers can generate IDs that never collide.
    //
    // @Column(updatable = false) — once written, this column is never included in UPDATE.
    //   Even if you call task.setId("something"), Hibernate ignores it on save.
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false, length = 36)
    private String id;

    // @Column(name = "task_name") — maps this field to the "task_name" column.
    //   Java uses camelCase (taskName), SQL uses snake_case (task_name).
    //   nullable = false → NOT NULL constraint in the database.
    //   length = 255 → VARCHAR(255) in MySQL.
    @Column(name = "task_name", nullable = false, length = 255)
    private String taskName;

    @Column(name = "task_type", nullable = false, length = 100)
    private String taskType;

    // columnDefinition = "TEXT" — overrides the default column type.
    //   A plain String field maps to VARCHAR(255) by default.
    //   TEXT allows up to 65,535 characters — needed for JSON payloads.
    @Column(columnDefinition = "TEXT")
    private String payload;

    // @Enumerated(EnumType.STRING) — stores the enum as its name in the DB.
    //   "PENDING", "QUEUED", "RUNNING" etc. are stored as plain strings.
    //   Always use STRING not ORDINAL — ordinal stores 0,1,2... so reordering
    //   enum constants would corrupt all existing rows.
    //
    // columnDefinition = "VARCHAR(50)" — forces Hibernate to use VARCHAR.
    //   Without this, Hibernate 6 on MySQL creates a native ENUM column:
    //     status ENUM('PENDING','QUEUED') NOT NULL
    //   MySQL native ENUMs are rigid — adding a new Java enum value requires
    //   an ALTER TABLE statement (DDL) to extend the MySQL ENUM type, and
    //   ddl-auto: update does NOT do this automatically. New values cause
    //   a "Data truncation" error at runtime.
    //   VARCHAR(50) stores the same strings but accepts any new value
    //   without touching the DB schema — just add the constant to the Java enum.
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(50)")
    private TaskStatus status;

    @Column(name = "scheduled_time")
    private LocalDateTime scheduledTime;

    // Java primitive int defaults to 0 automatically.
    // This means retryCount starts at 0 without explicit initialization.
    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "max_retries", nullable = false)
    private int maxRetries;

    // Stores the error message from the last failed execution attempt.
    // TEXT because stack traces or external API error bodies can exceed VARCHAR(255).
    // null when the task has never failed.
    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    // When status = RETRY, this is the earliest time the scheduler may re-queue the task.
    // null for all other statuses — the scheduler ignores tasks where this is null.
    // The exponential backoff calculation writes here when a failure is recorded.
    @Column(name = "next_retry_time")
    private LocalDateTime nextRetryTime;

    // ─── Phase 6: Worker lock tracking ───────────────────────────────────────
    //
    // These two fields let the recovery service identify zombie tasks — tasks left
    // in RUNNING state after the worker that claimed them crashed.
    //
    // Lifecycle:
    //   QUEUED → RUNNING : set lockedBy = workerId, lockedUntil = now + 5 min
    //   RUNNING → SUCCESS : clear both (task finished cleanly)
    //   RUNNING → RETRY/DEAD : clear both (handleFailure recorded the outcome)
    //   RUNNING + lockedUntil < now : TaskRecoveryService resets to PENDING
    //
    // Why NOT use the Redis lock TTL (60s) as the stuck threshold?
    //   60 seconds is too short — a real task might legitimately take 2–3 minutes.
    //   The Redis lock is a concurrency guard (one worker at a time), not a timeout.
    //   lockedUntil is a separate concern: "how long should this task be allowed
    //   to run before we declare the worker dead?"
    //
    // Why store this in MySQL instead of only in Redis?
    //   Redis lock expires after 60s, losing the workerId.
    //   Storing in MySQL gives a durable record visible to the recovery query,
    //   the task detail API, and any audit log.

    // The UUID of the worker JVM currently executing this task.
    // null when the task is not in RUNNING state.
    @Column(name = "locked_by", length = 100)
    private String lockedBy;

    // The deadline by which the worker must finish or be considered crashed.
    // Set to now + STUCK_THRESHOLD when the worker transitions the task to RUNNING.
    // TaskRecoveryService queries: WHERE status='RUNNING' AND locked_until < now
    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;

    // @CreationTimestamp — Hibernate sets this automatically to NOW() on INSERT.
    //   updatable = false ensures Hibernate never changes it on UPDATE.
    //   You never set this field manually — Hibernate owns it.
    @CreationTimestamp
    @Column(name = "created_at", updatable = false, nullable = false)
    private LocalDateTime createdAt;

    // @UpdateTimestamp — Hibernate updates this to NOW() on every INSERT and UPDATE.
    //   Every time you call taskRepository.save(task), this gets refreshed automatically.
    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    // ─── Constructors ─────────────────────────────────────────────────────────
    //
    // JPA REQUIRES a no-argument constructor.
    // When Hibernate loads a row from the database, it:
    //   1. Creates an empty object using this no-arg constructor
    //   2. Then fills in the fields via reflection
    // Without this constructor, Hibernate cannot instantiate the entity.
    public Task() {}

    // ─── Getters ──────────────────────────────────────────────────────────────
    // In Java, fields are private by convention. Getters are the public API.
    // Like { get; } properties in C# — but written as explicit methods.
    // The naming convention is: get + FieldName (capitalized first letter).

    public String getId() {
        return id;
    }

    public String getTaskName() {
        return taskName;
    }

    public String getTaskType() {
        return taskType;
    }

    public String getPayload() {
        return payload;
    }

    public TaskStatus getStatus() {
        return status;
    }

    public LocalDateTime getScheduledTime() {
        return scheduledTime;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    // ─── Setters ──────────────────────────────────────────────────────────────
    // Setters allow the service layer to change field values.
    // Note: no setter for id, createdAt, updatedAt — those are server-managed.
    // Like { set; } properties in C# — but written as explicit void methods.

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public void setTaskType(String taskType) {
        this.taskType = taskType;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    // The most important setter — the service calls this to transition task states.
    public void setStatus(TaskStatus status) {
        this.status = status;
    }

    public void setScheduledTime(LocalDateTime scheduledTime) {
        this.scheduledTime = scheduledTime;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public LocalDateTime getNextRetryTime() {
        return nextRetryTime;
    }

    public void setNextRetryTime(LocalDateTime nextRetryTime) {
        this.nextRetryTime = nextRetryTime;
    }

    public String getLockedBy() {
        return lockedBy;
    }

    public void setLockedBy(String lockedBy) {
        this.lockedBy = lockedBy;
    }

    public LocalDateTime getLockedUntil() {
        return lockedUntil;
    }

    public void setLockedUntil(LocalDateTime lockedUntil) {
        this.lockedUntil = lockedUntil;
    }
}
