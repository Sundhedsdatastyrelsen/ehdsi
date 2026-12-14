#!/usr/bin/env bash
# Start, initialise, unseal and configure the training Vault. Safe to re-run.
# Run as root from any directory. Optional: SOURCE_VAULT_URL=<url> copies
# kv/fseu from another Vault (same FSEU login) when it is not here yet.
set -euo pipefail
DIR=$(cd "$(dirname "$0")" && pwd)
STATE=/opt/vault                               # unseal key + root token, root only
FSEU_ENV=${FSEU_ENV:-/opt/fseu/FSEU/.env}
envval() { sed -n "s/^$1=//p" "$FSEU_ENV" | tr -d '"'; }
v() { docker exec -i -e VAULT_TOKEN="$(cat $STATE/root-token)" vault vault "$@"; }

install -d -m 700 "$STATE"
cd "$DIR" && docker compose up -d --quiet-pull

# Wait for the API (exit 1 = not reachable yet).
for _ in $(seq 60); do
  rc=0; docker exec vault vault status >/dev/null 2>&1 || rc=$?
  [ "$rc" -ne 1 ] && break; sleep 2
done

status=$(docker exec vault vault status -format=json || true)   # exits 2 while sealed
if grep -q '"initialized": false' <<<"$status"; then
  docker exec vault vault operator init -key-shares=1 -key-threshold=1 -format=json \
    | python3 -c 'import json,sys; d=json.load(sys.stdin)
open("/opt/vault/unseal-key","w").write(d["unseal_keys_b64"][0])
open("/opt/vault/root-token","w").write(d["root_token"])'
  chmod 600 "$STATE"/unseal-key "$STATE"/root-token
  echo "vault: initialised; unseal key and root token in $STATE"
fi
"$DIR/unseal.sh" "$STATE/unseal-key"

sed "s|@DIR@|$DIR|" "$DIR/vault-unseal.service" > /etc/systemd/system/vault-unseal.service
systemctl daemon-reload && systemctl enable -q vault-unseal.service

# Capture before grepping: grep -q closing the pipe early would trip pipefail.
mounts=$(v secrets list); auths=$(v auth list)
grep -q '^kv/' <<<"$mounts" || v secrets enable -path=kv kv-v2 >/dev/null
grep -q '^userpass/' <<<"$auths" || v auth enable userpass >/dev/null
printf 'path "kv/data/fseu" { capabilities = ["read"] }\n' | v policy write fseu-read - >/dev/null
envval VAULT_PASSWORD | tr -d '\n' \
  | v write "auth/userpass/users/$(envval VAULT_USER)" password=- policies=fseu-read >/dev/null
echo "vault: kv/, userpass and fseu-read policy in place; user $(envval VAULT_USER)"

if ! v kv get kv/fseu >/dev/null 2>&1 && [ -n "${SOURCE_VAULT_URL:-}" ]; then
  token=$(envval VAULT_PASSWORD | python3 -c 'import json,sys; print(json.dumps({"password": sys.stdin.read().rstrip("\n")}))' \
          | curl -sf "$SOURCE_VAULT_URL/v1/auth/userpass/login/$(envval VAULT_USER)" -d @- \
          | python3 -c 'import json,sys; print(json.load(sys.stdin)["auth"]["client_token"])')
  curl -sf -H "X-Vault-Token: $token" "$SOURCE_VAULT_URL/v1/kv/data/fseu" \
    | python3 -c 'import json,sys; print(json.dumps(json.load(sys.stdin)["data"]["data"]))' \
    | v kv put kv/fseu @/dev/stdin >/dev/null
  echo "vault: kv/fseu copied from $SOURCE_VAULT_URL"
fi
keys=$(v kv get -format=json kv/fseu 2>/dev/null \
  | python3 -c 'import json,sys; print(" ".join(sorted(json.load(sys.stdin)["data"]["data"])))' || true)
echo "vault: kv/fseu keys: ${keys:-NONE}"
