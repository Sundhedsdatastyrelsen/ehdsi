# Training Vault

A single-node Vault on the training host that holds the FSEU secrets
(`kv/fseu`: `hmacKey`, `oidcSecret`). FSEU reads them with the userpass login
in its `.env` (`VAULT_USER`, `VAULT_PASSWORD`), with
`VAULT_URL=http://host.docker.internal:8200`.

It listens only on the Docker bridge (see [docker-compose.yml](docker-compose.yml)),
never on a public interface, so it runs without TLS.

## Set up or repair

As root:

```sh
SOURCE_VAULT_URL=<url of a Vault that has kv/fseu> ./setup.sh
```

[setup.sh](setup.sh) is safe to re-run. It starts Vault, initialises it on
first run (one unseal key; key and root token go to `/opt/vault`, root only),
unseals it, installs `vault-unseal.service` to unseal after every boot, and
creates the `kv` engine, the `fseu-read` policy and the FSEU user from FSEU's
`.env`. `SOURCE_VAULT_URL` is only used when `kv/fseu` does not exist yet.

## Secrets are state

The Vault data lives in the `vault_vault-data` Docker volume and is not backed
up. Keep `hmacKey` and `oidcSecret` somewhere safe outside the server. If the
volume is lost, delete `/opt/vault`, run `setup.sh` again and write the two
values back to `kv/fseu` in the UI.

## UI

```sh
ssh -L 8200:172.17.0.1:8200 <training host>
```

Then open http://localhost:8200 and log in with the root token from
`/opt/vault/root-token`.
