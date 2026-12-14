#!/usr/bin/env bash
# Unseal the training Vault with the key stored by setup.sh. Waits up to two
# minutes for the container, so vault-unseal.service can run it at boot.
set -euo pipefail
KEY_FILE=${1:-/opt/vault/unseal-key}

rc=1
for _ in $(seq 60); do
  rc=0; docker exec vault vault status >/dev/null 2>&1 || rc=$?
  [ "$rc" -ne 1 ] && break   # 0 = unsealed, 2 = sealed, 1 = not reachable
  sleep 2
done
case $rc in
  0) echo "vault: unsealed"; exit 0 ;;
  1) echo "vault: not reachable" >&2; exit 1 ;;
esac
docker exec -i vault vault write sys/unseal key=- < "$KEY_FILE" >/dev/null
docker exec vault vault status >/dev/null && echo "vault: unsealed"
