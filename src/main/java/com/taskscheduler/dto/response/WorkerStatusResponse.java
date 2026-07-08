package com.taskscheduler.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

// ─── Why a record instead of a class with Builder? ────────────────────────────
//
// TaskResponse uses the Builder pattern because it has 12 fields —
// a long constructor would be unreadable at the call site.
//
// WorkerStatusResponse has 4 fields and is assembled in exactly one place
// (WorkerController reading from Redis). A record is the right tool:
//
//   record  → immutable, constructor generated, getters generated, no boilerplate
//   Builder → still useful for 7+ fields or when fields are set in multiple steps
//
// Records were added in Java 16 (preview in 14/15).
// Spring Boot 3 requires Java 17+, so records are always available.
//
// Jackson (the JSON library Spring Boot uses) fully supports records since 2.12.
// @JsonProperty on each component tells Jackson which JSON key maps to which field
// — explicit and readable, no magic naming conventions to memorize.
public record WorkerStatusResponse(

    // The UUID this JVM instance generated at startup.
    // Stays the same for the lifetime of the process.
    @JsonProperty("workerId")
    String workerId,

    // ISO-8601 timestamp of the last heartbeat write.
    // Stored as a String (not LocalDateTime) so it survives the Redis round-trip
    // without needing a custom deserializer — Redis stores plain strings.
    @JsonProperty("lastSeen")
    String lastSeen,

    // "IDLE" when no task is in progress; "BUSY" while executing one.
    @JsonProperty("workerStatus")
    String workerStatus,

    // The task ID currently being processed, or null when IDLE.
    // Useful for correlating "what is this worker doing right now?" in the UI.
    @JsonProperty("currentTaskId")
    String currentTaskId

) {}
