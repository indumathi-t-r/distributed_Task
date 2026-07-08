package com.taskscheduler.common.enums;

// A Java enum — exactly like an enum in C#.
// Each constant represents one valid state in the task lifecycle.
//
// PENDING   → task has been submitted, waiting to be picked up by the scheduler
// CANCELLED → client explicitly cancelled the task before it started
//
// Future phases will add: QUEUED, RUNNING, SUCCESS, FAILED, RETRY, DEAD
//
// In the database, this is stored as a VARCHAR ("PENDING", "CANCELLED")
// because we use @Enumerated(EnumType.STRING) on the Task entity.
// Storing the name (not the ordinal) is important — if you reorder enum
// constants later, ordinal-based storage (EnumType.ORDINAL) would corrupt
// all existing records. STRING is always safer.
public enum TaskStatus {
    PENDING,    // submitted, waiting for scheduled time
    QUEUED,     // scheduler confirmed it's due, pushed to Redis queue
    RUNNING,    // worker popped it from Redis and is executing it
    SUCCESS,    // worker finished successfully
    RETRY,      // execution failed but retries remain — waiting for backoff to expire
    FAILED,     // terminal failure (kept for immediate non-retryable errors, unused now)
    DEAD,       // exhausted all retries — pushed to dead-letter queue
    CANCELLED   // soft-deleted by the API before it ran
}
