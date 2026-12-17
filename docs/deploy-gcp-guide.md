# Deploying to a GCP e2-micro VM

The whole stack runs on one free-tier VM with Docker Compose:

```
Browser ──HTTPS──> Caddy (web container, :443)
                     ├─ /api/*            ─> backend:8081 (Spring Boot)
                     ├─ /abc1234          ─> backend:8081 → 302 redirect
                     └─ everything else   ─> React build (/srv)
                   backend ──JDBC──> postgres:5432 (internal network only)
```

Deploys: `git push main` → GitHub Actions runs tests → builds two images (`-backend`, `-web`)
→ pushes them to GHCR → SSHes into the VM → `docker compose pull && up -d`.
The VM never builds anything (1 GB RAM is not enough to run Maven and npm).

Files involved:

| File | What it does |
|---|---|
| `backend/Dockerfile` | Builds the jar, runs it on a JRE as a non-root user |
| `frontend/Dockerfile` | Builds React, packs it into a Caddy image |
| `frontend/Caddyfile` | HTTPS, routing, security headers |
| `docker-compose.prod.yml` | The three containers, memory limits, volumes |
| `.env.prod.example` | Template for the secrets file on the VM |
| `.github/workflows/deploy.yml` | Test → build → push → deploy |
| `deploy/backup.sh` | Nightly `pg_dump`, optional copy to Cloud Storage |

---

## 1. GCP account and a budget alert (do this first)

1. Create a GCP project at console.cloud.google.com.
2. **Billing → Budgets & alerts → Create budget**: amount ₹500 (or $5), alerts at 50%, 90%, 100%.
   The VM is free, but a wrong disk type, region or a forgotten resource is not.

## 2. Create the VM

Compute Engine → VM instances → Create instance:

| Setting | Value | Why |
|---|---|---|
| Region | `us-central1`, `us-west1` or `us-east1` | Only these get the free e2-micro |
| Machine type | `e2-micro` | Free tier |
| Boot disk | Debian 12, **Standard persistent disk**, 30 GB | The default "Balanced" disk is **not** free |
| Firewall | Tick **Allow HTTP** and **Allow HTTPS** | Caddy needs 80 (certificate check) and 443 |
| Access scopes | "Set access for each API" → Storage: **Read Write** | Only needed for off-VM backups (step 8) |

Then **VPC network → IP addresses → Reserve external static IP** and attach it to the VM,
so the IP doesn't change on reboot. (Check the pricing page: GCP may bill a small amount for
external IPv4 addresses. The budget alert will show it.)

## 3. Prepare the VM

SSH in from the console ("SSH" button), then:

```bash
# 2 GB swap: JVM + Postgres + Caddy on 1 GB RAM needs a safety net, or the kernel kills a container.
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile
sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

Install Docker Engine + the Compose plugin following the official Debian instructions:
https://docs.docker.com/engine/install/debian/ ("Install using the apt repository"). Then:

```bash
sudo usermod -aG docker $USER   # log out and back in afterwards
docker compose version          # check it works without sudo
```

## 4. Domain

Caddy needs a hostname to get a Let's Encrypt certificate.

- **Own domain:** add an `A` record pointing to the static IP.
- **No domain yet:** use `34-123-45-67.sslip.io` (your IP with dashes). It resolves to your IP
  for free and works with Let's Encrypt. Swap to a real domain later by changing `DOMAIN`.

## 5. The secrets file on the VM

```bash
mkdir -p ~/app && cd ~/app
nano .env        # paste the contents of .env.prod.example and fill it in
chmod 600 .env
```

Generate the secrets on the VM (`openssl rand -base64 24` for `DB_PASSWORD`,
`openssl rand -base64 48` for `JWT_SECRET`). They live only in this file, never in git.

## 6. Connect GitHub Actions to the VM

On your laptop, create a key used only for deploys:

```bash
ssh-keygen -t ed25519 -f ~/.ssh/urlshortener_deploy -C github-deploy -N ""
```

- Add the **public** key (`~/.ssh/urlshortener_deploy.pub`) to the VM:
  Compute Engine → Metadata → SSH keys → Add item. The username in the key comment decides the
  Linux user; set the comment to your VM username (e.g. replace `github-deploy` with it).
- Get the VM's host key: `ssh-keyscan <STATIC_IP>`.

In GitHub: repo → Settings → Secrets and variables → Actions:

| Kind | Name | Value |
|---|---|---|
| Variable | `VM_HOST` | the static IP |
| Variable | `VM_USER` | your Linux username on the VM |
| Secret | `VM_SSH_KEY` | contents of `~/.ssh/urlshortener_deploy` (the private key) |
| Secret | `VM_KNOWN_HOSTS` | output of `ssh-keyscan <STATIC_IP>` |

Until `VM_HOST` is set, the workflow runs tests and builds images but skips the deploy.

## 7. First deploy

Push to `main` (or Actions → CI / Deploy → Run workflow). Watch the run; the last step waits for
`/actuator/health` to report `UP`. Then:

```bash
curl -I https://<DOMAIN>/              # 200, the React app
curl -I https://<DOMAIN>/abc1234       # 404 JSON from Spring (code doesn't exist yet)
```

Open `https://<DOMAIN>`, register, shorten a link, click it.

## 8. Backups

Off-VM copy (optional but recommended): create a Cloud Storage bucket in the **same US region**
(5 GB is free there), then set `BACKUP_BUCKET=gs://<bucket>` in `~/app/.env`.

Schedule it on the VM (`crontab -e`):

```
15 2 * * * $HOME/app/deploy/backup.sh >> $HOME/app/backups/backup.log 2>&1
```

Run `~/app/deploy/backup.sh` once by hand to check it works. **Test a restore** at least once
(the command is at the top of `backup.sh`): a backup you've never restored is a guess.

## 9. Turn on query statistics (for the DB-internals learning)

The compose file already preloads `pg_stat_statements`. Create the extension once:

```bash
cd ~/app
docker compose -f docker-compose.prod.yml exec postgres \
  psql -U app -d urlshortener -c 'CREATE EXTENSION IF NOT EXISTS pg_stat_statements;'
```

Then see which queries cost the most:

```sql
SELECT calls, round(mean_exec_time::numeric, 2) AS avg_ms, query
FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 10;
```

## Day-to-day commands (on the VM, in `~/app`)

```bash
alias dc='docker compose -f docker-compose.prod.yml'
dc ps                          # status
dc logs -f --tail=100 backend  # backend logs
dc restart backend
dc exec postgres psql -U app -d urlshortener
docker stats --no-stream       # memory use per container
free -h                        # RAM + swap
```

Roll back: set `IMAGE_TAG=<older commit sha>` in `.env`, then `dc pull && dc up -d`.
(Pulling needs a GHCR login: `docker login ghcr.io` with a GitHub token that has `read:packages`,
or make the two packages public in GitHub → Packages.)

## Memory budget (1 GB VM)

| Container | Limit | Notes |
|---|---|---|
| postgres | 256 MB | `shared_buffers=64MB`, `max_connections=30` |
| backend | 450 MB | heap capped at 256 MB, Hikari pool of 5 |
| web (Caddy) | 64 MB | |
| OS + Docker | rest | plus 2 GB swap |

If `dc ps` shows a container restarting, check `dmesg | grep -i oom` first.

## Known limits

- **One VM:** if it goes down, the app and DB go down together. Backups (step 8) are what make this acceptable.
- **US region only** (free tier): expect ~250 ms extra latency from India.
- **No rate limiting yet:** anyone can hit register/login/shorten repeatedly. Add it before sharing the link widely.
- **Abuse:** public shorteners get used for phishing. Have a way to delete links and watch what's created.
