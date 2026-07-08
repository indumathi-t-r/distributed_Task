package com.taskscheduler.dto.request;

import jakarta.validation.constraints.*;

import java.time.LocalDateTime;

// CreateTaskRequest is the DTO (Data Transfer Object) that carries the
// data a client sends in the POST /api/tasks request body.
//
// Why not use the Task entity directly as the request body?
//   1. Security: the client must NOT be able to set id, status, retryCount,
//      createdAt, or updatedAt — those are server-controlled.
//   2. Validation: different rules apply on input vs what the entity stores.
//   3. Decoupling: your HTTP API contract can change without touching the DB entity.
//
// This pattern is identical to ViewModel or request DTO in ASP.NET Core.
public class CreateTaskRequest {

    // @NotBlank — validation constraint. Fails if the value is:
    //   - null
    //   - an empty string ""
    //   - a whitespace-only string "   "
    //   message = "..." sets the error shown in the 400 response body.
    //   Like [Required] in C# data annotations, but stricter about whitespace.
    @NotBlank(message = "Task name is required")

    // @Size(max = 255) — validates that the string length is at most 255 characters.
    //   Like [StringLength(255)] in C#.
    @Size(max = 255, message = "Task name must not exceed 255 characters")
    private String taskName;

    @NotBlank(message = "Task type is required")
    @Size(max = 100, message = "Task type must not exceed 100 characters")
    private String taskType;

    // payload is optional — no validation constraint.
    // A task might carry extra JSON data (e.g., { "userId": 42, "invoiceId": 7 })
    // or might need none at all (just a type and schedule is enough).
    private String payload;

    // scheduledTime is optional. null means "run immediately".
    // Jackson automatically parses ISO-8601 strings like "2026-06-08T14:00:00"
    // into LocalDateTime when deserializing the JSON body.
    private LocalDateTime scheduledTime;

    // @Min(0)  → the integer value must be >= 0
    // @Max(10) → the integer value must be <= 10
    // Like [Range(0, 10)] in C# data annotations.
    //
    // Default value is 3: if the client sends a request without "maxRetries",
    // this field initializes to 3 automatically (Java primitive int default is 0,
    // but we explicitly assign 3 here).
    @Min(value = 0, message = "maxRetries must be at least 0")
    @Max(value = 10, message = "maxRetries cannot exceed 10")
    private int maxRetries = 3;

    // ─── No-arg constructor ────────────────────────────────────────────────────
    // Jackson (the JSON library) requires a no-arg constructor to deserialize
    // JSON into this object. Jackson creates an empty object with this constructor,
    // then calls each setter to fill in the values from the JSON keys.
    public CreateTaskRequest() {}

    // ─── Getters ───────────────────────────────────────────────────────────────
    // The service layer calls these to read the values after Jackson populates them.

    public String getTaskName() {
        return taskName;
    }

    public String getTaskType() {
        return taskType;
    }

    public String getPayload() {
        return payload;
    }

    public LocalDateTime getScheduledTime() {
        return scheduledTime;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    // ─── Setters ───────────────────────────────────────────────────────────────
    // Jackson calls these setters when deserializing the JSON request body.
    // For example, the JSON key "taskName" → Jackson calls setTaskName("...").
    // This is exactly like property binding in ASP.NET Core model binding.

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public void setTaskType(String taskType) {
        this.taskType = taskType;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public void setScheduledTime(LocalDateTime scheduledTime) {
        this.scheduledTime = scheduledTime;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }
}
