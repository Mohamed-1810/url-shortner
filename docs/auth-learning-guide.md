# Auth learning guide: how every piece works and why

This guide explains the authentication code in this repo concept by concept. Each section says
**what the idea is**, **where it lives in the code**, and **what an interviewer may ask**.

Read it with the code open. File paths are relative to `backend/src/main/java/com/urlshortener/`
unless they start with `frontend/` or `backend/`.

---

## 0. Run it and watch it work

```bash
docker compose up -d                              # PostgreSQL
export JWT_SECRET=$(openssl rand -base64 48)      # required: the app refuses to start without it
export ADMIN_EMAIL=admin@example.com              # optional: seeds the first admin
export ADMIN_PASSWORD=ChangeMe123
cd backend && ./mvnw spring-boot:run
```

Then, in another terminal:

```bash
# 1. register  -> 201
curl -i -X POST localhost:8081/api/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"Passw0rd123"}'

# 2. login  -> 200 + accessToken
curl -s -X POST localhost:8081/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"Passw0rd123"}'

# 3. call a protected endpoint
TOKEN=<paste accessToken>
curl -i localhost:8081/api/users/me -H "Authorization: Bearer $TOKEN"     # 200
curl -i localhost:8081/api/users/me                                       # 401
curl -i localhost:8081/api/admin/users -H "Authorization: Bearer $TOKEN"  # 403 (you are a USER)
```

Paste your token into <https://jwt.io> to see its contents (section 3 explains what you'll see).

Look at the data: `docker exec -it urlshortener-postgres psql -U app -d urlshortener`, then
`SELECT id, email, password_hash, role FROM users;` and note that the password is not readable.

Run the tests (Docker must be running): `cd backend && ./mvnw test`

---

## 1. The big picture

**Authentication (authN)** = "who are you?" (login). **Authorization (authZ)** = "what may you do?"
(roles, ownership). This project does both:

| Question | Answered by |
|---|---|
| Is this person who they claim to be? | Email + password check at login, then a signed JWT on later requests |
| May this person call `/api/admin/**`? | The `role` claim in the JWT + `hasRole("ADMIN")` in `SecurityConfig` |

The two flows:

```
REGISTER   POST /api/auth/register {email, password}
  controller/AuthController  ->  service/AuthService.register
        normalize email -> already exists? -> BCrypt hash -> INSERT into users
  <- 201 {id, email, role, createdAt}

LOGIN      POST /api/auth/login {email, password}
  controller/AuthController  ->  service/AuthService.login
        find user -> BCrypt compare -> enabled? -> sign a JWT (JwtService)
  <- 200 {accessToken, tokenType:"Bearer", expiresIn, user}
  frontend stores accessToken in localStorage

LATER REQUESTS   GET /api/users/me   Authorization: Bearer <jwt>
  Spring Security filter chain (config/SecurityConfig)
        verify signature + expiry + issuer -> build the logged-in user from the claims
  controller/UserController -> service/UserService (re-checks the DB) -> 200
```

The key idea: **after login the server remembers nothing.** The token itself proves who you are
(it is signed, so it can't be forged). That is what "stateless" means.

---

## 2. Passwords: why BCrypt and what a hash is

**Rule 1: never store passwords.** Store a hash. A hash is a one-way function: easy to compute,
infeasible to reverse. At login we hash the typed password and compare hashes.

**Rule 2: use a slow, salted hash made for passwords.**

| Approach | Problem |
|---|---|
| Plain text | A DB leak exposes every password |
| SHA-256 | Fast: an attacker tests billions of guesses per second on a GPU |
| SHA-256 + salt | Better (defeats rainbow tables) but still fast |
| **BCrypt** | **Salted automatically and deliberately slow, and the cost is adjustable** |

BCrypt output looks like `$2a$12$N9qo8uLOickgx2ZMRZoMye...`:

- `2a` = algorithm version
- `12` = cost: 2^12 rounds (about 250 ms). Each +1 doubles the time. Raise it as hardware gets faster.
- the next 22 characters = the random **salt**; the remainder = the hash

The salt means two users with the same password get different hashes, and precomputed tables
(rainbow tables) are useless. Because the salt is inside the string, `matches(raw, hash)` can
re-hash with the same salt and compare, so you don't store it separately.

**In the code**
- `config/JwtConfig.passwordEncoder()` creates `new BCryptPasswordEncoder(12)`.
- `AuthService.register` calls `passwordEncoder.encode(...)`; `login` calls `passwordEncoder.matches(...)`.
- `model/User.passwordHash` is `VARCHAR(100)` (a BCrypt hash is 60 characters).

**The 72-byte limit.** BCrypt only reads the first 72 **bytes** of the password. So we cap the
password at 64 characters and also check the UTF-8 byte length (`RegisterRequest.isPasswordWithinBcryptLimit`),
because an emoji is 4 bytes, so 64 emoji = 256 bytes.

> **Interview:** "Why BCrypt and not SHA-256?" / "What is a salt?" / "How would you raise the cost
> for existing users?" (Re-hash on next successful login when `encoder.upgradeEncoding(hash)` is true.)

---

## 3. JWT: the access token

A **JSON Web Token** is three Base64URL parts joined by dots: `header.payload.signature`.

```
eyJhbGciOiJIUzI1NiJ9 . eyJpc3MiOiJ1cmwtc2hvcnRlbmVyIiwic3ViIjoiNyIs... . 5mTq...
       header                        payload (claims)                    signature
```

Decoded:

```json
header   {"alg":"HS256"}
payload  {"iss":"url-shortener","sub":"7","role":"USER","ver":0,"iat":1790000000,"exp":1790604800}
```

| Claim | Meaning | Why we use it |
|---|---|---|
| `iss` | issuer | The decoder rejects tokens from another issuer |
| `sub` | subject = **user id** | Who the token is about. We use the id, not the email (emails can change) |
| `role` | `USER` / `ADMIN` | `hasRole()` checks, with no DB lookup |
| `ver` | token version | Lets us invalidate all of a user's tokens (section 7) |
| `iat` | issued at | When it was made |
| `exp` | expires at | Now + 7 days; the decoder rejects it after that |

**The payload is only encoded, not encrypted.** Anyone can read it (try jwt.io). So never put
secrets or personal data in it. That's why there is no `email` claim.

**The signature is what makes it trustworthy.** With HS256 (HMAC-SHA256):

```
signature = HMAC_SHA256( base64url(header) + "." + base64url(payload), JWT_SECRET )
```

Only someone with `JWT_SECRET` can produce a valid signature. If an attacker edits the payload
(say `"role":"ADMIN"`), the signature no longer matches and the server rejects the token. The
server verifies by recomputing the HMAC and comparing.

**HS256 vs RS256:** HS256 uses one shared secret to sign *and* verify (fine for a single
backend). RS256 uses a private key to sign and a public key to verify (needed when other
services must verify tokens without being able to create them).

**In the code**
- Signing: `service/JwtService.issue(User)` builds the claims and calls the `JwtEncoder`.
- The encoder/decoder beans and the secret check: `config/JwtConfig`.
- Verification of incoming tokens: done by Spring Security (section 5) using `JwtConfig.jwtDecoder()`,
  which checks signature + `exp` + `iss`.

**Fail fast on a weak secret.** `JwtConfig.jwtSecretKey()` throws at startup if `JWT_SECRET` is
missing or shorter than 32 bytes. A guessable secret = anyone can forge an admin token, so we
prefer a crash at boot over a silent vulnerability.

> **Interview:** "Is a JWT encrypted?" (No: signed.) "What stops a user editing their role?"
> (The signature.) "HS256 vs RS256?" "Where should you keep the secret?" (Env var / secret manager, never in git.)

---

## 4. Stateless vs session auth, and the cost of a 7-day token

| | Server session (cookie `JSESSIONID`) | JWT (this project) |
|---|---|---|
| Server stores | A session per logged-in user | **Nothing** |
| Each request | Look up the session | Verify the signature (CPU only, no DB) |
| Scaling | Needs sticky sessions or a shared session store | Any server instance can verify |
| **Revoking** | **Easy:** delete the session | **Hard:** the token is valid until `exp` |

Stateless is the main selling point of JWTs, and unrevocability is the price.

**First-cut decision: one access token, 7 days, no refresh token.** What that costs:

1. **Logout is client-side.** `frontend/src/api.js logout()` just deletes the token. If someone
   copied it earlier, it still works for up to 7 days.
2. **A ban or role change is not instant** if we only trusted the token. Mitigation (section 7).
3. **A stolen token is dangerous for a long time.**

The industry fix is a *short* access token (about 15 min) plus a long-lived *refresh token* that
the server can revoke. We left that out to keep the first cut small (`auth-plan.md` section 8 is
the upgrade path, and a good exercise).

> **Interview:** "How do you log out with JWT?" "How do you revoke a JWT?" The honest answer lists:
> short TTL + refresh token, a denylist (e.g. Redis), or a per-user token version. We implemented the last one.

---

## 5. The Spring Security filter chain (the heart of it)

Every HTTP request passes through an ordered chain of **servlet filters** *before* it reaches a
controller. Spring Security is a set of those filters.

```
request
  -> CORS filter                      (is this browser origin allowed?)
  -> BearerTokenAuthenticationFilter  (reads "Authorization: Bearer <jwt>", verifies it)
  -> AuthorizationFilter              (do the URL rules allow this user?)
  -> DispatcherServlet -> your @RestController
```

`config/SecurityConfig.securityFilterChain` configures that chain:

```java
.csrf(AbstractHttpConfigurer::disable)                     // see section 6
.cors(Customizer.withDefaults())                           // see section 6
.sessionManagement(... STATELESS)                          // never create an HttpSession
.authorizeHttpRequests(auth -> auth
    .requestMatchers("/error").permitAll()
    .requestMatchers(POST, "/api/auth/register", "/api/auth/login").permitAll()
    .requestMatchers(GET, "/actuator/health").permitAll()
    .requestMatchers("/api/admin/**").hasRole("ADMIN")
    .requestMatchers("/api/**").authenticated()
    .requestMatchers(GET, "/*").permitAll()                // public redirect /{code}
    .anyRequest().denyAll())
.oauth2ResourceServer(oauth -> oauth.jwt(...))             // "I accept JWT bearer tokens"
```

**Rule order matters: first match wins.** The specific rules come before the general ones.
`/*` matches exactly one path segment, so the public redirect `GET /{code}` is open but
`/api/users/me` (two+ segments) is not. `anyRequest().denyAll()` means a route you forget to list
is blocked by default (safe default).

**From token to logged-in user**
1. `BearerTokenAuthenticationFilter` extracts the token, and the `JwtDecoder` verifies signature,
   `exp` and `iss`. Bad token -> **401**.
2. `JwtAuthenticationConverter` (in `SecurityConfig`) turns the `role` claim `"ADMIN"` into the
   authority `ROLE_ADMIN`. (`hasRole("ADMIN")` checks for `ROLE_ADMIN`; that prefix is a Spring convention.)
3. The authenticated principal is stored in the `SecurityContext` for this request only.
4. In a controller, `@AuthenticationPrincipal Jwt jwt` hands you that token (`UserController.me`).

**401 vs 403, the difference interviewers love**
- **401 Unauthorized** = "I don't know who you are": no token, bad, or expired token.
- **403 Forbidden** = "I know who you are, but you may not do this": a USER calling `/api/admin/**`.

By default Spring answers with HTML or an empty body. `SecurityConfig` registers an
`AuthenticationEntryPoint` (401) and `AccessDeniedHandler` (403) that return our JSON error shape.

> **Interview:** "Walk me through what happens when a request with a JWT arrives." (This section.)
> "401 vs 403?" "Why `STATELESS`?" "What does `permitAll` vs `authenticated` do?"

---

## 6. CSRF and CORS: two different things

**CSRF** (cross-site request forgery): a malicious site tricks your browser into sending a
request to another site where you're logged in, and the browser **automatically attaches cookies**.

Our token travels in the `Authorization` header, which JavaScript sets by hand and the browser
never attaches on its own. A forged cross-site request therefore arrives **without** credentials,
so there is nothing to ride on. That is why `csrf.disable()` is correct *for this design*.

If you later move the token into a cookie, CSRF becomes real again, and you need `SameSite=Strict`
and a CSRF token (double-submit cookie). `SameSite` stops the browser sending the cookie
cross-site; a CSRF token makes the server reject requests that lack a value only your own JS can read.

**CORS** (cross-origin resource sharing) answers a different question: *may JavaScript from
site A read responses from site B's API?* The server declares the rule with headers, and the
**browser enforces it**.

`SecurityConfig.corsConfigurationSource()` allows only `CORS_ALLOWED_ORIGIN`
(`http://localhost:5173` by default).

Important limits of CORS:
- It does **not** stop the request reaching the server (simple requests still execute; the browser just hides the response). So CORS is not a CSRF defense.
- It does **not** stop curl, Postman or other servers. It is not authentication.
- In dev you barely notice it: Vite proxies `/api` to port 8081 (`frontend/vite.config.js`), so the browser sees one origin.

| | Protects against | Mechanism |
|---|---|---|
| CSRF defenses (`SameSite`, CSRF token) | Other sites **performing actions** as you | Don't send / require a secret the attacker can't read |
| CORS | Other sites **reading responses** | Browser blocks JS from reading responses without permission |
| HttpOnly cookie | **XSS stealing** the cookie | JS can't read the cookie |

---

## 7. Where the token lives in the browser, and revocation

`frontend/src/api.js` keeps the token in `localStorage` and adds `Authorization: Bearer ...` to every call.

| Storage | Survives reload | CSRF | XSS |
|---|---|---|---|
| `localStorage` + header (**used now**) | Yes | Not exposed | **Exposed:** injected JS can read it |
| HttpOnly cookie | Yes | **Exposed** (needs SameSite/CSRF token) | Protected from reading |
| JS memory only | No (lost on reload) | Not exposed | Harder to steal but not immune |

It's a trade between XSS exposure and CSRF exposure. For learning, `localStorage` is the clearest
option. Mitigate XSS by never using `dangerouslySetInnerHTML` (React escapes by default) and adding
a Content-Security-Policy header in production.

**Handling expiry/revocation in the UI.** `api()` clears the token and fires an `auth:logout`
event whenever an authenticated request gets a 401; `App.jsx` listens and shows the login form.

**Closing the staleness gap with `token_version`.** A JWT can't be revoked, but we can make the
server *refuse* certain tokens:

- `users.token_version` is copied into the token as `ver` at login.
- `UserService.getCurrentUser` loads the user and rejects the token (401) if the user is
  disabled **or** `ver != users.token_version`.
- To log a user out everywhere (password change, ban, role change), bump `token_version`.

The trade-off is the heart of system design here: checking the DB on *every* request gives instant revocation but
gives up statelessness. We pay that DB cost only on endpoints that call `getCurrentUser`
(and on admin endpoints once you build them). At scale you'd cache the version in Redis.

---

## 8. Layered architecture: where each kind of logic goes

```
controller/   HTTP in/out only        AuthController, UserController
service/      business rules          AuthService, JwtService, UserService
repository/   database access         UserRepository
model/        table <-> class          User, Role
dto/          JSON shapes in/out       RegisterRequest, LoginRequest, AuthResponse, UserResponse, ErrorResponse
config/       wiring + settings        SecurityConfig, JwtConfig, AuthProperties, AdminSeeder
exception/    errors -> JSON           *Exception, GlobalExceptionHandler
```

Dependencies point one way: controller -> service -> repository -> database.

| Question | Answer |
|---|---|
| Where does "is the email taken?" go? | `AuthService` (a business rule) |
| Where does the SQL go? | `UserRepository` (Spring Data writes it from the method name) |
| Where is the JSON validated? | The DTO annotations (`@Email`, `@Size`...), triggered by `@Valid` in the controller |
| Where is a 409/401/403 chosen? | `GlobalExceptionHandler` (services just `throw`) |
| Why DTOs, not entities, in responses? | An entity has `passwordHash`; `UserResponse` doesn't, so it cannot leak |

**Dependency injection.** Classes declare what they need in their constructor
(`AuthService(UserRepository, PasswordEncoder, JwtService)`); Spring builds and wires them
(the "Inversion of Control" container). Annotations `@Service`, `@RestController`, `@Component`,
`@Configuration` + `@Bean` register objects. Constructor injection (not `@Autowired` fields)
makes dependencies explicit and testable.

---

## 9. The database side: Flyway, JPA, transactions

**Flyway** versions the schema. `V2__create_users.sql` and `V3__add_owner_to_urls.sql` run once, in
order, on startup (recorded in `flyway_schema_history`). Never edit a migration that has run;
add a new `V4__...`. Hibernate runs with `ddl-auto: validate`, so it only *checks* that `User`
matches the table and fails fast if not.

**Entity mapping** (`model/User.java`): `@Entity @Table(name="users")`, `@Id` +
`GenerationType.IDENTITY` (Postgres `BIGSERIAL`), `@Enumerated(EnumType.STRING)` so roles are
stored as text (`ORDINAL` would break if you reorder the enum).

**Case-insensitive unique email.** The index `uq_users_email ON users (lower(email))` makes the
*database* enforce uniqueness regardless of case. We also lowercase in code (`normalizeEmail`) so
lookups hit the index.

**Race condition handled.** Two simultaneous registrations of the same email can both pass the
`existsByEmail` check. The unique index lets only one `INSERT` win; the loser gets a
`DataIntegrityViolationException`, which `AuthService.register` converts into the same 409. Lesson:
**an application-level check alone isn't enough; the database constraint is the real guarantee.**
(`saveAndFlush` forces the INSERT immediately so the error happens inside our `try`.)

**`@Transactional`.** All DB work in the annotated method commits or rolls back together. In `login`,
`user.setLastLoginAt(...)` isn't followed by `save()`: inside a transaction, JPA's **dirty checking**
notices the change and issues the `UPDATE` at commit. `UserService.getCurrentUser` is
`@Transactional(readOnly = true)`, a hint that it only reads.

**`open-in-view: false`** (in `application.yml`) stops lazy loading leaking into the web layer, a good
habit to explain in interviews.

---

## 10. Security details worth being able to explain

**User enumeration.** If login says "no such email" vs "wrong password", an attacker learns which
emails are registered. So both return the same `401 INVALID_CREDENTIALS`.
(`register` does return 409 for an existing email: a conscious trade-off without email verification.)

**Timing attack.** Even with identical messages, response *time* can leak the truth: skipping BCrypt
for unknown emails answers in about 1 ms, versus about 250 ms for a wrong password. `AuthService.login` therefore always runs
`passwordEncoder.matches` and uses a precomputed `dummyHash` when the user doesn't exist.
`AuthIntegrationTest.login_wrongPassword_and_unknownEmail_returnTheSame401` checks the identical response.

**Disabled account order.** The 403 `ACCOUNT_DISABLED` is only returned *after* the password
verified. A wrong password on a banned account still gets 401, so you can't probe for banned users.

**Fail-safe defaults.** Deny-by-default URL rules, a weak secret stops startup, and the admin
seeder never overwrites an existing admin.

**Roles.** `AdminSeeder` creates the first ADMIN from env vars at startup, because the public
endpoint only ever creates `USER`s. (If register accepted a `role` field, anyone could make
themselves admin: *mass assignment*. `RegisterRequest` simply has no such field.)

**Not done yet (known gaps):** login rate limiting / brute-force protection, email verification,
password reset, refresh tokens. Each is a good next feature and a common interview topic.

---

## 11. Error handling

Controllers never contain try/catch. Services throw meaningful exceptions; one class maps them:

| Exception | HTTP | `error` code |
|---|---|---|
| validation failed (`@Valid`) | 400 | `VALIDATION_FAILED` + per-field `fields` map |
| malformed JSON | 400 | `MALFORMED_REQUEST` |
| `InvalidCredentialsException` | 401 | `INVALID_CREDENTIALS` |
| `InvalidTokenException` | 401 | `INVALID_TOKEN` |
| `AccountDisabledException` | 403 | `ACCOUNT_DISABLED` |
| `EmailAlreadyExistsException` | 409 | `EMAIL_ALREADY_EXISTS` |
| no/invalid token (security filter) | 401 | `UNAUTHORIZED` |
| wrong role (security filter) | 403 | `FORBIDDEN` |

All share one shape `{status, error, message, fields}`, so the frontend handles errors in one way
(`ApiError` in `api.js`, field errors shown under inputs in `AuthPage.jsx`).

Why two places? Exceptions thrown **inside a controller** reach `@RestControllerAdvice`. Failures
in the **security filter chain** happen *before* any controller, so they are handled by the entry
point / denied handler in `SecurityConfig`.

---

## 12. Testing strategy

`backend/src/test/.../AuthIntegrationTest.java` starts the **whole app** on a random port against a **real
PostgreSQL** in a throwaway Docker container (**Testcontainers**) and calls it over HTTP. Why not H2 or mocks?
Our schema uses Postgres-specific things (`lower(email)` index, `TIMESTAMPTZ`, `BIGSERIAL`). Testing on a
different database would hide real bugs.

| Test | Proves |
|---|---|
| register, duplicate (any case), weak password, bad email, >72 bytes | Validation + unique rule |
| login ok / wrong password / unknown email / case-insensitive | Credentials logic + identical errors |
| disabled user | 403 only with the right password |
| no token / tampered / expired / wrong secret | The decoder rejects bad tokens |
| banned user, bumped `token_version` | The staleness gap is closed on `/me` |
| USER vs admin route; seeded admin | Role-based authorization |

To test an **expired** token we sign one ourselves with a past `exp`. To test a **forged** token we sign
with a different secret. Writing tests like these is how you learn what the filter really enforces.

---

## 13. Frontend flow (`frontend/src`)

| File | Role |
|---|---|
| `api.js` | Fetch wrapper: adds the Bearer header, parses errors into `ApiError`, clears the token and fires `auth:logout` on a 401 |
| `AuthPage.jsx` | Login/register form; shows field errors from the backend |
| `App.jsx` | On load, if a token exists call `/users/me` to restore the session; shows login or the "welcome" screen |

A page reload keeps you logged in only because the token is in `localStorage`. This is also
the trade-off from section 7.

---

## 14. Interview cheat sheet

1. **Explain your auth flow end to end.** Sections 1, 3, 5.
2. **Why BCrypt?** Slow, salted, adjustable cost (section 2).
3. **JWT vs sessions?** Stateless/scalable vs hard to revoke (section 4).
4. **How do you revoke a JWT?** Short TTL + refresh token, denylist, or token version (sections 4, 7).
5. **Is the JWT payload secret?** No, it's signed, not encrypted (section 3).
6. **CSRF vs XSS vs CORS?** Section 6, and the table in section 7.
7. **Why disable CSRF here?** Credentials aren't auto-attached by the browser (section 6).
8. **401 vs 403?** Unknown identity vs insufficient permission (section 5).
9. **How do you prevent user enumeration and timing attacks?** Section 10.
10. **How do you stop two users registering the same email at once?** DB unique index + catch the violation (section 9).
11. **What does `@Transactional` do? What is dirty checking?** Section 9.
12. **Why DTOs instead of entities?** Don't leak `passwordHash`; decouple API from schema (section 8).
13. **Why Flyway? What does `ddl-auto: validate` do?** Section 9.
14. **How would you scale this?** JWT verification needs no shared state, so add instances behind a load balancer; cache token versions in Redis; rate limit in Redis; read replicas later (`auth-plan.md` section 9).

---

## 15. Exercises (in order of value)

1. Decode your token on jwt.io, change `role` to `ADMIN`, and call `/api/admin/users`. Watch the signature check fail (401).
2. Bump `token_version` by hand in `psql` and call `/api/users/me` with your old token.
3. Set `JWT_ACCESS_TTL=30s`, log in, wait, and watch the UI fall back to the login form.
4. Add login rate limiting (Bucket4j, 5 attempts/minute per IP + email).
5. Build `/api/urls` with `owner_id` from the token and ownership checks on delete (the `V3` column is ready).
6. Implement `PATCH /api/admin/users/{id}` to ban a user and bump their `token_version`.
7. Upgrade to **refresh tokens** (`auth-plan.md` section 8): 15-minute access token, rotating refresh token in an HttpOnly cookie, reuse detection. Then add CSRF protection for that cookie.
