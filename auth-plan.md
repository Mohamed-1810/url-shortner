# Auth plan: signup, login, authentication (first cut)

> **First-cut scope:** access token only (7 days), no refresh token. Refresh tokens come later as a
> separate step (see §8). The goal of this project is learning Spring Boot, PostgreSQL, auth and
> system design for interviews, so every trade-off below is written down on purpose.

## 1. Decisions

| Area | Choice | Why |
|---|---|---|
| Identity | Email, stored lowercased, unique index on `lower(email)` | Enables password reset later. |
| Passwords | BCrypt (Spring `PasswordEncoder`, strength 12, ~250 ms per hash) | Slow on purpose, with a built-in salt. Never SHA-256 for passwords. |
| Access token | JWT (HS256), **7 days**, claims `sub=userId`, `role`, `ver`, `iss`, `iat`, `exp` | Stateless, so every request avoids a DB hit. No `email` claim: the payload is readable base64 and the email can change. |
| Refresh token | **None in the first cut** | Simpler. The cost is that we can't cleanly revoke a token (see §6). |
| Token delivery | JSON body → frontend stores it in `localStorage` → sends `Authorization: Bearer <token>` | Simplest, and it works with `oauth2-resource-server` by default. Trade-off: an XSS bug could steal the token. |
| Library | `spring-boot-starter-security` + `spring-boot-starter-oauth2-resource-server` | Validates the JWT with config only and no hand-written filter. `NimbusJwtEncoder` issues tokens. |
| Roles | `USER`, `ADMIN` | Enforced with URL rules and `@PreAuthorize`. |
| Database | **PostgreSQL 16** (already set up in `docker-compose.yml`) | No MySQL needed. See §2. |

## 2. Database: where it lives and how we connect

**There is no MySQL.** The project uses PostgreSQL, which runs in Docker:

```
docker-compose.yml  →  container "urlshortener-postgres"
                       database: urlshortener   user: app   password: app   port: 5432
                       data persisted in the Docker volume "pgdata"
```

**How Spring Boot connects** (`backend/src/main/resources/application.yml`):
```yaml
spring.datasource.url: ${DB_URL:jdbc:postgresql://localhost:5432/urlshortener}
spring.datasource.username: ${DB_USERNAME:app}
spring.datasource.password: ${DB_PASSWORD:app}
```
`${DB_URL:default}` means: use the env var if it is set, otherwise the local default. The
`postgresql` driver in `pom.xml` plus these three lines are all that's needed. Spring creates a
**HikariCP connection pool** automatically (10 connections by default).

**Who creates the tables? Flyway, not you and not Hibernate.**
1. On startup, Flyway scans `src/main/resources/db/migration/`.
2. It runs every `V<n>__name.sql` it hasn't run yet, in order, and records it in the
   `flyway_schema_history` table.
3. Then Hibernate starts with `ddl-auto: validate`. It **checks** that the entities match the tables
   and fails fast if they don't. It never changes the schema.

Rule: **never edit a migration that has already run.** To change the schema, add a new `V<n+1>` file.

**Start it and look inside:**
```bash
docker compose up -d                                              # start Postgres
docker exec -it urlshortener-postgres psql -U app -d urlshortener # open a SQL shell
\dt                       -- list tables
\d users                  -- describe a table
SELECT * FROM flyway_schema_history;
```
For a GUI, connect DBeaver, pgAdmin or IntelliJ's Database tab to `localhost:5432`, database
`urlshortener`, user and password `app`.

## 3. DB design (Flyway)

`V1__create_urls.sql` already exists.

**`V2__create_users.sql`**
```sql
CREATE TABLE users (
    id            BIGSERIAL PRIMARY KEY,
    email         VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(20)  NOT NULL DEFAULT 'USER',
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    token_version INT          NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_users_email ON users (lower(email));
```
- `enabled`: an admin sets it to `false` to ban a user without deleting the row, which keeps
  their links and the audit trail.
- `token_version`: copied into the JWT as the `ver` claim. Incrementing it invalidates every token
  the user holds (used on admin routes now, and possibly on all routes later, see §6).

**`V3__add_owner_to_urls.sql`**
```sql
ALTER TABLE urls ADD COLUMN owner_id BIGINT REFERENCES users(id);
CREATE INDEX idx_urls_owner ON urls (owner_id, created_at DESC);
```
`owner_id` stays nullable so existing rows survive. A later migration can make it `NOT NULL`.

## 4. API design

All paths are under `/api`. Errors use one shape:
`{ "status": 400, "error": "VALIDATION_FAILED", "message": "...", "fields": {...} }`.

**First cut**

| Method | Path | Access | Request | Response |
|---|---|---|---|---|
| POST | `/auth/register` | public | `{email, password}` | `201` `{id, email, role}` |
| POST | `/auth/login` | public | `{email, password}` | `200` `{accessToken, expiresIn, user}` |
| GET | `/users/me` | authenticated | none | `{id, email, role, createdAt}` |

Logout is client-side: the frontend deletes the token from `localStorage`. The server can't
invalidate it (see §6).

The login response shape is kept on purpose. Adding refresh later only adds a cookie and one
endpoint, so the frontend doesn't break.

**Next (with `/urls`)**

| Method | Path | Access | Notes |
|---|---|---|---|
| POST | `/urls` | authenticated | `owner_id` comes from the token, never from the body |
| GET | `/urls` | authenticated | `?page&size`, only the caller's own links |
| DELETE | `/urls/{code}` | owner or admin | `204` |
| GET | `/{code}` | **public** | `302` redirect |
| GET | `/admin/users` | ADMIN | `?page&size&q` |
| PATCH | `/admin/users/{id}` | ADMIN | `{enabled?, role?}`, increments `token_version` |
| GET / DELETE | `/admin/urls[/{code}]` | ADMIN | all links |

**Validation**
- Email: valid format, at most 255 characters, trimmed and lowercased before saving or lookup.
- Password: 8 to 64 characters, at least one letter and one digit. The cap is 64, not 72, because
  BCrypt truncates at 72 **bytes** and non-ASCII characters take several bytes.

**Security behaviour**
- **Login failure:** a wrong email and a wrong password both return the same
  `401 INVALID_CREDENTIALS`.
- **Timing attack:** if the email doesn't exist, still run `passwordEncoder.matches()` against a
  fixed dummy hash. Otherwise the "no user" path answers in about 1 ms and the "wrong password"
  path in about 250 ms, and the difference reveals which emails exist.
- **Disabled account:** returns `403 ACCOUNT_DISABLED`, but only after the password has been
  verified.
- **Registering an existing email:** returns `409`. That reveals existence, a trade-off we accept
  without email verification.

## 5. Java structure: what goes where

```
backend/src/main/java/com/urlshortener
├── UrlShortenerApplication.java   entry point (main + @SpringBootApplication)
├── config/        SecurityConfig, JwtConfig, AuthProperties, AdminSeeder
├── controller/    AuthController, UserController, (UrlController, AdminController later)
├── dto/           RegisterRequest, LoginRequest, AuthResponse, UserResponse, ErrorResponse
├── model/         User (entity), Role (enum)
├── repository/    UserRepository
├── service/       AuthService, JwtService, UserService
└── exception/     EmailAlreadyExistsException, InvalidCredentialsException,
                   AccountDisabledException, GlobalExceptionHandler
```

### What each package is for

| Package | Purpose | Puts logic here | Never here |
|---|---|---|---|
| `UrlShortenerApplication` | Starts Spring. `@SpringBootApplication` scans this package and every sub-package for beans. | Nothing else. | Business code. |
| `config/` | Wiring and settings: tells Spring **how** to build things. Classes annotated `@Configuration` that return `@Bean`s. | The security filter chain, JWT encoder/decoder beans, `PasswordEncoder` bean, CORS, the typed config class read from `application.yml`, and the startup admin seeder. | Request handling. |
| `controller/` | The HTTP layer. `@RestController` maps URL + method → Java method. | Read the request, validate it with `@Valid`, call **one** service method, return a DTO plus a status code. Thin: about 5 lines per endpoint. | `if` business rules, repository calls, password checks. |
| `dto/` | Data Transfer Objects: the exact JSON shape going in and out. Use Java `record`s. | Fields and validation annotations (`@Email`, `@NotBlank`, `@Size`). | Logic. Never return an entity directly, or you could leak `password_hash`. |
| `model/` | JPA entities: one class ↔ one table. `@Entity`, `@Table`, `@Id`, `@Column`. Plus enums such as `Role`. | Field mappings and simple invariants. | Calls to services or repositories. |
| `repository/` | Database access. Interfaces that extend `JpaRepository<User, Long>`. Spring writes the SQL from method names. | `Optional<User> findByEmail(String email)`, `existsByEmail(...)`, custom `@Query` when needed. | Business rules. |
| `service/` | **The brain.** `@Service` classes with business rules and transactions (`@Transactional`). | Register: check duplicate → hash password → save. Login: find user → verify password → check enabled → issue JWT. | HTTP concepts (`HttpServletRequest`, status codes). |
| `exception/` | Custom exceptions plus one `@RestControllerAdvice` that turns them into the JSON error shape. | `EmailAlreadyExistsException` → `409`, `InvalidCredentialsException` → `401`, validation errors → `400` with `fields`. | try/catch in controllers. |

### One request, end to end: `POST /api/auth/login`

```
HTTP request
  → Security filter chain (config/SecurityConfig): /api/auth/login is permitAll, so it passes
  → AuthController.login(@Valid LoginRequest)          dto validated; a bad email gives 400
  → AuthService.login(email, password)
        UserRepository.findByEmail(lower(email))       repository → SQL → PostgreSQL
        passwordEncoder.matches(raw, user.passwordHash) (or the dummy hash if no user)
        user.enabled? otherwise AccountDisabledException
        user.lastLoginAt = now()                       @Transactional saves it automatically
        JwtService.issue(user)                         signs a JWT with JWT_SECRET
  ← AuthResponse { accessToken, expiresIn, user }      dto, not the entity
  ← 200 JSON
```

### An authenticated request: `GET /api/users/me`

```
Authorization: Bearer eyJ...
  → oauth2-resource-server's BearerTokenAuthenticationFilter: checks signature and exp
       invalid or expired → 401 (JSON from the custom AuthenticationEntryPoint)
  → JwtAuthenticationConverter: role claim → ROLE_USER authority
  → UserController.me(@AuthenticationPrincipal Jwt jwt)  → jwt.getSubject() = userId
  → UserService.getById(userId) → UserResponse
```

### Layer rules
- Dependencies point one way: `controller → service → repository → DB`. Never the reverse.
- Controllers never touch repositories. Entities never leave the service layer.
- Use constructor injection (`final` fields, or Lombok `@RequiredArgsConstructor`), not
  `@Autowired` on fields.

### `SecurityConfig` rules
- Stateless sessions (`SessionCreationPolicy.STATELESS`). CSRF disabled: the token travels in a
  header, not a cookie, so CSRF doesn't apply.
- `permitAll`: `POST /api/auth/register`, `POST /api/auth/login`, `GET /*` (the redirect; it
  doesn't match `/api/**`), `/actuator/health`.
- `hasRole('ADMIN')`: `/api/admin/**`.
- Everything else under `/api/**` requires authentication.
- A custom `AuthenticationEntryPoint` (401) and `AccessDeniedHandler` (403) return JSON instead of
  Spring's default HTML.
- CORS is read from the existing `CORS_ALLOWED_ORIGIN` setting.

### Config (env vars, following the existing pattern)
`JWT_SECRET` (at least 32 bytes; the app **fails at startup** if it's missing or too short),
`JWT_ACCESS_TTL` (default `7d`), `JWT_ISSUER`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`. An
`ApplicationRunner` seeds the admin if none exists.

## 6. Risks and trade-offs of the first cut

| Risk | Impact | Mitigation now | Later |
|---|---|---|---|
| **No revocation** (7-day token) | A leaked token works for up to 7 days. Logout doesn't kill it on the server. | Accept it and document it. | Short access TTL + refresh tokens (§8), or a Redis denylist. |
| **Stale role or ban** | A demoted admin keeps admin access, and a banned user keeps access, until expiry. | On `/api/admin/**`, load the user and check `enabled`, `role` and `token_version == ver`. That's one primary-key lookup. | Check `token_version` on every request (cached in Redis). |
| **XSS steals token from `localStorage`** | Account takeover for 7 days. | React escapes output by default. Never use `dangerouslySetInnerHTML`. Add a CSP header. | Move the token into an `HttpOnly; SameSite=Strict` cookie. |
| **Weak or committed `JWT_SECRET`** | Anyone can forge admin tokens. | Fail at startup if it's missing or short. Keep it out of git. | RS256 with key rotation. |
| **Brute force on login** | Password guessing. | Bucket4j in-memory limit: 5 per minute per IP and per email. | Redis limiter (works across instances). |
| **No email verification** | Anyone can register someone else's email. | Accept it. | Verification + password reset. |

## 7. Build order

1. `docker compose up -d`, and confirm the app starts against Postgres.
2. Add the dependencies: `spring-boot-starter-security`, `spring-boot-starter-oauth2-resource-server`
   and Testcontainers (`testcontainers-postgresql`, `testcontainers-junit-jupiter`).
3. Add the `V2__create_users.sql` migration, the `User` and `Role` entities and `UserRepository`.
   Start the app and check `\d users`.
4. Add `SecurityConfig`, `JwtConfig` (encoder/decoder beans), `PasswordEncoder` and `AuthProperties`.
5. Add `register`, with a test.
6. Add `login` + `JwtService`, with tests (including the dummy-hash path).
7. Add `GlobalExceptionHandler` and the JSON 401/403 handlers.
8. Add `/users/me` and the admin seeder.
9. Frontend: login and register forms, store the token, attach the header with a fetch wrapper,
   and on any `401` clear the token and redirect to login.
10. Later, with `/urls`: the `V3` migration, ownership checks and the admin endpoints.

**Tests (Testcontainers, real Postgres):** register, duplicate email (409), login, wrong password
(401), unknown email (401), disabled user (403), `/users/me` without a token (401), an expired
token (401), a tampered token (401), and a USER calling an admin route (403).

## 8. Later: adding refresh tokens (good interview story)

When the first cut works, cut the access TTL to 15 minutes and add:
- A `refresh_tokens` table: `user_id`, `token_hash` (SHA-256), `family_id`, `expires_at`,
  `revoked_at`.
- Opaque random 256-bit refresh token in an `HttpOnly; Secure; SameSite=Strict` cookie on
  `/api/auth`, rotated on every use.
- Reuse detection: if an already-revoked token is presented again, revoke the whole family.
- Atomic rotation with `UPDATE ... WHERE revoked_at IS NULL`, checking the affected row count.
- `/auth/refresh`, a real `/auth/logout`, and a scheduled cleanup of expired rows.
- The access token then lives in memory only, not in `localStorage`.

## 9. Database scaling path (for later)

PostgreSQL stays the database. In order:
1. Redis cache-aside for redirects.
2. Move click counting to an append-only `click_events` table, written asynchronously in
   batches and partitioned by month.
3. Read replicas for redirects.
4. Partition `urls` by hash of `short_code`, but only if a single node becomes the limit.
