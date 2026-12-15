# Phase 1: the core shortener, and the database ideas behind it

Phase 1 turns the auth-only app into a working URL shortener. This guide explains what was built,
why each decision was made, and what Postgres is doing underneath. Section 8 has hands-on exercises
that set up the measurements Phase 2 and Phase 3 start from.

---

## 0. Run it and watch it work

```bash
cd backend && JWT_SECRET=$(openssl rand -base64 48) ./mvnw spring-boot:run   # :8081
cd frontend && npm run dev                                                    # :5173
```

Open http://localhost:5173, sign up, then shorten a link. The same flow with curl:

```bash
TOKEN=$(curl -s -X POST localhost:8081/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"you@test.com","password":"Passw0rdOK"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')

curl -s -X POST localhost:8081/api/urls -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"longUrl":"https://example.com/docs"}'
# {"shortCode":"dSTQ67U","shortUrl":"http://localhost:8081/dSTQ67U", ... "clickCount":0}

curl -i localhost:8081/dSTQ67U                            # 302, Location: https://example.com/docs
curl -s "localhost:8081/api/urls?size=10" -H "Authorization: Bearer $TOKEN"   # my links + nextCursor
curl -i -X DELETE localhost:8081/api/urls/dSTQ67U -H "Authorization: Bearer $TOKEN" # 204
```

## 1. The API

| Method and path | Auth | Success | Errors |
|---|---|---|---|
| `POST /api/urls` `{longUrl, expiresAt?}` | token | 201 + link | 400 `VALIDATION_FAILED`, 401, 503 `SHORT_CODE_UNAVAILABLE` (5 collisions in a row) |
| `GET /{code}` | none | 302 + `Location` | 404 `URL_NOT_FOUND`, 410 `URL_EXPIRED` |
| `GET /api/urls?cursor=&size=` | token | 200 `{items, nextCursor}` | 400 `MALFORMED_REQUEST`, 401 |
| `DELETE /api/urls/{code}` | token, owner only | 204 | 404 (missing or not yours), 401 |

## 2. Where the code lives

| Layer | File | Job |
|---|---|---|
| Controller | `RedirectController` | Public `GET /{code}`. The regex `[0-9a-zA-Z]{1,16}` keeps `/favicon.ico` and similar requests away from the DB |
| Controller | `UrlController` | `/api/urls` create, list and delete. Reads the JWT into a `CurrentUser` |
| Service | `UrlService` | All the rules: code generation, expiry, pagination, ownership |
| Repository | `UrlRepository` | `nextId()`, `insertIfAbsent` (`ON CONFLICT DO NOTHING`), `findByShortCode`, atomic `incrementClickCount`, keyset list, `deleteOwned` |
| Model | `Url` | Entity for reading the `urls` table. New rows are written by `insertIfAbsent`, not `save()` |
| Util | `ShortCodeGenerator` | 7 random characters from `SecureRandom`. A Spring bean, so tests can force collisions |
| DB | `V4__urls_owner_keyset_index.sql` | Index that matches the "my links" query |

The request flow is controller → service → repository, the same as the auth code. `UserService.requireActive`
is reused so that a banned user's still-valid 7-day token can't keep creating links. Before Phase 1,
only `/users/me` ran that check.

## 3. Generating short codes: random + retry

The id and the short code are now **independent**:

| | What it is | Who sees it | Comes from |
|---|---|---|---|
| `id` | Internal row number, used as the primary key and for paging | only the DB | `nextval('urls_id_seq')` |
| `short_code` | Public name of the link | everyone | 7 random characters |

```
id   = nextval('urls_id_seq')                       -- once per create
loop up to 5 times:
    code = 7 x SecureRandom.nextInt(62) -> "0-9a-zA-Z"   e.g. [32,36,40,3,38,18,50] -> "wAE3CiO"
    INSERT ... ON CONFLICT (short_code) DO NOTHING
    1 row  -> done
    0 rows -> code was taken, try another
5 misses -> 503 SHORT_CODE_UNAVAILABLE
```

**Who guarantees uniqueness? The `UNIQUE` index, not the generator.** The generator only makes a
collision unlikely, and the index makes it impossible. You can watch the index work:

```sql
BEGIN;
INSERT INTO urls (short_code, long_url) VALUES ('Xk9aB2q', 'https://a') ON CONFLICT (short_code) DO NOTHING RETURNING id;  -- 1 row
INSERT INTO urls (short_code, long_url) VALUES ('Xk9aB2q', 'https://b') ON CONFLICT (short_code) DO NOTHING RETURNING id;  -- 0 rows
INSERT INTO urls (short_code, long_url) VALUES ('Xk9aB2q', 'https://c');  -- ERROR: duplicate key value violates unique constraint
ROLLBACK;
```

**How often does a create need a retry?** There are 62⁷ ≈ 3.5 trillion possible codes. The chance
that one attempt collides is *(links stored) ÷ 3.5 trillion*:

| Links stored | One attempt collides | Two in a row |
|---|---|---|
| 1 million | 1 in 3.5 million | ~never |
| 100 million | 1 in 35,000 | 1 in 1.2 billion |
| 1 billion | 1 in 3,500 | 1 in 12 million |

Five misses in a row would mean the generator is broken, so we stop and return 503 instead of looping forever.

**Gaps in `id`.** Every `nextval` uses up a number, even when the insert conflicts or the
transaction rolls back. A sequence is not transactional on purpose: if it waited to see whether your
transaction committed, every insert in the system would queue behind it. Ids only need to be
unique, not consecutive. `create()` takes the id once and reuses it for each retry, because a
rejected attempt inserts nothing.

**`SecureRandom`, not `Random` / `Math.random()`.** Those use a simple formula: someone who sees a
few codes can calculate the next ones, which makes codes guessable again. `SecureRandom` is designed
so that can't be done.

**Reserved codes.** `GET /{code}` is a single path segment, so a code that matches a real route could
never be reached. Codes are always 7 characters, so only `favicon` is on the list.

**Older links.** Links created before this change have 1–4 character codes (`/1`, `/2`, ...). They keep
working and can never clash with new codes, because new codes are always 7 characters.

## 4. Why `INSERT ... ON CONFLICT` and not the obvious alternatives

**"Check first, then insert" has a race:**

```
Request A: SELECT ... WHERE short_code = 'wAE3CiO'  -> free
Request B: SELECT ... WHERE short_code = 'wAE3CiO'  -> free
Request A: INSERT 'wAE3CiO'                         -> ok
Request B: INSERT 'wAE3CiO'                         -> duplicate!
```

This is called a **check-then-act race**. Between the check and the insert, the answer can change.
It also costs an extra query on every create. Only the index can decide reliably, so we let it decide.

**"Just insert and catch the duplicate-key error" breaks the transaction.** In Postgres, an error
aborts the whole transaction. Every later statement fails with *current transaction is aborted*
until you roll back, so you could not retry inside it. `ON CONFLICT DO NOTHING` returns "0 rows"
with no error, so the loop simply tries another code.

**Why not JPA's `save()`?** JPA has no way to say "insert unless this code is taken". So new rows are
written with one native SQL statement (`UrlRepository.insertIfAbsent`), and the `Url` entity is only
used for reading. The conflict target is `(short_code)` only, so a clash on the primary key would
still fail loudly, as a real bug should.

**The alternative we didn't pick: counter + Base62.** Encoding the id itself (`10 -> "a"`,
`100000 -> "q0U"`) needs no retry at all. But the codes are sequential: from `/4` anyone can
try `/3` and `/5`, and the codes reveal how many links exist. Scrambling the id first fixes that,
but it is much harder to explain. Random + retry is simpler and unguessable, and its cost (a
rare second insert) is shown in the table above.

## 5. The redirect path and the click counter

`resolve(code)` runs two statements in one transaction:

```sql
SELECT ... FROM urls WHERE short_code = ?            -- B-tree lookup on the UNIQUE index
UPDATE urls SET click_count = click_count + 1 WHERE id = ?
```

**Why one SQL `UPDATE` and not `url.setClickCount(n + 1); save()`.** With the Java version, two
clicks arriving together both read 41, both write 42, and one click is lost. This is called a
"lost update". The single SQL statement makes Postgres lock the row, so the second click waits
for the first and then reads 42. `UrlIntegrationTest.redirect_countsEveryClick...` sends 50
parallel clicks and checks that the count is exactly 50.

**What it costs, and why Phase 3 is about it.** Postgres uses MVCC. An `UPDATE` does not change the
row in place: it writes a **new version** of the row and marks the old one dead. A popular link
clicked 1,000 times a second therefore means:
- every click waits in line for the same row lock (no parallelism on a hot link)
- 1,000 dead row versions a second for `VACUUM` to clean up
- the table and its indexes grow in size (bloat)

So the "read-heavy" redirect is really a write on every click. Exercise 8.3 shows this directly.

**302, not 301.** Browsers cache a 301 permanently. Clicks would stop reaching us, so they wouldn't be
counted, and a deleted or expired link would keep working in browsers that had cached it.

**Expiry is checked lazily**, when the link is opened. No background job runs. Expired rows stay in
the table, which is fine for now. A periodic cleanup job could come later.

## 6. "My links": keyset pagination and a matching index

```sql
SELECT * FROM urls WHERE owner_id = ? AND id < :cursor ORDER BY id DESC LIMIT 21   -- size + 1
```

- **OFFSET vs keyset.** `OFFSET 100000 LIMIT 20` makes Postgres read and throw away 100,000 rows,
  so page 5,000 is 5,000 times slower than page 1. Keyset says "continue after the last row I saw",
  so Postgres jumps straight to that point in the index. Every page costs about the same.
- **`size + 1` trick.** Fetching one extra row tells us whether a next page exists. The client never
  has to request an empty page to find out.
- **The index must match the query.** V3 created `(owner_id, created_at DESC)`, but we page by `id`,
  because `id` is unique and so has no ties between pages. V4 replaces it with `(owner_id, id DESC)`.
  With that index the plan has no Sort step:

```
Limit
  ->  Index Scan using idx_urls_owner_id on urls
        Index Cond: ((owner_id = 1) AND (id < '9223372036854775807'::bigint))
```

- **Delete is a single statement:** `DELETE ... WHERE short_code = ? AND owner_id = ?`. The ownership
  check happens inside the WHERE clause, so a separate check can't get out of step with the delete.
  If 0 rows were deleted, the API returns 404, whether the code doesn't exist or belongs to someone
  else, so the response doesn't reveal which codes exist.

## 7. Input safety

`longUrl` must be `http(s)://host...` and at most 2,048 characters. Without this check, someone
could shorten `javascript:...` or `data:...`. The short link would make that run in the browser of
whoever clicks it, on a link that looks like it came from us.
Not done yet: blocking links back to our own domain (redirect loops) and checking against
malware/phishing lists such as Google Safe Browsing. Both are listed for later.

## 8. Exercises (do these; Phase 2 starts from the numbers)

### 8.1 Seed a million rows

```sql
-- psql -h localhost -U app -d urlshortener
SELECT id FROM users WHERE email = 'you@test.com';            -- use this as :owner below
INSERT INTO urls (short_code, long_url, owner_id)
SELECT 'seed' || g, 'https://example.com/' || g, :owner
FROM generate_series(1, 1000000) g;
ANALYZE urls;                                                 -- refresh the planner's statistics
```

(Clean up later with `DELETE FROM urls WHERE short_code LIKE 'seed%'; VACUUM urls;`)

### 8.2 OFFSET vs keyset, measured

```sql
EXPLAIN ANALYZE SELECT * FROM urls WHERE owner_id = :owner ORDER BY id DESC OFFSET 900000 LIMIT 20;
EXPLAIN ANALYZE SELECT * FROM urls WHERE owner_id = :owner AND id < 100500 ORDER BY id DESC LIMIT 20;
```

Compare the `Execution Time` of the two, and look at how many rows each one reads.

### 8.3 Watch MVCC create dead rows

```sql
SELECT n_live_tup, n_dead_tup, n_tup_upd, last_autovacuum FROM pg_stat_user_tables WHERE relname = 'urls';
```

Click one short link 500 times (`for i in $(seq 500); do curl -s -o /dev/null localhost:8081/1; done`),
then run the query again. You should see `n_dead_tup` go up by about 500, one dead row version per
click. Then run `VACUUM urls;` and check again.

### 8.4 Lookup cost doesn't grow with table size

```sql
EXPLAIN ANALYZE SELECT * FROM urls WHERE short_code = 'seed777777';
```

It should take a fraction of a millisecond with 1 million rows. A B-tree with a million entries is
only about 3 to 4 levels deep, so a lookup reads only 3 or 4 pages.

## 9. Interview cheat sheet

- **How do you generate codes?** 7 random Base62 characters from `SecureRandom`, inserted with
  `ON CONFLICT DO NOTHING`, and retried on conflict. The unique index guarantees uniqueness; with
  3.5 trillion codes a retry is 1 in 3,500 even at a billion links. Alternative: counter + Base62,
  which never needs a retry but gives guessable codes unless the id is scrambled first.
- **Why not check whether the code exists first?** Check-then-act race: two requests can both see "free". Let the unique index decide.
- **301 or 302?** 302, because we need every click to reach us (analytics, expiry, deletion).
  301 is cheaper for the server, but we lose all of that.
- **Why `click_count = click_count + 1` in SQL?** It avoids lost updates by being atomic under the row lock.
  But under MVCC it creates a hot row and dead tuples, so at scale you count clicks
  asynchronously (Phase 3 and 5).
- **How do you paginate large lists?** Keyset with a composite index that matches the ORDER BY. OFFSET cost is O(offset).
- **Why is the sequence not rolled back?** So concurrent inserts never wait on each other's transactions. The price is gaps in the ids.

## 10. Known limits (each one is a later phase)

| Limit | Shows up when | Phase |
|---|---|---|
| One UPDATE per click on the same row | a popular link | 3 (contention), 5 (async events) |
| Every redirect hits Postgres | high read traffic | 4 (Redis cache-aside) |
| One sequence on one primary database | many app servers or shards | 7 (range allocation / Snowflake ids; codes are already random) |
| Retry rate grows as the code space fills | billions of links | move to 8-character codes |
| Expired rows never removed | table growth | cleanup job |
