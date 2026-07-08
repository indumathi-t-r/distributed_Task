package com.taskscheduler.controller;

import com.taskscheduler.dto.response.LeaderStatusResponse;
import com.taskscheduler.service.LeaderElectionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// ─── GET /api/leader ─────────────────────────────────────────────────────────
//
// Returns the current leader election state as seen by THIS instance.
//
// In a single-instance deployment (Phase 7 dev setup):
//   {
//     "leaderId":         "a1b2c3d4-...",
//     "schedulerId":      "a1b2c3d4-...",  ← same UUID, this IS the leader
//     "isLeader":         true,
//     "leaderTtlSeconds": 27
//   }
//
// In a two-instance deployment, hit /api/leader on BOTH instances:
//   Instance A (leader):   isLeader = true,  leaderId = schedulerId
//   Instance B (standby):  isLeader = false, leaderId = A's schedulerId
//
// After killing instance A, wait 30 seconds, then hit /api/leader on B:
//   Instance B (new leader): isLeader = true, leaderId = B's schedulerId
//   ← failover has happened
//
// ─── Why three Redis reads per request? ──────────────────────────────────────
//
// getLeaderId(), isCurrentLeader(), and getLeaderTtlSeconds() each do one
// Redis GET or TTL command. They could race (leaderId changes between calls),
// but the inconsistency window is milliseconds and the data is for human
// monitoring — not a correctness-critical operation.
//
// A single-atomic Lua script could snapshot all three fields together, but
// the added complexity isn't worth it for a monitoring endpoint. If you need
// strong consistency here, wrap all three into one script.
@RestController
@RequestMapping("/api/leader")
public class LeaderController {

    private final LeaderElectionService leaderElectionService;

    public LeaderController(LeaderElectionService leaderElectionService) {
        this.leaderElectionService = leaderElectionService;
    }

    @GetMapping
    public LeaderStatusResponse getLeaderStatus() {
        return new LeaderStatusResponse(
                leaderElectionService.getLeaderId(),
                leaderElectionService.getSchedulerId(),
                leaderElectionService.isCurrentLeader(),
                leaderElectionService.getLeaderTtlSeconds()
        );
    }
}
