# URL Shortener

| Part     | Stack                         | Port |
|----------|-------------------------------|------|
| frontend | React + Vite                  | 5173 |
| backend  | Java 21, Spring Boot, Maven   | 8081 |
| database | PostgreSQL 16 (Flyway schema) | 5432 |

## Run

```bash
# 1. Database (Docker)
docker compose up -d
#    or local Homebrew Postgres:
#    createuser app -P   # password: app
#    createdb urlshortener -O app

# 2. Backend (JWT_SECRET is required, at least 32 bytes)
export JWT_SECRET=$(openssl rand -base64 48)
# optional: seed the first admin
# export ADMIN_EMAIL=admin@example.com ADMIN_PASSWORD=ChangeMe123
cd backend && ./mvnw spring-boot:run

# 3. Frontend
cd frontend && npm install && npm run dev
```

## API

| Method and path | Auth | What it does |
|---|---|---|
| `POST /api/auth/register`, `POST /api/auth/login` | none | Sign up / get a JWT |
| `POST /api/urls` `{longUrl, expiresAt?}` | token | Create a short link |
| `GET /{code}` | none | 302 redirect to the long URL (404 unknown, 410 expired) |
| `GET /api/urls?cursor=&size=` | token | My links, newest first, keyset-paged |
| `DELETE /api/urls/{code}` | token | Delete one of my links |

Phase 1 (core shortener) walkthrough, with DB exercises: `docs/phase1-core-shortener-guide.md`.
Auth design: `auth-plan.md`. Concept-by-concept walkthrough of the code: `docs/auth-learning-guide.md`.
Tests: `cd backend && ./mvnw test`. With Docker running they use a throwaway Postgres container.
Without Docker they use a local database, created once with `createdb urlshortener_test -O app`
(override with `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD`).

Config comes from env vars (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `APP_BASE_URL`, `CORS_ALLOWED_ORIGIN`, `JWT_SECRET`, `JWT_ACCESS_TTL`, `JWT_ISSUER`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`) with local defaults in `backend/src/main/resources/application.yml`. The Vite dev server proxies `/api` to the backend.
