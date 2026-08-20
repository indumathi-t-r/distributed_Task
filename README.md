# Task Scheduler

A distributed task scheduling system built with Spring Boot, Redis, MySQL, and React. Demonstrates production patterns including distributed locking, worker heartbeats, leader election, exponential retry, and dead-letter queues.

---

## Table of Contents

1. [Project Overview](#1-project-overview)
2. [System Design](#2-system-design)
3. [Architecture Diagram](#3-architecture-diagram)
4. [Tech Stack](#4-tech-stack)
5. [Features](#5-features)
6. [API Documentation](#6-api-documentation)
7. [How to Run Locally](#7-how-to-run-locally)
8. [Failure Scenarios Handled](#8-failure-scenarios-handled)
9. [Trade-offs](#9-trade-offs)
10. [Future Improvements](#10-future-improvements)
11. [Azure Deployment](#11-azure-deployment)

---

## 1. Project Overview

Task Scheduler is a backend service that accepts task submissions, schedules them for execution at a specified time, and runs them reliably through a pool of distributed workers. It is designed to answer a common distributed systems problem:

> *How do you run a background job exactly once, even when servers crash, restart, or compete with each other?*

The system was built in phases, each adding a production capability:

| Phase | Capability |
|-------|-----------|
| 1–2   | Task CRUD + MySQL persistence |
| 3     | Redis queue (producer/consumer) |
| 4     | Distributed locking (one task, one worker) |
| 5     | Retry with exponential backoff + dead-letter queue |
| 6     | Worker heartbeats + crash recovery |
| 7     | Redis leader election (only one scheduler polls DB) |
| Final | Docker Compose + Actuator + this README |

---

## 2. System Design

### Core flow

```
Client → POST /api/tasks
           ↓
       MySQL (task stored as PENDING)
           ↓
       SchedulerService (@Scheduled, leader only)
         - polls PENDING tasks due for execution
         - transitions to QUEUED
         - pushes taskId onto Redis List (RPUSH task:queue)
           ↓
       TaskWorkerService (@Scheduled, all instances)
         - pops taskId from Redis (LPOP task:queue)
         - acquires distributed lock (SET NX PX)
         - sets task to RUNNING, stamps lockedBy + lockedUntil
         - executes task
         - on success → SUCCESS, releases lock
         - on failure → RETRY (with backoff) or DEAD (DLQ)
```

### Scheduler – leader election

Only the elected leader scheduler polls MySQL and pushes to the queue. All other instances remain on standby. If the leader crashes, the Redis TTL expires and a standby wins the next election.

### Worker – heartbeat and crash recovery

Every worker sends a heartbeat to Redis every 10 seconds (TTL = 30 s). `TaskRecoveryService` runs every 30 seconds and resets any `RUNNING` task whose `lockedUntil` timestamp has passed — indicating the worker that held the lock has crashed or stalled.

### Retry and DLQ

Failed tasks are retried up to `maxRetries` times with exponential backoff [1, 5, 15 minutes]. After all retries are exhausted the task is marked `DEAD` and its ID is pushed to a Redis dead-letter queue (`task:dlq`).

---

## 3. Architecture Diagram

```
┌─────────────────────────────────────────────────────────────┐
│                        Docker Network                        │
│                                                             │
│  ┌──────────┐    HTTP     ┌──────────────────────────────┐  │
│  │          │◄───/api/───►│                              │  │
│  │  React   │             │    Spring Boot Backend       │  │
│  │  (Nginx) │◄─/actuator/─│    port 8080                 │  │
│  │  :3000   │             │                              │  │
│  └──────────┘             │  ┌──────────────────────┐   │  │
│                           │  │  SchedulerService    │   │  │
│                           │  │  (leader election)   │   │  │
│                           │  └──────────┬───────────┘   │  │
│                           │             │ RPUSH          │  │
│                           │  ┌──────────▼───────────┐   │  │
│                           │  │  TaskWorkerService   │   │  │
│                           │  │  (LPOP + dist. lock) │   │  │
│                           │  └──────────────────────┘   │  │
│                           └──────┬───────────┬──────────┘  │
│                                  │           │              │
│                         JPA/JDBC │           │ Lettuce      │
│                                  ▼           ▼              │
│                          ┌───────────┐ ┌──────────┐        │
│                          │  MySQL 8  │ │ Redis 7  │        │
│                          │   :3306   │ │  :6379   │        │
│                          └───────────┘ └──────────┘        │
└─────────────────────────────────────────────────────────────┘

Redis key space:
  task:queue          → List  — FIFO queue of taskIds awaiting execution
  task:lock:<id>      → String — distributed lock per task (NX PX)
  task:dlq            → List  — dead-letter queue (DEAD task IDs)
  scheduler:leader    → String — leader election key (TTL 30s)
  worker:heartbeat:<id> → String — JSON heartbeat per worker (TTL 30s)
```

---

## 4. Tech Stack

| Layer     | Technology                   | Purpose |
|-----------|------------------------------|---------|
| Backend   | Spring Boot 3.3, Java 21     | REST API, scheduling, task execution |
| ORM       | Spring Data JPA + Hibernate  | MySQL entity mapping and queries |
| Database  | MySQL 8.0                    | Durable task state |
| Cache / Queue | Redis 7 (Lettuce client) | Queue, locks, heartbeats, leader election |
| Frontend  | React 18 + Vite              | Dashboard, task management UI |
| Web server | Nginx (Alpine)              | Serves React build, proxies /api/* |
| Container | Docker + Docker Compose      | Full-stack local and prod deployment |
| Monitoring | Spring Boot Actuator        | Health checks, metrics endpoints |

---

## 5. Features

**Task lifecycle management**
- Create tasks with optional scheduled time and max retry count
- Cancel pending or queued tasks
- View full task history with status, timestamps, and error messages

**Reliable execution**
- Redis-backed FIFO queue decouples scheduling from execution
- Per-task distributed lock (Redis SET NX PX + Lua release) prevents duplicate execution across workers
- Exactly-once execution semantics within the lock TTL

**Fault tolerance**
- Exponential backoff retry: [1 min, 5 min, 15 min] intervals
- Dead-letter queue for exhausted tasks
- Worker crash recovery: stuck `RUNNING` tasks auto-reset to `PENDING`
- Leader crash recovery: Redis TTL expiry allows standby to take over

**Observability**
- Worker Monitor: live ONLINE/OFFLINE status for each worker instance
- System Metrics: aggregated stats (queue size, success rate, active workers, leader ID)
- Spring Boot Actuator: `/actuator/health`, `/actuator/info`, `/actuator/metrics`
- Failed Tasks page: filterable view of FAILED / RETRY / DEAD tasks with error messages

---

## 6. API Documentation

### Tasks

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api/tasks` | List all tasks |
| `POST` | `/api/tasks` | Create a new task |
| `GET` | `/api/tasks/:id` | Get task by ID |
| `DELETE` | `/api/tasks/:id` | Cancel a task |

**Create task request body:**
```json
{
  "name": "Send weekly report",
  "taskType": "EMAIL",
  "scheduledTime": "2026-06-24T09:00:00",
  "maxRetries": 3
}
```

**Task response:**
```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "name": "Send weekly report",
  "taskType": "EMAIL",
  "status": "PENDING",
  "retryCount": 0,
  "maxRetries": 3,
  "scheduledTime": "2026-06-24T09:00:00",
  "createdAt": "2026-06-23T10:00:00",
  "updatedAt": "2026-06-23T10:00:00",
  "errorMessage": null,
  "nextRetryTime": null,
  "lockedBy": null,
  "lockedUntil": null
}
```

**Task statuses:** `PENDING` → `QUEUED` → `RUNNING` → `SUCCESS` / `RETRY` / `FAILED` / `DEAD` / `CANCELLED`

### Workers

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api/workers` | List all workers with heartbeat data |

**Worker response:**
```json
[
  {
    "workerId": "a1b2c3d4-...",
    "lastSeen": "2026-06-23T10:05:00.123Z",
    "workerStatus": "BUSY",
    "currentTaskId": "550e8400-..."
  }
]
```

### Leader

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api/leader` | Current leader scheduler info |

**Leader response:**
```json
{
  "leaderId": "f8a3...",
  "schedulerId": "f8a3...",
  "isLeader": true,
  "leaderTtlSeconds": 24
}
```

### Actuator

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/actuator/health` | DB + Redis liveness |
| `GET` | `/actuator/info` | App name, version, description |
| `GET` | `/actuator/metrics` | List available metrics |
| `GET` | `/actuator/metrics/{name}` | Value for a specific metric |

**Health response example:**
```json
{
  "status": "UP",
  "components": {
    "db": { "status": "UP", "details": { "database": "MySQL" } },
    "redis": { "status": "UP" },
    "diskSpace": { "status": "UP" }
  }
}
```

---

## 7. How to Run Locally

### Prerequisites

- [Docker Desktop](https://www.docker.com/products/docker-desktop/) (includes Docker Compose)
- No Java or Node.js needed — everything runs inside containers

### Start the full stack

```bash
# Clone the repo
git clone <repo-url>
cd task-scheduler

# Build images and start all 4 services
docker compose up --build

# Or run in the background
docker compose up --build -d
```

First build takes 3–5 minutes (Maven downloads dependencies, npm installs packages). Subsequent builds are fast due to Docker layer caching.

### Access the app

| Service | URL |
|---------|-----|
| React UI | http://localhost:3000 |
| Backend API | http://localhost:8080/api/tasks |
| Health check | http://localhost:8080/actuator/health |
| App info | http://localhost:8080/actuator/info |
| Metrics | http://localhost:8080/actuator/metrics |

### Useful commands

```bash
# View logs for all services
docker compose logs -f

# View logs for a specific service
docker compose logs -f backend

# Stop all containers (data is preserved)
docker compose down

# Stop and delete all data volumes (fresh start)
docker compose down -v

# Rebuild only the backend after a code change
docker compose up --build backend

# Connect to MySQL inside the container
docker exec -it task-scheduler-mysql mysql -uroot -proot task_scheduler

# Connect to Redis CLI
docker exec -it task-scheduler-redis redis-cli
```

### Run without Docker (development mode)

**Backend:**
```bash
# Requires Java 21 + Maven, and local MySQL/Redis
./mvnw spring-boot:run
# or
mvn spring-boot:run
```

**Frontend:**
```bash
cd frontend
npm install
npm run dev
# Vite dev server starts at http://localhost:5173
# Proxies /api/* to localhost:8080 (configured in vite.config.js)
```

---

## 8. Failure Scenarios Handled

### 1. Worker crash during task execution

**Scenario:** A worker picks up a task, sets it to `RUNNING`, acquires the distributed lock — then the JVM crashes (OOM, container killed, network partition).

**Impact without handling:** The task stays `RUNNING` forever. No other worker picks it up because the lock appears held. Manual intervention required.

**How it's handled:**
- When a worker starts a task it stamps `lockedUntil = now + 5 minutes` on the task row.
- `TaskRecoveryService` runs every 30 seconds and queries for `RUNNING` tasks where `lockedUntil < now`.
- Those tasks are reset to `PENDING` with `lockedBy` and `lockedUntil` cleared.
- The scheduler picks them up on the next poll cycle.

### 2. Duplicate task execution with multiple scheduler instances

**Scenario:** Two instances of the Spring Boot app run simultaneously (e.g., rolling deployment). Both poll MySQL, find the same due task, and push it to the queue twice. The task executes twice.

**Impact without handling:** Duplicate emails sent, duplicate payments processed, double billing.

**How it's handled:**
- Leader election via Redis: `SET scheduler:leader <id> NX PX 30000`.
- Only the instance that holds the key runs `pollAndQueueDueTasks()`. All others return immediately.
- TTL is 30 s, renewed every 10 s. If the leader crashes, the key expires and a standby wins.

### 3. Transient task failure (network error, timeout)

**Scenario:** A task fails due to a temporary downstream error (e.g., external API timeout).

**Impact without handling:** Task is marked `FAILED` permanently after one attempt.

**How it's handled:**
- On failure, if `retryCount < maxRetries`, status is set to `RETRY` and `nextRetryTime` is calculated using exponential backoff: 1 min → 5 min → 15 min.
- The scheduler picks up `RETRY` tasks when `nextRetryTime ≤ now`.
- After all retries are exhausted, status is set to `DEAD` and the task ID is pushed to the Redis dead-letter queue (`task:dlq`).

### 4. Duplicate execution by two workers for the same task

**Scenario:** Due to a race condition, two workers pop the same task ID from the queue (e.g., network redelivery) and both try to execute it.

**How it's handled:**
- Distributed lock: `SET task:lock:<id> <workerId> NX PX 300000`.
- `NX` (set if Not eXists) is atomic — only one worker wins the lock.
- The losing worker's lock acquisition returns `false` and it skips execution immediately.
- The Lua script on lock release checks `current == workerId` before deleting, preventing a worker from releasing another worker's lock.

### 5. Redis outage

**Scenario:** Redis becomes unavailable.

**Impact:** The queue stops; no new tasks are dispatched. Lock acquisitions fail, so running tasks are not extended. Heartbeats stop, so workers appear offline. Leader key expires, so leadership is contested.

**How it's handled (partial):** The system is designed to fail closed — no task is lost (MySQL is the source of truth). When Redis recovers, the scheduler resumes polling, workers resume heartbeating, and leader election runs again. Tasks stuck in `QUEUED` or `RUNNING` during the outage are recovered by `TaskRecoveryService`.

---

## 9. Trade-offs

### Redis as queue vs. dedicated message broker (Kafka, RabbitMQ)

**Chose Redis because:**
- Zero additional infrastructure — Redis already handles locking and heartbeats.
- `RPUSH`/`LPOP` on a Redis List is a simple, reliable FIFO queue.
- Good enough for moderate task volume (thousands/second).

**What you give up:**
- No consumer groups or competing-consumers protocol — multiple workers must coordinate via the distributed lock.
- Redis persistence (AOF/RDB) is weaker than Kafka's replication — a crash between `LPOP` and lock acquisition could lose the task ID from the queue. (Mitigated: the task is still in MySQL as `QUEUED` and can be recovered.)
- No built-in dead-letter routing, message TTL, or retry policies at the broker level.

### MySQL as task store vs. in-memory

**Chose MySQL because:**
- Tasks survive restarts — no data loss.
- Arbitrary queries (by status, scheduled time, retry time) are easy with JPA.
- `lockedBy`/`lockedUntil` columns enable crash recovery without external state.

**What you give up:**
- Schema migrations require care (`ddl-auto: update` is used for development; production should use Flyway/Liquibase).
- Write throughput is lower than Redis or in-memory stores — acceptable for a task scheduler (not a hot path).

### `ddl-auto: update` vs. Flyway/Liquibase

`update` is used for simplicity — Hibernate adds new columns automatically on startup. In production, schema migrations should be handled by Flyway or Liquibase to give full control over the SQL that runs in each environment.

### Leader election TTL (30 s)

A 30-second TTL means a crashed leader can leave a 30-second window where no scheduler polls MySQL. Tasks will execute late by up to 30 seconds. A shorter TTL reduces this window but increases Redis load and the risk of false leader expiry on a slow network.

### Worker `lockedUntil` threshold (5 minutes)

A task is considered stuck if it's been `RUNNING` for more than 5 minutes. This must be longer than the longest legitimate task. If a valid task takes 6 minutes, recovery will incorrectly reset it mid-execution. This value should be tuned per task type in a real system.

---

## 10. Future Improvements

### Priority queue

Replace the Redis List with a Redis Sorted Set (`ZADD`/`ZPOPMIN`) to support task priority. High-priority tasks are scored lower and processed first.

### Task result storage

Store execution results and output payloads in a dedicated table. Useful for tasks that produce data (reports, exports) that callers need to retrieve.

### Webhook / callback notifications

Notify callers via HTTP webhook when a task completes or fails, instead of requiring polling of `/api/tasks/:id`.

### Per-task-type worker queues

Partition the queue by task type (e.g., `task:queue:EMAIL`, `task:queue:REPORT`). Assign specialized worker pools to each queue to prevent slow tasks from blocking fast ones.

### Flyway database migrations

Replace `ddl-auto: update` with Flyway for production-safe, version-controlled schema migrations.

### Metrics and alerting

Expose custom metrics (queue depth, DLQ size, retry rate) via Micrometer → Prometheus. Set alerts when DLQ depth exceeds a threshold.

### Authentication

Add Spring Security + JWT to protect task creation and cancellation endpoints.

### Kubernetes deployment

Add Helm chart with HorizontalPodAutoscaler for the backend. Multiple replicas automatically participate in leader election and worker pools — no configuration changes needed.

### Rate limiting

Add per-client rate limiting on task creation to prevent queue flooding.

### UI improvements

- Task dependency graph (task B runs after task A succeeds)
- Bulk operations (cancel all PENDING tasks)
- CSV export of task history

---

## 11. Azure Deployment

The system has been deployed end-to-end on Microsoft Azure (August 2026) and
verified live: task submission → Redis queue → worker execution → status
polling, plus the retry/dead-letter path, worker heartbeats, and leader
election — all against the cloud-hosted instance.

### Deployed architecture

```
                  ┌─────────────────────────────────────────────────┐
                  │            Azure (rg-task-scheduler)             │
                  │                                                 │
                  │  ┌─ Container Apps environment (eastus) ──────┐ │
                  │  │  ┌─ Container App: 1 replica ────────────┐ │ │
Internet ─HTTPS─► │  │  │  ┌──────────────┐   ┌─────────────┐   │ │ │
 (managed ingress │  │  │  │ Spring Boot  │──►│   Redis     │   │ │ │
  + auto TLS)     │  │  │  │ 0.5vCPU/1Gi  │   │  7-alpine   │   │ │ │
                  │  │  │  └──────┬───────┘   │ (sidecar)   │   │ │ │
                  │  │  │         │ localhost:6379 ─────────┘   │ │ │
                  │  │  └─────────┼─────────────────────────────┘ │ │
                  │  └────────────┼───────────────────────────────┘ │
                  │      JDBC+TLS │              telemetry           │
                  │               ▼                  ▼               │
                  │  Azure Database for MySQL   Application Insights │
                  │  Flexible Server B1ms       + Log Analytics      │
                  │  (westus2, free tier)                            │
                  │                                                 │
                  │  Azure Container Registry (Basic) — image store  │
                  └─────────────────────────────────────────────────┘
```

| Concern | Azure service | Notes |
|---|---|---|
| Compute | **Azure Container Apps** | Multi-container app: Spring Boot + Redis sidecar; `minReplicas: 1` because the `@Scheduled` loops must stay alive (scale-to-zero would stop task processing) |
| Task state | **Azure Database for MySQL — Flexible Server** (B1ms) | Managed MySQL, TLS enforced (`sslMode=REQUIRED`); 12-month free tier |
| Queue / locks / heartbeats / election | **Self-hosted Redis** (`redis:7-alpine` sidecar) | ⚠️ Deliberately NOT Azure Cache for Redis (no free tier). Reached at `localhost:6379` inside the replica, never exposed externally |
| Telemetry | **Application Insights** (Java agent, `-javaagent`) | Auto-instruments HTTP/JDBC/Redis calls with zero code changes |
| Image registry | **Azure Container Registry** (Basic) | Image cross-built locally for `linux/amd64` (ACR Tasks is disabled on free subscriptions) |

### Being upfront about the Redis choice

Redis here is **self-hosted on Azure infrastructure, not the managed Azure
Cache for Redis service** — chosen because the managed service has no free
tier. This is safe *for this particular system* because MySQL is the source
of truth and Redis holds only disposable coordination state: if the replica
restarts and Redis state is lost, `TaskRecoveryService` re-queues everything
from MySQL. The limitation: each replica has its own Redis, so cross-replica
leader election/locking would require moving Redis to a shared internal
Container App (a config change — the env vars already support host/port/
password/TLS) or the managed service.

### Deployment automation & docs

- [`deploy/azure-deploy.sh`](deploy/azure-deploy.sh) — full provisioning via
  Azure CLI (idempotent; secrets stored as Container Apps secrets, referenced
  via `secretref:`, never hardcoded)
- [`deploy/azure-teardown.sh`](deploy/azure-teardown.sh) — deletes the whole
  resource group so nothing keeps billing
- [`deploy/AZURE.md`](deploy/AZURE.md) — full architecture rationale, free-tier
  cost math, and the verification runbook

### Live verification results (captured before teardown)

```
GET  /actuator/health          → {"status":"UP"} with db: UP (MySQL), redis: UP (7.4.10)
POST /api/tasks                → 201 Created, status PENDING
GET  /api/tasks/{id}           → PENDING → SUCCESS in ~10 s
GET  /api/workers              → 1 live worker heartbeat (IDLE/BUSY)
GET  /api/leader               → isLeader: true, leaderTtlSeconds: 24
POST /api/tasks (type FAIL)    → RETRY path → DEAD + dead-letter queue
```

The deployment is **torn down after verification** to stay within Azure's
free tiers (the demo endpoint is therefore not permanently live). It can be
fully re-created in ~20 minutes with a single `./deploy/azure-deploy.sh`.
