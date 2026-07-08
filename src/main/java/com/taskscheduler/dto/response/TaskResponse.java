package com.taskscheduler.dto.response;

import com.taskscheduler.common.enums.TaskStatus;

import java.time.LocalDateTime;

// TaskResponse is what the API sends BACK to the client.
// It is an immutable object — once built, its values never change.
// All fields are private final: set once in the constructor, never modified.
//
// We use the Builder Pattern here. Instead of a constructor like:
//   new TaskResponse(id, taskName, taskType, payload, status, ...) ← 9 args, hard to read
// We write:
//   TaskResponse.builder()
//       .id("abc-123")
//       .taskName("send-email")
//       .status(TaskStatus.PENDING)
//       .build();
// Much more readable — and you can omit optional fields without remembering their position.
//
// This is the standard Java Builder Pattern. Lombok's @Builder generates exactly
// this code automatically — here we're writing it explicitly so you can see what happens.
public class TaskResponse {

    private final String id;
    private final String taskName;
    private final String taskType;
    private final String payload;
    private final TaskStatus status;
    private final LocalDateTime scheduledTime;
    private final int retryCount;
    private final int maxRetries;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;
    private final String errorMessage;         // last failure message; null if never failed
    private final LocalDateTime nextRetryTime; // when status=RETRY, earliest re-queue time
    private final String lockedBy;             // workerId currently running this task; null otherwise
    private final LocalDateTime lockedUntil;   // crash-detection deadline while RUNNING; null otherwise

    // Private constructor — only the Builder can call this.
    // Forces all callers to use the builder instead of calling new TaskResponse(...).
    private TaskResponse(Builder builder) {
        this.id            = builder.id;
        this.taskName      = builder.taskName;
        this.taskType      = builder.taskType;
        this.payload       = builder.payload;
        this.status        = builder.status;
        this.scheduledTime = builder.scheduledTime;
        this.retryCount    = builder.retryCount;
        this.maxRetries    = builder.maxRetries;
        this.createdAt     = builder.createdAt;
        this.updatedAt     = builder.updatedAt;
        this.errorMessage  = builder.errorMessage;
        this.nextRetryTime = builder.nextRetryTime;
        this.lockedBy      = builder.lockedBy;
        this.lockedUntil   = builder.lockedUntil;
    }

    // Static factory method: TaskResponse.builder() creates and returns a new Builder.
    // Static means you call it on the class, not on an instance.
    public static Builder builder() {
        return new Builder();
    }

    // ─── Getters ───────────────────────────────────────────────────────────────
    // No setters — this object is read-only after construction.
    // Jackson uses these getters to serialize the object into JSON for the HTTP response.

    public String getId()                  { return id; }
    public String getTaskName()            { return taskName; }
    public String getTaskType()            { return taskType; }
    public String getPayload()             { return payload; }
    public TaskStatus getStatus()          { return status; }
    public LocalDateTime getScheduledTime(){ return scheduledTime; }
    public int getRetryCount()             { return retryCount; }
    public int getMaxRetries()             { return maxRetries; }
    public LocalDateTime getCreatedAt()    { return createdAt; }
    public LocalDateTime getUpdatedAt()    { return updatedAt; }
    public String getErrorMessage()        { return errorMessage; }
    public LocalDateTime getNextRetryTime(){ return nextRetryTime; }
    public String getLockedBy()            { return lockedBy; }
    public LocalDateTime getLockedUntil()  { return lockedUntil; }

    // ─── Static Inner Builder Class ───────────────────────────────────────────
    // A static nested class belongs to the outer class but has no reference to
    // an outer instance. You access it via: new TaskResponse.Builder()
    //
    // Each setter method on the Builder:
    //   1. Sets the field value
    //   2. Returns "this" (the Builder itself) — enables method chaining:
    //      builder.id("x").taskName("y").build()  ← each call returns the same builder
    public static class Builder {

        // Builder fields mirror the TaskResponse fields.
        // These are mutable (no final) — they get set one by one during chaining.
        private String id;
        private String taskName;
        private String taskType;
        private String payload;
        private TaskStatus status;
        private LocalDateTime scheduledTime;
        private int retryCount;
        private int maxRetries;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
        private String errorMessage;
        private LocalDateTime nextRetryTime;
        private String lockedBy;
        private LocalDateTime lockedUntil;

        // Package-private constructor — only TaskResponse.builder() should create this.
        Builder() {}

        // Each method sets a field and returns "this" Builder for chaining.
        // Return type is Builder (not void) — that's what enables the fluent chain.
        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder taskName(String taskName) {
            this.taskName = taskName;
            return this;
        }

        public Builder taskType(String taskType) {
            this.taskType = taskType;
            return this;
        }

        public Builder payload(String payload) {
            this.payload = payload;
            return this;
        }

        public Builder status(TaskStatus status) {
            this.status = status;
            return this;
        }

        public Builder scheduledTime(LocalDateTime scheduledTime) {
            this.scheduledTime = scheduledTime;
            return this;
        }

        public Builder retryCount(int retryCount) {
            this.retryCount = retryCount;
            return this;
        }

        public Builder maxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
            return this;
        }

        public Builder createdAt(LocalDateTime createdAt) {
            this.createdAt = createdAt;
            return this;
        }

        public Builder updatedAt(LocalDateTime updatedAt) {
            this.updatedAt = updatedAt;
            return this;
        }

        public Builder errorMessage(String errorMessage) {
            this.errorMessage = errorMessage;
            return this;
        }

        public Builder nextRetryTime(LocalDateTime nextRetryTime) {
            this.nextRetryTime = nextRetryTime;
            return this;
        }

        public Builder lockedBy(String lockedBy) {
            this.lockedBy = lockedBy;
            return this;
        }

        public Builder lockedUntil(LocalDateTime lockedUntil) {
            this.lockedUntil = lockedUntil;
            return this;
        }

        // build() is the terminal method — it creates the final TaskResponse.
        // Calls the private TaskResponse constructor, passing this Builder as the argument.
        // After this, the Builder is discarded; the immutable TaskResponse is returned.
        public TaskResponse build() {
            return new TaskResponse(this);
        }
    }
}
