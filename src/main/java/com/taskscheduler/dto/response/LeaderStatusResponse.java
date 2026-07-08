package com.taskscheduler.dto.response;

// ─── Why a record? ────────────────────────────────────────────────────────────
//
// Four fields, assembled in one place (LeaderController), never mutated.
// A record is the right tool — no Builder needed, no boilerplate.
//
// Response shape:
// {
//   "leaderId":        "a1b2c3d4-...",   // which scheduler holds the Redis key
//   "schedulerId":     "e5f6g7h8-...",   // this instance's own UUID
//   "isLeader":        true,             // is THIS instance the current leader?
//   "leaderTtlSeconds": 24               // seconds until the leader key expires
// }
//
// Why expose both leaderId AND schedulerId?
//   When monitoring multiple instances, each instance's /api/leader response
//   will have the SAME leaderId (whoever holds the key) but a DIFFERENT
//   schedulerId (its own UUID). This lets you:
//     - Identify which instance is the leader (leaderId == schedulerId)
//     - See who the current leader is from any standby instance
//     - Verify failover worked (leaderId changes, a standby's schedulerId matches it)
//
// leaderTtlSeconds:
//   null  → no leader key in Redis (between elections, or Redis down)
//   1–30  → seconds remaining on the current leader's lock
//   Approaching 0 → leader is about to be replaced (or is actively renewing)
public record LeaderStatusResponse(

    // The scheduler ID currently stored under "scheduler:leader" in Redis.
    // null if no leader is currently elected (TTL expired, Redis unavailable).
    String leaderId,

    // This JVM instance's scheduler ID (UUID generated at startup).
    // Constant for the lifetime of the process.
    String schedulerId,

    // True if this instance is the current leader (leaderId == schedulerId).
    // Computed by re-reading Redis rather than relying on cached state.
    boolean isLeader,

    // Remaining TTL on the leader key in seconds.
    // Shows how fresh the leadership is. Renews to 30s on every successful poll.
    // null if no leader key exists.
    Long leaderTtlSeconds

) {}
