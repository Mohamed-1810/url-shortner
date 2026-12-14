# URL Shortener: Step-by-Step Learning Guide

Build a production-style URL shortener with **Spring Boot, PostgreSQL, and Redis**, and learn the system design behind it.

- **Time:** about 7–10 days at 1–2 hours a day
- **You will learn:** Spring Boot, dependency injection, REST API design, Spring Data JPA, PostgreSQL schema and indexes, Flyway migrations, Redis caching and rate limiting, exception handling, testing with JUnit, Mockito and Testcontainers, Docker, load testing, and system design trade-offs
- **Rule:** commit to GitHub after every step

---

## Contents

1. [Requirements](#1-requirements)
2. [Capacity estimates](#2-capacity-estimates)
3. [API design](#3-api-design)
4. [Short code generation](#4-short-code-generation)
5. [Data model](#5-data-model)
6. [Architecture](#6-architecture)
7. [Project structure](#7-project-structure)
8. [Step-by-step build](#8-step-by-step-build)
9. [System design deep dive](#9-system-design-deep-dive-interview-prep)
10. [Resume bullets](#10-resume-bullets-after-you-build-it)
11. [Resources](#11-resources)
12. [Final checklist](#12-final-checklist)

---

## 1. Requirements

Always start a system design by writing requirements. Interviewers expect this first.

**Functional requirements**
- Create a short URL from a long URL
- Redirect a short URL to the original long URL
- Optional expiry date per link
- Click count and basic stats per link
- Rate-limit link creation to prevent abuse

**Non-functional requirements**
- Redirects must be fast (low latency), because they are the most frequent operation
- Short codes must be unique (no two links share a code)
- The service should stay available if the cache goes down (fall back to the database)
- Read-heavy: far more redirects than link creations

---

## 2. Capacity estimates

Back-of-the-envelope maths helps you choose the right design. Assume:

| Metric | Assumption | Result |
|---|---|---|
| New links | 100,000 per day | about 1.2 writes per second |
| Redirects | 10× reads per write (1M per day) | about 12 reads per second on average |
| Peak traffic | 10× average | about 120 reads per second |
| Row size | about 500 bytes | — |
| Storage for 5 years | 100K × 365 × 5 = 182.5M rows | about 91 GB |

**What this tells you:** a single PostgreSQL instance can handle this storage and write load. The read path benefits most from caching, which is why we add Redis.

---

## 3. API design

| Method | Path | Purpose | Success response |
|---|---|---|---|
| `POST` | `/api/urls` | Create a short link | `201 Created` with the short code and URL |
| `GET` | `/{code}` | Redirect to the long URL | `302 Found` with a `Location` header |
| `GET` | `/api/urls/{code}/stats` | Get link details and click count | `200 OK` |
| `DELETE` | `/api/urls/{code}` | Delete a link | `204 No Content` |

**Create request**
```json
{
  "longUrl": "https://example.com/some/very/long/path",
  "expiresAt": "2026-12-31T23:59:59Z"
}
```

**Create response**
```json
{
  "shortCode": "q0U",
  "shortUrl": "http://localhost:8081/q0U",
  "longUrl": "https://example.com/some/very/long/path",
  "expiresAt": "2026-12-31T23:59:59Z"
}
```

**Error responses**

| Status | When |
|---|---|
| `400 Bad Request` | Invalid or missing URL |
| `404 Not Found` | Short code does not exist |
| `410 Gone` | Link has expired |
| `429 Too Many Requests` | Rate limit exceeded |

### Design decision: 301 or 302 redirect?

| | 301 Moved Permanently | 302 Found |
|---|---|---|
| Browser caching | Browser caches it and skips your server next time | Browser asks your server every time |
| Server load | Lower | Higher |
| Click analytics | Lost after the first visit | Every click is counted |

We use **302** because we want click counts. Be ready to explain this trade-off in interviews.

---

## 4. Short code generation

This is the core design problem. There are three common approaches:

| Approach | How it works | Pros | Cons |
|---|---|---|---|
| Hash the URL | MD5 or SHA-256 the long URL, take the first 7 characters | Same URL gives the same code | Collisions are possible and must be handled |
| Random string | Generate 7 random characters, retry on collision | Unpredictable codes | Needs a database check on every create |
| **Counter + Base62** | Take a unique database ID and convert it to Base62 | **No collisions, ever** | Codes are sequential and guessable |

We use **Counter + Base62**.

**What is Base62?** It uses 62 characters (`0-9`, `a-z`, `A-Z`) to represent a number, the same way decimal uses 10 digits. A 7-character Base62 code gives 62⁷ ≈ **3.5 trillion** unique codes.

**Example:** ID `100000` becomes `q0U` in Base62.

**Guessable codes:** sequential codes let someone guess other links. This is acceptable for a learning project. In the deep dive section, you'll learn how to fix it.

---

## 5. Data model

```mermaid
erDiagram
  URLS {
    bigint id PK
    varchar short_code UK
    text long_url
    timestamptz created_at
    timestamptz expires_at
    bigint click_count
  }
```

**Why each choice matters**
- `id` comes from a PostgreSQL **sequence**, so it's unique even with many app instances
- `short_code` has a **UNIQUE constraint**, which also creates an **index**. Every redirect searches by short code, so this index is what keeps lookups fast.
- `long_url` is `TEXT` because URLs can be very long
- `expires_at` is nullable, since links without an expiry never expire
- `click_count` is updated with an atomic SQL increment so concurrent clicks are never lost

---

## 6. Architecture

### High-level view

```mermaid
flowchart LR
  Client[Browser or Postman] --> API[Spring Boot app]
  API --> Redis[(Redis<br/>cache + rate limit)]
  API --> DB[(PostgreSQL<br/>source of truth)]
```

- **PostgreSQL** is the source of truth. All links are stored here permanently.
- **Redis** sits in front for fast redirects and rate limiting. If Redis loses its data, nothing is lost, because the database still has everything.

### Create flow

```mermaid
sequenceDiagram
  participant C as Client
  participant A as Spring Boot
  participant R as Redis
  participant D as PostgreSQL
  C->>A: POST /api/urls
  A->>R: INCR rate:{ip}
  R-->>A: count
  alt count > limit
    A-->>C: 429 Too Many Requests
  else allowed
    A->>D: SELECT nextval('urls_id_seq')
    D-->>A: 100000
    A->>A: Base62 encode → "q0U"
    A->>D: INSERT INTO urls
    A-->>C: 201 Created
  end
```

### Redirect flow (cache-aside pattern)

```mermaid
sequenceDiagram
  participant C as Client
  participant A as Spring Boot
  participant R as Redis
  participant D as PostgreSQL
  C->>A: GET /q0U
  A->>R: GET url:q0U
  alt cache hit
    R-->>A: long URL
  else cache miss
    A->>D: SELECT by short_code
    D-->>A: row
    A->>R: SET url:q0U (with TTL)
  end
  A->>D: UPDATE click_count + 1
  A-->>C: 302 Found
```

**Cache-aside** means the app checks the cache first and, on a miss, loads from the database and fills the cache. It's the most common caching pattern in backend systems.

### Layered design inside the app

```mermaid
flowchart TB
  Controller[Controller<br/>HTTP in and out] --> Service[Service<br/>business logic]
  Service --> Repository[Repository<br/>database access]
  Service --> Cache[Redis template<br/>cache access]
```

Each layer has one job. Controllers never talk to the database directly. This makes the code easier to test and change.

---

## 7. Project structure

```
url-shortener/
├── docker-compose.yml
├── Dockerfile
├── pom.xml
├── README.md
└── src/
    ├── main/
    │   ├── java/com/mohamed/urlshortener/
    │   │   ├── UrlShortenerApplication.java
    │   │   ├── controller/UrlController.java
    │   │   ├── service/UrlService.java
    │   │   ├── service/RateLimiter.java
    │   │   ├── util/Base62.java
    │   │   ├── repository/UrlRepository.java
    │   │   ├── model/Url.java
    │   │   ├── dto/CreateUrlRequest.java
    │   │   ├── dto/UrlResponse.java
    │   │   └── exception/
    │   │       ├── GlobalExceptionHandler.java
    │   │       ├── UrlNotFoundException.java
    │   │       ├── UrlExpiredException.java
    │   │       └── RateLimitExceededException.java
    │   └── resources/
    │       ├── application.yml
    │       └── db/migration/V1__create_urls.sql
    └── test/java/com/mohamed/urlshortener/
        ├── util/Base62Test.java
        ├── service/UrlServiceTest.java
        └── UrlShortenerIntegrationTest.java
```

---

## 8. Step-by-step build

Each step has four parts: **Learn** (concepts), **Build** (what to code), **Done when** (how to check), and **Interview angle** (what to be ready to explain).

---

### Step 1: Project setup and first endpoint

**Learn**
- **Spring vs Spring Boot:** Spring is the framework. Spring Boot adds auto-configuration, starter dependencies and an embedded Tomcat server, so you can run an app with no XML setup.
- **IoC and dependency injection:** Spring creates your objects (beans) and passes them to the classes that need them. At Zoho with Servlets, you create and wire objects yourself; Spring does this for you.
- **Annotations:** `@SpringBootApplication`, `@RestController`, `@GetMapping`, `@Service`

**Build**
1. Install JDK 21 or newer, IntelliJ IDEA Community, Docker Desktop, Postman and Git.
2. Go to start.spring.io and choose Maven, Java 21 and the latest stable Spring Boot version.
3. Add dependencies: **Spring Web**, **Validation**, **Spring Boot DevTools**, **Spring Data JPA**, **PostgreSQL Driver**, **Flyway Migration**, **Spring Data Redis**, **Spring Boot Actuator**, **Testcontainers**.
4. Before Step 2, the app won't start because JPA expects a database. To test Step 1 alone, temporarily add this to `application.yml`:
   ```yaml
   spring:
     autoconfigure:
       exclude: org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration
   ```
   Remove it in Step 2.
5. Write a test endpoint:
   ```java
   @RestController
   public class HealthController {
       @GetMapping("/hello")
       public String hello() { return "URL shortener is running"; }
   }
   ```
6. Run `./mvnw spring-boot:run` and open `http://localhost:8081/hello`.

**Done when:** the browser shows "URL shortener is running".

**Interview angle:** explain what dependency injection is and why constructor injection is preferred over field injection (it makes dependencies explicit, allows `final` fields, and makes unit testing easy).

---

### Step 2: Run PostgreSQL and Redis in Docker

**Learn**
- **Docker containers:** run databases on your machine without installing them
- **docker-compose:** start several containers with one command
- **Spring configuration:** `application.yml` holds connection settings

**Build**

`docker-compose.yml`:
```yaml
services:
  postgres:
    image: postgres:16
    environment:
      POSTGRES_DB: urlshortener
      POSTGRES_USER: app
      POSTGRES_PASSWORD: app
    ports:
      - "5432:5432"
  redis:
    image: redis:7
    ports:
      - "6379:6379"
```

`src/main/resources/application.yml`:
```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/urlshortener
    username: app
    password: app
  jpa:
    hibernate:
      ddl-auto: validate
    open-in-view: false
  data:
    redis:
      host: localhost
      port: 6379

app:
  base-url: http://localhost:8081
  cache-ttl-hours: 24
  rate-limit-per-minute: 10
```

Run `docker compose up -d`. Remove the temporary `exclude` setting from Step 1.

**Done when:** `docker ps` shows both containers running and the app starts without connection errors.

**Interview angle:** why `ddl-auto: validate` instead of `update`? In production you never let Hibernate change the schema automatically. Migrations (next step) do it in a controlled, versioned way.

---

### Step 3: Create the schema with Flyway

**Learn**
- **Database migrations:** versioned SQL files that build your schema step by step, like Git for your database
- **Sequences:** PostgreSQL objects that hand out unique, increasing numbers safely, even to many app instances at once
- **Indexes:** data structures (usually B-trees) that make lookups fast instead of scanning every row

**Build**

`src/main/resources/db/migration/V1__create_urls.sql`:
```sql
CREATE SEQUENCE urls_id_seq START WITH 100000;

CREATE TABLE urls (
    id          BIGINT PRIMARY KEY,
    short_code  VARCHAR(10) NOT NULL UNIQUE,
    long_url    TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ,
    click_count BIGINT NOT NULL DEFAULT 0
);
```

The sequence starts at 100,000 so the first codes are 3 characters instead of 1.

Restart the app. Flyway runs the file automatically.

**Troubleshooting:** if you see an "Unsupported Database: PostgreSQL" error, add the `flyway-database-postgresql` dependency to `pom.xml`. Newer Flyway versions need it.

**Done when:** connect to the database and run `\d urls`:
```bash
docker exec -it <postgres-container-name> psql -U app -d urlshortener
```
You should see the table and a unique index on `short_code`.

**Interview angle:** run `EXPLAIN ANALYZE SELECT * FROM urls WHERE short_code = 'q0U';` after inserting some rows. You'll see "Index Scan" instead of "Seq Scan". Explain what that means.

---

### Step 4: Entity and repository with Spring Data JPA

**Learn**
- **JPA and Hibernate:** map Java classes to database tables
- **Repositories:** Spring generates database code from method names like `findByShortCode`
- **Native queries and `@Modifying`:** for custom SQL such as reading a sequence or atomic updates

**Build**

`model/Url.java`:
```java
@Entity
@Table(name = "urls")
public class Url {
    @Id
    private Long id;
    private String shortCode;
    private String longUrl;
    private Instant createdAt;
    private Instant expiresAt;
    private long clickCount;

    protected Url() {}

    public Url(Long id, String shortCode, String longUrl, Instant expiresAt) {
        this.id = id;
        this.shortCode = shortCode;
        this.longUrl = longUrl;
        this.createdAt = Instant.now();
        this.expiresAt = expiresAt;
    }

    public boolean isExpired() {
        return expiresAt != null && Instant.now().isAfter(expiresAt);
    }

    // getters
}
```

Spring Boot automatically maps `shortCode` to `short_code`, so no `@Column` names are needed.

`repository/UrlRepository.java`:
```java
public interface UrlRepository extends JpaRepository<Url, Long> {

    Optional<Url> findByShortCode(String shortCode);

    @Query(value = "SELECT nextval('urls_id_seq')", nativeQuery = true)
    long nextId();

    @Modifying
    @Query("UPDATE Url u SET u.clickCount = u.clickCount + 1 WHERE u.shortCode = :code")
    int incrementClicks(@Param("code") String code);
}
```

**Done when:** the app starts with `ddl-auto: validate` and no schema errors. That proves your entity matches the table.

**Interview angle:** why use `UPDATE ... SET click_count = click_count + 1` instead of loading the row, adding 1 in Java and saving? With two simultaneous clicks, the Java approach can lose one (a race condition). The SQL increment is atomic.

**Learning note:** because `id` is set manually, `save()` runs a `SELECT` before the `INSERT`. It works, but it's an extra query. Later, look up the `Persistable` interface to remove it.

---

### Step 5: Base62 encoder and the create endpoint

**Learn**
- **Base conversion:** the same maths as converting decimal to binary, but with 62 symbols
- **DTOs:** separate request and response classes so your database entity isn't exposed directly
- **Bean Validation:** `@Valid`, `@NotBlank`, `@URL`

**Build**

`util/Base62.java`:
```java
public final class Base62 {
    private static final String ALPHABET =
        "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private Base62() {}

    public static String encode(long value) {
        if (value == 0) return "0";
        StringBuilder sb = new StringBuilder();
        while (value > 0) {
            sb.append(ALPHABET.charAt((int) (value % 62)));
            value /= 62;
        }
        return sb.reverse().toString();
    }
}
```

`dto/CreateUrlRequest.java` and `dto/UrlResponse.java`:
```java
public record CreateUrlRequest(
    @NotBlank @URL String longUrl,
    Instant expiresAt
) {}

public record UrlResponse(String shortCode, String shortUrl, String longUrl, Instant expiresAt) {}
```
`@URL` comes from `org.hibernate.validator.constraints.URL`.

`service/UrlService.java` (create part):
```java
@Service
public class UrlService {
    private final UrlRepository repository;
    private final StringRedisTemplate redis;

    public UrlService(UrlRepository repository, StringRedisTemplate redis) {
        this.repository = repository;
        this.redis = redis;
    }

    @Transactional
    public Url create(CreateUrlRequest request) {
        long id = repository.nextId();
        Url url = new Url(id, Base62.encode(id), request.longUrl(), request.expiresAt());
        return repository.save(url);
    }
}
```

`controller/UrlController.java` (create part):
```java
@RestController
public class UrlController {
    private final UrlService service;
    private final String baseUrl;

    public UrlController(UrlService service, @Value("${app.base-url}") String baseUrl) {
        this.service = service;
        this.baseUrl = baseUrl;
    }

    @PostMapping("/api/urls")
    public ResponseEntity<UrlResponse> create(@Valid @RequestBody CreateUrlRequest request) {
        Url url = service.create(request);
        UrlResponse body = new UrlResponse(url.getShortCode(),
            baseUrl + "/" + url.getShortCode(), url.getLongUrl(), url.getExpiresAt());
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }
}
```

**Done when:** a Postman `POST /api/urls` returns `201` with a short code, and an invalid URL returns `400`.

**Interview angle:** what does `@Transactional` do? It wraps the method in a database transaction, so either everything succeeds or everything rolls back.

---

### Step 6: Redirect endpoint and error handling

**Learn**
- **HTTP redirects:** status `302` plus a `Location` header
- **Custom exceptions** for each error case
- **`@RestControllerAdvice`:** one central place that turns exceptions into clean HTTP responses
- **`ProblemDetail`:** Spring's standard error format (RFC 7807)

**Build**

Add to `UrlController`:
```java
@GetMapping("/{code}")
public ResponseEntity<Void> redirect(@PathVariable String code) {
    String target = service.resolve(code);
    return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
}
```

Add a first version of `resolve` to `UrlService` (database only, no cache yet):
```java
@Transactional
public String resolve(String code) {
    Url url = repository.findByShortCode(code)
        .orElseThrow(() -> new UrlNotFoundException(code));
    if (url.isExpired()) throw new UrlExpiredException(code);
    repository.incrementClicks(code);
    return url.getLongUrl();
}
```

Create the exceptions:
```java
public class UrlNotFoundException extends RuntimeException {
    public UrlNotFoundException(String code) { super("Short code not found: " + code); }
}
```
Do the same for `UrlExpiredException` and `RateLimitExceededException`.

`exception/GlobalExceptionHandler.java`:
```java
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(UrlNotFoundException.class)
    ProblemDetail notFound(UrlNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(UrlExpiredException.class)
    ProblemDetail expired(UrlExpiredException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GONE, e.getMessage());
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ProblemDetail tooMany(RateLimitExceededException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
    }
}
```

**Done when:** opening `http://localhost:8081/{your-code}` in a browser takes you to the long URL. Unknown codes return `404`, expired links return `410`.

**Interview angle:** why doesn't `/{code}` clash with `/api/urls`? Path variables match a single segment, and `/api/urls` has two segments.

---

### Step 7: Add Redis caching (cache-aside)

**Learn**
- **Why cache:** redirects are read-heavy, and memory is much faster than disk
- **Cache-aside:** check the cache, on a miss load from the database, then fill the cache
- **TTL (time to live):** cached entries expire automatically
- **Cache invalidation:** removing entries when data changes, famously one of the hard problems in computing

**Build**

Replace `resolve` in `UrlService`:
```java
@Transactional
public String resolve(String code) {
    String key = "url:" + code;
    String cached = redis.opsForValue().get(key);
    if (cached == null) {
        Url url = repository.findByShortCode(code)
            .orElseThrow(() -> new UrlNotFoundException(code));
        if (url.isExpired()) throw new UrlExpiredException(code);
        cached = url.getLongUrl();
        redis.opsForValue().set(key, cached, cacheTtl(url));
    }
    repository.incrementClicks(code);
    return cached;
}

private Duration cacheTtl(Url url) {
    Duration max = Duration.ofHours(24);
    if (url.getExpiresAt() == null) return max;
    Duration untilExpiry = Duration.between(Instant.now(), url.getExpiresAt());
    return untilExpiry.compareTo(max) < 0 ? untilExpiry : max;
}
```

The TTL never outlives the link's own expiry, so the cache can't keep serving an expired link.

Add delete with cache invalidation:
```java
@Transactional
public void delete(String code) {
    Url url = repository.findByShortCode(code)
        .orElseThrow(() -> new UrlNotFoundException(code));
    repository.delete(url);
    redis.delete("url:" + code);
}
```

**Done when:** after one redirect, `docker exec -it <redis-container-name> redis-cli GET url:<code>` shows the long URL.

**Interview angle**
- What happens if Redis goes down? Wrap Redis calls in try/catch and fall back to the database, so the service stays available. Add this as an improvement.
- What if one link goes viral (a "hot key")? Caching handles it well, since every request hits the same cached entry.

---

### Step 8: Stats endpoint

**Learn:** read-only endpoints and returning data without exposing your entity.

**Build**
```java
public record UrlStats(String shortCode, String longUrl, long clickCount,
                       Instant createdAt, Instant expiresAt) {}
```
Add `GET /api/urls/{code}/stats` that loads the row and returns a `UrlStats`.

**Done when:** click a link 5 times, then the stats endpoint shows `clickCount: 5`.

**Interview angle:** updating the database on every click becomes a bottleneck at high traffic. The fix: count clicks in Redis with `INCR` and write them to PostgreSQL in batches every minute using `@Scheduled`. This trades a little accuracy for much less database load. Try it as a stretch goal; it also teaches scheduling and background threads.

---

### Step 9: Rate limiting with Redis

**Learn**
- **Why rate limit:** stop one user from creating millions of links
- **Fixed-window algorithm:** count requests per user per minute
- **Atomic operations:** Redis `INCR` is atomic, so concurrent requests are counted correctly

**Build**

`service/RateLimiter.java`:
```java
@Service
public class RateLimiter {
    private final StringRedisTemplate redis;
    private final int limit;

    public RateLimiter(StringRedisTemplate redis,
                       @Value("${app.rate-limit-per-minute}") int limit) {
        this.redis = redis;
        this.limit = limit;
    }

    public void check(String clientId) {
        String key = "rate:" + clientId;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1) redis.expire(key, Duration.ofMinutes(1));
        if (count != null && count > limit) throw new RateLimitExceededException();
    }
}
```

In the controller's create method, call `rateLimiter.check(request.getRemoteAddr())` first. Add `HttpServletRequest request` as a method parameter (rename your request body parameter to `body`).

**Done when:** the 11th create request within a minute returns `429`.

**Interview angle**
- **There's a subtle bug:** if the app crashes between `INCR` and `EXPIRE`, the key never expires and the user is blocked forever. The fix is to do both atomically, using a Lua script or a single command. Explain this and you'll impress interviewers.
- Fixed window allows bursts at window edges (10 requests at 0:59 and 10 at 1:01). Sliding window and token bucket algorithms fix this.

---

### Step 10: Testing

**Learn**
- **Unit tests (JUnit 5):** test one class in isolation
- **Mocking (Mockito):** replace dependencies with fakes
- **Integration tests (Testcontainers):** run real PostgreSQL and Redis in Docker during tests
- **MockMvc:** test controllers without starting a real server

**Build**

`util/Base62Test.java`:
```java
class Base62Test {
    @Test
    void encodesKnownValues() {
        assertEquals("0", Base62.encode(0));
        assertEquals("Z", Base62.encode(61));
        assertEquals("10", Base62.encode(62));
    }
}
```

`service/UrlServiceTest.java`: mock `UrlRepository` and `StringRedisTemplate`, then test that:
- a cache hit never calls the repository
- a cache miss loads from the repository and fills the cache
- an unknown code throws `UrlNotFoundException`
- an expired link throws `UrlExpiredException`

`UrlShortenerIntegrationTest.java`:
```java
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class UrlShortenerIntegrationTest {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @Container @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7").withExposedPorts(6379);

    @Autowired MockMvc mockMvc;

    // Test: create a link, then GET /{code} returns 302 with the right Location header
}
```

`@ServiceConnection` tells Spring Boot to connect to the test containers automatically.

**Done when:** `./mvnw test` passes with all unit and integration tests green.

**Interview angle:** explain the difference between unit and integration tests, and why Testcontainers is better than an in-memory database like H2 (it tests against the real database you use in production).

---

### Step 11: Measure performance (this gives you resume numbers)

**Learn**
- **Spring Boot Actuator:** health and metrics endpoints
- **Load testing with k6:** simulate many users at once
- **Latency percentiles:** p95 means 95% of requests were faster than this value. It matters more than the average.

**Build**

Enable Actuator in `application.yml`:
```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,metrics
```

Install k6 and create `load-test.js`:
```javascript
import http from 'k6/http';

export const options = { vus: 50, duration: '30s' };

export default function () {
  http.get('http://localhost:8081/YOUR_CODE', { redirects: 0 });
}
```

Run it twice:
1. With caching disabled (temporarily skip the Redis lookup)
2. With caching enabled

Run `k6 run load-test.js` and write down **requests per second** and **p95 latency** for each.

**Done when:** you have real before-and-after numbers in your README.

**Interview angle:** explain why the cached version is faster and what the bottleneck is in each case.

---

### Step 12: Small React frontend (optional, you already know React)

**Build**
- A form to paste a long URL and an optional expiry date
- Show the short URL with a copy button
- A stats view that shows the click count
- Handle `400` and `429` errors with clear messages

You'll need to allow requests from the React dev server. Add a CORS configuration in Spring Boot, or use a proxy in Vite. Look up both and pick one.

**Done when:** you can create and use links entirely from the UI.

---

### Step 13: Dockerize the app and write the README

**Learn**
- **Multi-stage Docker builds:** build with the full JDK, run with a smaller JRE image
- **Environment variables:** override `application.yml` settings inside containers

**Build**

`Dockerfile`:
```dockerfile
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY . .
RUN ./mvnw -q package -DskipTests

FROM eclipse-temurin:21-jre
COPY --from=build /app/target/*.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
```

Add the app to `docker-compose.yml`:
```yaml
  app:
    build: .
    ports:
      - "8081:8081"
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/urlshortener
      SPRING_DATA_REDIS_HOST: redis
    depends_on:
      - postgres
      - redis
```

Inside Docker, containers reach each other by service name (`postgres`, `redis`), not `localhost`.

Write `README.md` with:
- What the project does
- The architecture diagram from section 6
- How to run it (`docker compose up`)
- API endpoints table
- Your load test results
- Design decisions: Base62, 302 vs 301, cache-aside, rate limiting

**Done when:** someone can clone your repository, run `docker compose up --build`, and use the app.

---

## 9. System design deep dive (interview prep)

Once your project works, practice answering these. They come up in almost every URL shortener interview.

**1. How do you scale reads to 100,000 per second?**
Add more app instances behind a load balancer (the app is stateless, so this is easy). Use a Redis cluster. Add PostgreSQL read replicas for cache misses.

**2. How do you generate unique IDs across many servers?**
A single database sequence becomes a bottleneck. Options:
- **Range allocation:** each server reserves a block of 1,000 IDs at a time
- **Snowflake IDs:** combine a timestamp, machine ID and counter into one 64-bit number

**3. How do you make codes unguessable?**
Shuffle the Base62 alphabet with a secret order, or apply a reversible bit-mixing function to the ID before encoding. Codes stay unique but stop looking sequential.

**4. How do you shard the database when it outgrows one machine?**
Shard by `short_code` using a hash, so lookups go straight to the right shard.

**5. How do you handle detailed analytics (country, device, time)?**
Don't write analytics in the redirect path. Publish a "link clicked" event to **Kafka** and let a separate consumer store analytics. This keeps redirects fast. (You'll build exactly this in the help desk project.)

**6. How do you stop abuse?**
Rate limiting (built), blocking known malicious domains, and checking URLs against a safe-browsing service.

**7. What happens if Redis fails?**
The app falls back to PostgreSQL. Latency increases, but the service stays up. Redis is a performance layer, not the source of truth.

---

## 10. Resume bullets (after you build it)

**Only add these once the project is built and on GitHub. Replace the brackets with your real numbers from Step 11.**

**URL Shortener** | Java, Spring Boot, PostgreSQL, Redis, Docker
- Built a URL shortening service with Spring Boot REST APIs, generating collision-free short codes using Base62 encoding over PostgreSQL sequences
- Reduced redirect p95 latency from [X]ms to [Y]ms with Redis cache-aside caching, load tested at [Z] requests per second using k6
- Implemented Redis-based rate limiting, Flyway migrations, and Testcontainers integration tests, containerized with Docker Compose

---

## 11. Resources

- **Spring guides** (spring.io/guides): "Building a RESTful Web Service", "Accessing Data with JPA", "Messaging with Redis"
- **Spring Boot reference documentation:** configuration properties, Actuator, testing, Testcontainers support
- **Baeldung:** practical tutorials on almost every Spring topic
- **PostgreSQL documentation:** sequences, indexes, `EXPLAIN`
- **Redis documentation:** strings, `INCR`, `EXPIRE`, rate limiting patterns
- **Testcontainers documentation:** Java quickstart
- **k6 documentation:** getting started and reading results
- **System Design Primer** (GitHub, donnemartin/system-design-primer): includes a URL shortener design walkthrough
- **Designing Data-Intensive Applications** by Martin Kleppmann: the best book for deep system design understanding

---

## 12. Final checklist

- [ ] Step 1: App runs, `/hello` works
- [ ] Step 2: PostgreSQL and Redis running in Docker
- [ ] Step 3: Flyway migration creates the `urls` table
- [ ] Step 4: Entity and repository validated against the schema
- [ ] Step 5: Create endpoint returns `201`, invalid input returns `400`
- [ ] Step 6: Redirect works, `404` and `410` handled
- [ ] Step 7: Redis caching works, delete invalidates the cache
- [ ] Step 8: Stats endpoint shows correct click count
- [ ] Step 9: Rate limiting returns `429`
- [ ] Step 10: Unit and integration tests pass
- [ ] Step 11: Load test numbers recorded
- [ ] Step 12: React frontend works (optional)
- [ ] Step 13: Runs with `docker compose up --build`, README complete
- [ ] Can answer all seven deep dive questions out loud
