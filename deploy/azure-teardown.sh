#!/usr/bin/env bash
#
# ─── Complete teardown ────────────────────────────────────────────────────────
#
# Deletes the entire resource group — Container App + environment, Redis
# sidecar, MySQL Flexible Server, ACR (and the image in it), App Insights,
# and the Log Analytics workspace. After this, NOTHING keeps running or
# billing. The deployment can be fully re-created at any time by re-running
# ./azure-deploy.sh (deploy/azure.env keeps the same names and passwords).
#
# Verify afterwards with:  az group exists --name rg-task-scheduler   → false
#
set -euo pipefail
RG="rg-task-scheduler"

if ! az group exists --name "$RG" | grep -q true; then
  echo "Resource group $RG does not exist — nothing to tear down."
  exit 0
fi

echo "About to DELETE resource group '$RG' and everything in it:"
az resource list -g "$RG" --query "[].{name:name, type:type}" -o table
echo ""
read -r -p "Type the resource group name to confirm deletion: " CONFIRM
if [[ "$CONFIRM" != "$RG" ]]; then
  echo "Confirmation did not match — aborting."
  exit 1
fi

az group delete --name "$RG" --yes
echo "Teardown complete. Verify with: az group exists --name $RG"
