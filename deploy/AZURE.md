# Azure Deployment — Architecture & Rationale (near-$0 free-tier edition)

This document explains every Azure service used, why it was chosen over the
alternatives, and how the deployment stays effectively free. Each section is a
"why did you choose X?" interview answer — including the honest framing of the
self-hosted Redis decision.

## Architecture

```
                     ┌─────────────────────────────────────────────────┐
                     │            Azure (rg-task-scheduler)             │
                     │                                                 │
                     │  ┌─ Container Apps environment ───────────────┐ │
                     │  │  ┌─ Container App (1 replica) ───────────┐ │ │
 Internet ──HTTPS──► │  │  │  ┌───────────────┐  ┌──────────────┐  │ │ │
   (managed ingress, │  │  │  │  Spring Boot  │  │    Redis     │  │ │ │
    auto TLS cert)   │  │  │  │  0.5 vCPU/1Gi │─►│  7-alpine    │  │ │ │
                     │  │  │  │               │  │ 0.25vCPU/.5Gi│  │ │ │
                     │  │  │  └──────┬────────┘  └──────────────┘  │ │ │
                     │  │  │         │   localhost:6379 (sidecar)  │ │ │
                     │  │  └─────────┼─────────────────────────────┘ │ │
                     │  └────────────┼───────────────────────────────┘ │
                     │        JDBC + TLS         telemetry             │
                     │               ▼                ▼                │
                     │  Azure Database for MySQL   Application Insights│
                     │  Flexible Server (B1ms,     └► Log Analytics    │
                     │  12-month free tier)           workspace        │
                     │                                                 │
                     │  Azure Container Registry (Basic) — image store │
                     └─────────────────────────────────────────────────┘
```

Application code is unchanged; the deployment is pure configuration:
env vars point Redis at `localhost:6379` (the sidecar) and MySQL at the
managed server, and the Dockerfile attaches the Application Insights agent.

## Service choices, and why

### Azure Container Apps — instead of AKS, App Service, or a VM

- **vs AKS**: Container Apps *is* managed Kubernetes underneath (plus KEDA and
  Envoy), without operating a cluster. For one service, AKS is pure overhead.
- **vs App Service**: first-class container semantics, revisions, scale rules,
  and a real free grant (180,000 vCPU-seconds + 360,000 GiB-seconds/month).
- **vs a VM**: no OS to patch; HTTPS ingress with a managed certificate and
  public FQDN out of the box.
- **Key decision — `minReplicas: 1`**: the app runs `@Scheduled` background
  loops (scheduler poll, worker, heartbeats, recovery). Scale-to-zero would
  silently stop task processing between HTTP requests, so one replica stays
  pinned. That is a deliberate trade: always-on burns through the free grant
  in ~66 hours/month at this pod size — fine for a deploy → verify → teardown
  cycle, which is the plan.

### Self-hosted Redis sidecar — instead of Azure Cache for Redis

**Be upfront about this in interviews: Redis here is a self-hosted
`redis:7-alpine` container on Azure infrastructure, not the managed Azure
Cache for Redis service.** The reasoning is the strong part of the story:

- **Cost**: Azure Cache for Redis has no free tier (Basic C0 ≈ $16/mo). A
  sidecar container rides the Container Apps free grant instead.
- **Why a sidecar is safe *for this app***: the scheduler was designed so that
  MySQL is the single source of truth and Redis is disposable coordination
  state (queue of IDs, locks, heartbeats, leader key). If the replica restarts
  and Redis state evaporates, `TaskRecoveryService` resets orphaned RUNNING
  tasks and the scheduler re-queues QUEUED ones from MySQL. Losing Redis loses
  no tasks — that design decision is exactly what makes the free-tier
  deployment viable.
- **How the sidecar works**: both containers run in the same Container App
  replica and share a network namespace, so the app connects to
  `localhost:6379` — no TLS, no password, and Redis is never reachable from
  outside the replica (it has no ingress at all).
- **Known limitation (say this before they ask)**: each replica gets its *own*
  Redis, so cross-replica coordination — the distributed locks and leader
  election — only exercises within a single replica. Scaling to N replicas
  correctly requires shared Redis: either a separate *internal-only* Container
  App running Redis (TCP ingress on 6379, reachable via the environment's
  internal DNS) or the managed service. The app config already supports that
  switch (`SPRING_DATA_REDIS_HOST/PORT/PASSWORD/SSL_ENABLED` env vars) — it's
  a config change, not a code change.
- **What the managed service would buy**: replication and SLA (Standard+),
  data persistence, private endpoints, key rotation, and zone redundancy.

### Azure Database for MySQL — Flexible Server, Burstable B1ms

- **Why managed MySQL**: the task store is the system's source of truth —
  automated backups (7-day retention), enforced TLS, patching, point-in-time
  restore. This is the one stateful piece worth a managed service.
- **Free tier**: Azure free accounts get 750 h/month of B1ms + 32 GB storage
  free for 12 months — precisely the SKU provisioned here, so it runs at $0.
- **Networking**: public endpoint restricted by the "Allow Azure services"
  firewall rule (the 0.0.0.0 rule) — the Container App connects; the internet
  can reach the port but not authenticate. Production upgrade: VNet
  integration + Private Endpoint, removing the public endpoint entirely.
- **Config change**: JDBC URL uses `sslMode=REQUIRED` because Flexible Server
  enforces `require_secure_transport=ON` by default.

### Azure Container Registry — Basic, with `az acr build`

- Container Apps needs a registry to pull from; ACR Basic is ~$5/mo prorated
  (~$0.17/day — the only strictly non-free line item, ≈ pennies for a
  same-day teardown).
- **`az acr build` builds the image in Azure**: no local Docker daemon, and
  the output is always `linux/amd64` — avoiding the ARM-image-from-Apple-
  Silicon trap.
- Registry auth uses the ACR admin account for simplicity; production upgrade
  is a managed identity with the `AcrPull` role.

### Application Insights — via the Java agent, not an SDK

- The agent (`-javaagent` in the Dockerfile) instruments the JVM at startup:
  HTTP requests, JDBC queries, and Lettuce/Redis commands become telemetry,
  plus JVM metrics and logs — **zero code changes**. It activates only when
  `APPLICATIONINSIGHTS_CONNECTION_STRING` is set, so local runs are untouched.
- **Free tier**: workspace-based ingestion is free up to 5 GB/month — this
  demo produces megabytes.
- Portal views worth screenshotting for the resume/demo: **Application map**
  (app → MySQL and app → Redis dependencies), **Performance** (p50/p95 per
  endpoint), **Live metrics**, **Failures**.

## Secrets handling

- MySQL password, App Insights connection string, and the ACR pull password
  are **Container Apps secrets**, referenced from env vars via `secretRef` —
  not in the image, the repo, or plain-text env lists. The YAML that carries
  them at deploy time is a temp file deleted immediately after `create`.
- The Redis sidecar deliberately has no password: it is reachable only from
  inside its own replica's network namespace (localhost).
- Locally, generated values live in `deploy/azure.env` — gitignored, mode 600.
- Production upgrade: Azure Key Vault + managed identity
  (`keyvaultref:` secrets), for central rotation and access audit.

## Cost math (the "$0 story", verify against current pricing)

| Resource | SKU | Cost |
|---|---|---|
| MySQL Flexible Server | B1ms, 32 GB | $0 — 12-month free tier (750 h/mo) |
| Container Apps | 0.75 vCPU / 1.5 GiB total, 1 replica | $0 within free grant (~66 h/mo always-on), then ~$0.05/h |
| Container Registry | Basic | ~$0.17/day |
| App Insights / Log Analytics | pay-per-GB | $0 under 5 GB/mo |

The plan that keeps it ~$0: **deploy → verify end-to-end → capture
screenshots/demo recording → tear down the same day.**

```bash
./azure-teardown.sh                      # interactive, lists resources first
# or directly:
az group delete --name rg-task-scheduler --yes
az group exists --name rg-task-scheduler   # → false when fully gone
```

Re-deploying later is one command (`./azure-deploy.sh`) — `deploy/azure.env`
preserves the same resource names and passwords.

## End-to-end verification (what "it works" means)

```bash
FQDN=<from deploy output or deploy/azure.env>

# 1. Liveness — proves the container runs AND both dependencies connect
curl -s https://$FQDN/actuator/health | jq
#    → {"status":"UP", components: db UP, redis UP}

# 2. Submit a job (REST → MySQL)
curl -s -X POST https://$FQDN/api/tasks \
  -H 'Content-Type: application/json' \
  -d '{"taskName":"azure-smoke-test","taskType":"DEMO","maxRetries":3}' | jq
#    → 201, status PENDING

# 3. Poll status (scheduler → Redis queue → worker → SUCCESS)
curl -s https://$FQDN/api/tasks/<id> | jq .status
#    PENDING → QUEUED → RUNNING → SUCCESS within ~15s

# 4. Distributed-systems features, live
curl -s https://$FQDN/api/workers | jq     # worker heartbeat entries
curl -s https://$FQDN/api/leader  | jq     # leader election state

# 5. Retry/DLQ path — a task of type FAIL always fails, retries with backoff,
#    then lands in the dead-letter queue
curl -s -X POST https://$FQDN/api/tasks \
  -H 'Content-Type: application/json' \
  -d '{"taskName":"dlq-demo","taskType":"FAIL","maxRetries":2}' | jq
```
