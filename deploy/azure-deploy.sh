#!/usr/bin/env bash
#
# ─── Azure deployment for the Distributed Task Scheduler (near-$0 edition) ───
#
# Provisions, in order:
#   1. Resource group                      (rg-task-scheduler)
#   2. Log Analytics workspace             (5 GB/month ingestion free)
#   3. Application Insights                (workspace-based; same free grant)
#   4. Azure Container Registry, Basic     (~$0.17/day, prorated — the only
#                                           strictly non-free item; builds the
#                                           image in the cloud via `az acr build`)
#   5. Azure Database for MySQL Flexible   (Burstable B1ms — FREE for 12 months
#                                           on new accounts: 750 h/mo + 32 GB)
#   6. Container Apps environment + app    (Spring Boot + Redis SIDECAR in one
#                                           multi-container app — within the
#                                           monthly free grant of 180k vCPU-s /
#                                           360k GiB-s ≈ 66 always-on hours for
#                                           this pod size)
#
# NO Azure Cache for Redis — it has no free tier. Redis runs as a self-hosted
# redis:7-alpine sidecar container in the same Container App replica:
#   - The app reaches it at localhost:6379 (containers in one replica share a
#     network namespace) — no TLS, no password, never exposed to the internet.
#   - Redis state (queue/locks/heartbeats) is ephemeral; that is safe BY DESIGN:
#     MySQL is the source of truth and TaskRecoveryService re-queues anything
#     lost if the replica restarts.
#
# Secrets (MySQL password, App Insights connection string, ACR password) are
# Container Apps SECRETS referenced via secretRef — never hardcoded.
#
# Generated values persist in deploy/azure.env (gitignored); re-runs reuse them.
#
# Cost model (verify against current pricing):
#   MySQL B1ms……… $0 (12-month free tier; ~$13/mo otherwise)
#   Container Apps… $0 within the 180k vCPU-s monthly grant (~66 h always-on
#                   at 0.75 vCPU/1.5 GiB), ~$0.05/h after
#   ACR Basic……… ~$0.17/day
#   App Insights…… $0 under 5 GB/mo
#   → deploy + verify + screenshot + SAME-DAY TEARDOWN ≈ a few cents at most.
#   Tear down: ./azure-teardown.sh   (or: az group delete -n rg-task-scheduler)
#
set -euo pipefail
cd "$(dirname "$0")"

# ─── Configuration ───────────────────────────────────────────────────────────
LOCATION="${LOCATION:-eastus}"
# MySQL lives in its own region: free/new subscriptions are often not allowed
# to provision MySQL Flexible Server in popular regions (eastus rejects with
# ProvisionNotSupportedForRegion — surfaced as InternalServerError from the
# capabilities endpoint). westus2 accepted this subscription. Cross-region
# app↔DB adds ~50ms latency — irrelevant for a background task scheduler.
MYSQL_LOCATION="${MYSQL_LOCATION:-westus2}"
RG="rg-task-scheduler"
LOG_WORKSPACE="log-task-scheduler"
APPI_NAME="appi-task-scheduler"
CAE_NAME="cae-task-scheduler"
APP_NAME="ca-task-scheduler"
MYSQL_ADMIN_USER="taskadmin"
IMAGE_TAG="${IMAGE_TAG:-v1}"

# ─── Persisted generated values (unique names + secrets) ─────────────────────
ENV_FILE="azure.env"
if [[ -f "$ENV_FILE" ]]; then
  # shellcheck disable=SC1090
  source "$ENV_FILE"
  echo "Reusing existing names/secrets from $ENV_FILE (suffix: $SUFFIX)"
else
  SUFFIX="$(openssl rand -hex 3)"                       # keeps global names unique
  MYSQL_PASSWORD="Ts1!$(openssl rand -hex 12)"          # meets MySQL complexity rules
  {
    echo "SUFFIX=$SUFFIX"
    echo "MYSQL_PASSWORD=$MYSQL_PASSWORD"
  } > "$ENV_FILE"
  chmod 600 "$ENV_FILE"
  echo "Generated new deployment identity (suffix: $SUFFIX) → $ENV_FILE"
fi
ACR_NAME="acrtaskscheduler${SUFFIX}"                    # alphanumeric, globally unique
# azure.env may override MYSQL_NAME: a failed create can leave a phantom ARM
# name registration pinned to the wrong region (409 InvalidResourceLocation),
# in which case the fix is a fresh name.
MYSQL_NAME="${MYSQL_NAME:-mysql-task-scheduler-${SUFFIX}}"

# ─── Step 0: CLI prerequisites ───────────────────────────────────────────────
echo "==> [0/6] CLI setup (extensions auto-install, resource providers)"
az config set extension.use_dynamic_install=yes_without_prompt --only-show-errors
for ns in Microsoft.App Microsoft.OperationalInsights \
          Microsoft.DBforMySQL Microsoft.ContainerRegistry microsoft.insights; do
  az provider register --namespace "$ns" --only-show-errors
done

# ─── Step 1: Resource group ──────────────────────────────────────────────────
echo "==> [1/6] Resource group $RG in $LOCATION"
az group create --name "$RG" --location "$LOCATION" --only-show-errors -o none

# ─── Step 2: Log Analytics + Application Insights ────────────────────────────
echo "==> [2/6] Log Analytics workspace + Application Insights"
az monitor log-analytics workspace create -g "$RG" -n "$LOG_WORKSPACE" -l "$LOCATION" \
  --only-show-errors -o none
LOG_ID=$(az monitor log-analytics workspace show -g "$RG" -n "$LOG_WORKSPACE" --query id -o tsv)
LOG_CUSTOMER_ID=$(az monitor log-analytics workspace show -g "$RG" -n "$LOG_WORKSPACE" --query customerId -o tsv)
LOG_KEY=$(az monitor log-analytics workspace get-shared-keys -g "$RG" -n "$LOG_WORKSPACE" --query primarySharedKey -o tsv)

az monitor app-insights component create --app "$APPI_NAME" -g "$RG" -l "$LOCATION" \
  --workspace "$LOG_ID" --application-type web --only-show-errors -o none
APPI_CONN=$(az monitor app-insights component show --app "$APPI_NAME" -g "$RG" \
  --query connectionString -o tsv)

# ─── Step 3: Container Registry + image build ────────────────────────────────
# Preferred: `az acr build` (builds on Azure's builders — no local Docker).
# HOWEVER: Azure free/new subscriptions often have ACR Tasks disabled
# (error "TasksOperationsNotAllowed") as an anti-abuse measure. Fallback:
# build locally with Docker buildx targeting linux/amd64 (Container Apps only
# runs amd64 — on Apple Silicon this cross-builds under emulation) and push.
echo "==> [3/6] Azure Container Registry $ACR_NAME + image build (task-scheduler:$IMAGE_TAG)"
az acr create -g "$RG" -n "$ACR_NAME" --sku Basic --admin-enabled true \
  --only-show-errors -o none
ACR_SERVER=$(az acr show -n "$ACR_NAME" -g "$RG" --query loginServer -o tsv)
ACR_USER=$(az acr credential show -n "$ACR_NAME" --query username -o tsv)
ACR_PASS=$(az acr credential show -n "$ACR_NAME" --query "passwords[0].value" -o tsv)

if az acr repository show -n "$ACR_NAME" --image "task-scheduler:$IMAGE_TAG" \
     --only-show-errors -o none 2>/dev/null; then
  echo "    image task-scheduler:$IMAGE_TAG already in registry — skipping build"
elif az acr build --registry "$ACR_NAME" --image "task-scheduler:$IMAGE_TAG" ..; then
  echo "    image built via ACR Tasks"
else
  echo "    ACR Tasks unavailable on this subscription — building locally (linux/amd64)"
  docker info >/dev/null 2>&1 || { echo "Docker daemon not running — start Docker Desktop and re-run"; exit 1; }
  echo "$ACR_PASS" | docker login "$ACR_SERVER" --username "$ACR_USER" --password-stdin
  docker buildx build --platform linux/amd64 \
    -t "$ACR_SERVER/task-scheduler:$IMAGE_TAG" --push ..
fi

# ─── Step 4: MySQL Flexible Server (12-month free tier eligible) ─────────────
# Burstable B1ms + 32 GB matches exactly what the Azure free account waives
# (750 h/month for 12 months). --public-access 0.0.0.0 adds the "Allow Azure
# services" firewall rule: the Container App connects, the internet cannot.
# Flexible Server enforces TLS by default → JDBC URL uses sslMode=REQUIRED.
echo "==> [4/6] Azure Database for MySQL Flexible Server $MYSQL_NAME (B1ms)"
SUB_ID=$(az account show --query id -o tsv)
MYSQL_ARM="https://management.azure.com/subscriptions/${SUB_ID}/resourceGroups/${RG}/providers/Microsoft.DBforMySQL/flexibleServers/${MYSQL_NAME}"
if ! az mysql flexible-server show -n "$MYSQL_NAME" -g "$RG" --only-show-errors -o none 2>/dev/null; then
  if ! az mysql flexible-server create -n "$MYSQL_NAME" -g "$RG" -l "$MYSQL_LOCATION" \
      --admin-user "$MYSQL_ADMIN_USER" --admin-password "$MYSQL_PASSWORD" \
      --sku-name Standard_B1ms --tier Burstable --storage-size 32 \
      --version 8.0.21 --public-access 0.0.0.0 \
      --backup-retention 7 --yes --only-show-errors -o none; then
    # Some subscriptions get InternalServerError from the provider's
    # "capabilities" endpoint, which the CLI calls as a pre-check before
    # create. Fallback: raw ARM PUT with a fully-specified body — it never
    # touches the capabilities endpoint.
    echo "    CLI create failed — falling back to raw ARM REST PUT"
    BODY=$(mktemp -t mysql-XXXXXX).json
    cat > "$BODY" <<JSON
{
  "location": "${MYSQL_LOCATION}",
  "sku": {"name": "Standard_B1ms", "tier": "Burstable"},
  "properties": {
    "administratorLogin": "${MYSQL_ADMIN_USER}",
    "administratorLoginPassword": "${MYSQL_PASSWORD}",
    "version": "8.0.21",
    "storage": {"storageSizeGB": 32, "autoGrow": "Disabled"},
    "backup": {"backupRetentionDays": 7, "geoRedundantBackup": "Disabled"},
    "network": {"publicNetworkAccess": "Enabled"},
    "highAvailability": {"mode": "Disabled"},
    "createMode": "Default"
  }
}
JSON
    az rest --method put --url "${MYSQL_ARM}?api-version=2023-12-30" --body @"$BODY" -o none
    rm -f "$BODY"
    echo "    waiting for server state=Ready (5-10 min)..."
    for _ in $(seq 1 40); do
      STATE=$(az rest --method get --url "${MYSQL_ARM}?api-version=2023-12-30" --query properties.state -o tsv 2>/dev/null || true)
      [[ "$STATE" == "Ready" ]] && break
      sleep 30
    done
    [[ "$STATE" == "Ready" ]] || { echo "MySQL server did not reach Ready"; exit 1; }
    # Firewall rule the CLI's --public-access 0.0.0.0 would have created:
    # 0.0.0.0-0.0.0.0 = "allow connections from Azure services" only.
    az rest --method put \
      --url "${MYSQL_ARM}/firewallRules/AllowAllAzureServices?api-version=2023-12-30" \
      --body '{"properties":{"startIpAddress":"0.0.0.0","endIpAddress":"0.0.0.0"}}' -o none
  fi
fi
# Database create via REST (same capabilities-endpoint avoidance)
az rest --method put \
  --url "${MYSQL_ARM}/databases/task_scheduler?api-version=2023-12-30" \
  --body '{"properties":{"charset":"utf8mb4","collation":"utf8mb4_general_ci"}}' -o none
MYSQL_FQDN=$(az rest --method get --url "${MYSQL_ARM}?api-version=2023-12-30" \
  --query properties.fullyQualifiedDomainName -o tsv)

# ─── Step 5: Container Apps environment ──────────────────────────────────────
echo "==> [5/6] Container Apps environment $CAE_NAME"
az containerapp env create -g "$RG" -n "$CAE_NAME" -l "$LOCATION" \
  --logs-workspace-id "$LOG_CUSTOMER_ID" --logs-workspace-key "$LOG_KEY" \
  --only-show-errors -o none
CAE_ID=$(az containerapp env show -g "$RG" -n "$CAE_NAME" --query id -o tsv)

# ─── Step 6: Multi-container app (Spring Boot + Redis sidecar) ───────────────
# Both containers run in the SAME replica and share its network namespace, so
# the app reaches Redis at localhost:6379.
#
# Two-step create: `az containerapp create --yaml` (the documented way to make
# a multi-container app in one call) was rejected by the API with an opaque
# validation error in this CLI/extension version, so instead:
#   1. create the app with the main container via plain flags, then
#   2. `az containerapp update --container-name redis --image ...` — update
#      ADDS a container when the name doesn't exist yet. Same end state.
#
# min/max replicas = 1 is deliberate, for two reasons:
#   1. Cost — one always-on replica stays inside the free grant for ~66 h/mo.
#   2. Correctness — each replica has its OWN Redis sidecar, so cross-replica
#      coordination (leader election, distributed locks) only makes sense at 1
#      replica. To scale out, move Redis to its own internal Container App
#      (TCP ingress on 6379) that all replicas share.
JDBC_URL="jdbc:mysql://${MYSQL_FQDN}:3306/task_scheduler?sslMode=REQUIRED&serverTimezone=UTC"
echo "==> [6/6] Container App $APP_NAME (Spring Boot + Redis sidecar)"
az containerapp create -g "$RG" -n "$APP_NAME" \
  --environment "$CAE_NAME" \
  --image "$ACR_SERVER/task-scheduler:$IMAGE_TAG" \
  --container-name task-scheduler \
  --registry-server "$ACR_SERVER" \
  --registry-username "$ACR_USER" \
  --registry-password "$ACR_PASS" \
  --target-port 8080 --ingress external \
  --cpu 0.5 --memory 1.0Gi \
  --min-replicas 1 --max-replicas 1 \
  --secrets mysql-password="$MYSQL_PASSWORD" appinsights-conn="$APPI_CONN" \
  --env-vars \
    "SPRING_DATASOURCE_URL=$JDBC_URL" \
    "SPRING_DATASOURCE_USERNAME=$MYSQL_ADMIN_USER" \
    "SPRING_DATASOURCE_PASSWORD=secretref:mysql-password" \
    "SPRING_DATA_REDIS_HOST=localhost" \
    "SPRING_DATA_REDIS_PORT=6379" \
    "SPRING_DATA_REDIS_SSL_ENABLED=false" \
    "APPLICATIONINSIGHTS_CONNECTION_STRING=secretref:appinsights-conn" \
  --only-show-errors -o none

az containerapp update -g "$RG" -n "$APP_NAME" \
  --container-name redis \
  --image redis:7-alpine \
  --cpu 0.25 --memory 0.5Gi \
  --only-show-errors -o none

FQDN=$(az containerapp show -g "$RG" -n "$APP_NAME" --query properties.configuration.ingress.fqdn -o tsv)
echo ""
echo "──────────────────────────────────────────────────────────────"
echo "  DEPLOYED:  https://$FQDN"
echo "  Health:    https://$FQDN/actuator/health"
echo "  API:       https://$FQDN/api/tasks"
echo ""
echo "  REMEMBER:  ./azure-teardown.sh when you're done verifying —"
echo "             that is what keeps this at ~\$0."
echo "──────────────────────────────────────────────────────────────"
grep -q '^APP_FQDN=' "$ENV_FILE" 2>/dev/null || echo "APP_FQDN=$FQDN" >> "$ENV_FILE"
