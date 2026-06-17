#!/usr/bin/env bash
# =============================================================================
# Creates the vms-secrets and vms-uploader-secrets Kubernetes Secrets from
# a local .env.local file. Run this once per environment, then manage the
# secret lifecycle out-of-band (Sealed Secrets / Vault / ESO in production).
#
# Usage:  ./scripts/create-secrets.sh [--env-file .env.local] [--namespace vms]
# =============================================================================
set -euo pipefail

ENV_FILE=".env.local"
NAMESPACE="vms"

while [[ $# -gt 0 ]]; do
  case $1 in
    --env-file) ENV_FILE="$2"; shift 2 ;;
    --namespace) NAMESPACE="$2"; shift 2 ;;
    *) echo "Unknown arg: $1"; exit 1 ;;
  esac
done

if [[ ! -f "$ENV_FILE" ]]; then
  echo "❌  $ENV_FILE not found. Copy .env.example → $ENV_FILE and fill in values."
  exit 1
fi

# shellcheck source=/dev/null
source "$ENV_FILE"

required_vars=(POSTGRES_PASSWORD MINIO_ACCESS_KEY MINIO_SECRET_KEY ZLM_SECRET JWT_SECRET)
for var in "${required_vars[@]}"; do
  if [[ -z "${!var:-}" ]]; then
    echo "❌  $var is not set in $ENV_FILE"
    exit 1
  fi
done

# Validate JWT_SECRET length (must be ≥64 chars for HS256)
if [[ ${#JWT_SECRET} -lt 64 ]]; then
  echo "❌  JWT_SECRET must be at least 64 characters (got ${#JWT_SECRET})"
  echo "    Generate one with: openssl rand -base64 64"
  exit 1
fi

kubectl create namespace "$NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -

kubectl create secret generic vms-secrets \
  --namespace "$NAMESPACE" \
  --from-literal=POSTGRES_PASSWORD="$POSTGRES_PASSWORD" \
  --from-literal=MINIO_ACCESS_KEY="$MINIO_ACCESS_KEY" \
  --from-literal=MINIO_SECRET_KEY="$MINIO_SECRET_KEY" \
  --from-literal=ZLM_SECRET="$ZLM_SECRET" \
  --from-literal=JWT_SECRET="$JWT_SECRET" \
  --dry-run=client -o yaml | kubectl apply -f -

kubectl create secret generic vms-uploader-secrets \
  --namespace "$NAMESPACE" \
  --from-literal=MINIO_ACCESS_KEY="$MINIO_ACCESS_KEY" \
  --from-literal=MINIO_SECRET_KEY="$MINIO_SECRET_KEY" \
  --from-literal=POSTGRES_PASSWORD="$POSTGRES_PASSWORD" \
  --dry-run=client -o yaml | kubectl apply -f -

echo "✓  Secrets created in namespace '$NAMESPACE'"
echo "   vms-secrets          (5 keys)"
echo "   vms-uploader-secrets (2 keys — MinIO only)"
