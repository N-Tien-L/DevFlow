---
name: docker-local
description: Operational guidance for managing, inspecting, and troubleshooting the DevFlow local Docker Compose environment (PostgreSQL 17, Backend, Frontend, Prometheus, Grafana).
---

# Docker Local Stack Skill — DevFlow

This skill provides instructions, commands, and troubleshooting techniques for managing the local containerized environment defined in `docker-compose.yml`. That file runs the monolith. The five-service stack is separate, see section 7.

---

## 1. Stack Overview & Port Mappings

| Service | Container Image / Build | Port Mapping | Healthcheck / Access |
|---|---|---|---|
| **`db`** | `pgvector/pgvector:pg17` | `5432:5432` | `pg_isready -U devflow` |
| **`backend`** | `./backend/Dockerfile` | `8080:8080` (8081, actuator, is not published) | `docker compose exec backend curl -s localhost:8081/actuator/health` |
| **`mailpit`** | `axllent/mailpit:v1.21` | `1025:1025`, `8025:8025` | Captured mail: `http://localhost:8025` |
| **`minio`** | see `docker-compose.yml` (`minio-init` prepares it) | `9000:9000`, `9001:9001` | Console: `http://localhost:9001` |
| **`frontend`** | `./frontend/Dockerfile` | `3000:80` | `http://localhost:3000` |
| **`prometheus`** | `prom/prometheus:v2.54.1` | `9090:9090` | `http://localhost:9090` |
| **`grafana`** | `grafana/grafana:11.2.2` | `3001:3000` | `http://localhost:3001` (admin / admin) |

---

## 2. Essential Commands

All commands should be executed from the project root:

```bash
# 1. Start all containers in the background
docker compose up -d

# 2. Check real-time container status and health
docker compose ps

# 3. Stream logs from all services
docker compose logs -f

# 4. Stream logs from a specific service
docker compose logs -f backend
docker compose logs -f db

# 5. Stop all running containers (preserving database volume)
docker compose down

# 6. DESTRUCTIVE: also deletes the database, attachments and Grafana data. Ask the user first.
docker compose down -v
```

---

## 3. Rebuilding After Code Changes

When you make changes to backend or frontend code and want to test them inside Docker:

```bash
# Rebuild and restart only the backend container
docker compose build backend
docker compose up -d --no-deps backend

# Rebuild and restart only the frontend container
docker compose build frontend
docker compose up -d --no-deps frontend

# Force rebuild of entire stack without cache
docker compose build --no-cache
docker compose up -d
```

---

## 4. PostgreSQL Database Operations

### Connect to PostgreSQL Interactive Shell (`psql`)
```bash
docker compose exec db psql -U devflow -d devflow
```

### Useful `psql` Queries
```sql
-- List all tables in devflow schema
\dt

-- Describe a specific table
\d tasks

-- Inspect current records
SELECT * FROM boards LIMIT 10;
```

### Run SQL Command Directly
```bash
docker compose exec db psql -U devflow -d devflow -c "SELECT count(*) FROM tasks;"
```

### Backup and Restore Database
```bash
# Export dump to host
docker compose exec db pg_dump -U devflow devflow > backup.sql

# Restore dump
docker compose exec -T db psql -U devflow -d devflow < backup.sql
```

---

## 5. Metrics & Monitoring Access

- **Prometheus UI:** Navigate to [http://localhost:9090](http://localhost:9090). Check targets under `Status -> Targets` to ensure the Spring Boot actuator scrape target (`backend:8081/actuator/prometheus`, the internal management port) is `UP`.
- **Grafana Dashboards:** Navigate to [http://localhost:3001](http://localhost:3001) (Credentials: `admin` / `admin`). Provisioned datasource points directly to Prometheus.

---

## 6. Troubleshooting Common Issues

### Port Conflicts (e.g. `Bind for 0.0.0.0:5432 failed: port is already allocated`)
- Cause: A local PostgreSQL or another project service is already running on port 5432 or 8080.
- Fix: Stop local postgres service, or change host port in `docker-compose.yml` (e.g., `"5433:5432"`).

### Backend Fails Healthcheck or Exits
1. Inspect logs: `docker compose logs backend`
2. Check database connection: verify `db` container is healthy (`docker compose ps`). Backend will not start until `db` passes healthcheck.
3. Check memory/heap: Ensure Docker daemon has at least 4GB of RAM allocated.

### Reset Everything to Clean State
This deletes all local data (database, attachments, Grafana). Ask the user first, and offer the `pg_dump` backup from section 4.
```bash
docker compose down -v --remove-orphans
docker compose up -d --build
```

---

## 7. Five-Service Stack (T-085)

`compose.split.yml` runs the gateway, five services, one PostgreSQL server with five databases, RabbitMQ and Redis on private networks. It publishes no host ports and needs generated secrets, so do not start it with a plain `docker compose up`.

```bash
# Full check: builds the archives, then runs disposable stacks with and without pgvector
scripts/split/check.sh

# Signed end-to-end smoke, after ./gradlew :splitBootJars in backend/
scripts/split/gate_a_smoke.sh
```

The scripts create a unique project with its own volume and remove both at the end. Run only one stack at a time. Bootstrap, backup, restore and replay are described in `scripts/split/README.md`.
