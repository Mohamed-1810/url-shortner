package com.urlshortener.service;

import com.urlshortener.dto.CreateUrlRequest;
import com.urlshortener.dto.CurrentUser;
import com.urlshortener.dto.UrlPageResponse;
import com.urlshortener.dto.UrlResponse;
import com.urlshortener.exception.ShortCodeUnavailableException;
import com.urlshortener.exception.UrlExpiredException;
import com.urlshortener.exception.UrlNotFoundException;
import com.urlshortener.model.Url;
import com.urlshortener.repository.UrlRepository;
import com.urlshortener.util.ShortCodeGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** The business rules for short links: create, resolve (redirect), list, delete. */
@Service
public class UrlService {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;

    static final int MAX_CODE_ATTEMPTS = 5;

    /**
     * Codes that would collide with real routes. GET /{code} is one path segment, so a link
     * coded like a route could never be reached. Codes are always 7 characters, so only 7-letter
     * route names matter; codes are case-sensitive, so only these exact spellings.
     */
    private static final Set<String> RESERVED_CODES = Set.of("favicon");

    private static final Logger log = LoggerFactory.getLogger(UrlService.class);

    private final UrlRepository urls;
    private final UserService userService;
    private final ShortCodeGenerator codeGenerator;
    private final String baseUrl;

    public UrlService(UrlRepository urls, UserService userService, ShortCodeGenerator codeGenerator,
                      @Value("${app.base-url}") String baseUrl) {
        this.urls = urls;
        this.userService = userService;
        this.codeGenerator = codeGenerator;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * Random code + retry. The id comes from the sequence (internal row number, used for paging);
     * the short code is random and has nothing to do with the id.
     *
     * Uniqueness is guaranteed by the UNIQUE index, not by the generator: we try to insert, and if
     * the code is taken (0 rows) we pick another. The chance one attempt collides is
     * (links stored) / 62^7, e.g. 1 in 3,500 at a billion links, so a second attempt is rare and a
     * fifth practically impossible. Five failures mean something is wrong, so we stop.
     */
    @Transactional
    public UrlResponse create(CurrentUser owner, CreateUrlRequest request) {
        userService.requireActive(owner); // a banned user's 7-day token must not keep creating links

        long id = urls.nextId(); // taken once: a rejected attempt inserts nothing, so the id is reused
        String longUrl = request.longUrl().trim();
        Instant now = Instant.now();

        for (int attempt = 1; attempt <= MAX_CODE_ATTEMPTS; attempt++) {
            String code = codeGenerator.next();
            if (RESERVED_CODES.contains(code)) {
                continue;
            }
            if (urls.insertIfAbsent(id, code, longUrl, now, request.expiresAt(), owner.id()) == 1) {
                return UrlResponse.from(toUrl(id, code, longUrl, now, request.expiresAt(), owner.id()), baseUrl);
            }
            log.info("Short code collision on attempt {}, retrying", attempt); // worth seeing: should be rare
        }
        throw new ShortCodeUnavailableException(MAX_CODE_ATTEMPTS);
    }

    /**
     * The hot path: every click on a short link lands here. Two queries today:
     *   1. SELECT ... WHERE short_code = ?      (index lookup)
     *   2. UPDATE ... SET click_count + 1       (row lock + a new row version, see the Phase 1 guide)
     * Phase 3 and 4 of the roadmap are about making exactly this method cheaper.
     */
    @Transactional
    public String resolve(String code) {
        Url url = urls.findByShortCode(code).orElseThrow(UrlNotFoundException::new);
        if (url.isExpired(Instant.now())) {
            throw new UrlExpiredException();
        }
        urls.incrementClickCount(url.getId());
        return url.getLongUrl();
    }

    /**
     * Keyset pagination. The cursor is the id of the last link on the previous page.
     * We ask for size + 1 rows: if the extra row exists there is a next page,
     * so the client never has to fetch an empty page to find out.
     */
    @Transactional(readOnly = true)
    public UrlPageResponse listMine(CurrentUser owner, Long cursor, Integer size) {
        userService.requireActive(owner);
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : Math.clamp(size, 1, MAX_PAGE_SIZE);
        long before = cursor == null ? Long.MAX_VALUE : cursor;

        List<Url> rows = urls.findByOwnerIdAndIdLessThanOrderByIdDesc(owner.id(), before, Limit.of(pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        List<Url> page = hasMore ? rows.subList(0, pageSize) : rows;

        List<UrlResponse> items = page.stream().map(u -> UrlResponse.from(u, baseUrl)).toList();
        Long nextCursor = hasMore ? page.getLast().getId() : null;
        return new UrlPageResponse(items, nextCursor);
    }

    @Transactional
    public void delete(CurrentUser owner, String code) {
        userService.requireActive(owner);
        if (urls.deleteOwned(code, owner.id()) == 0) {
            throw new UrlNotFoundException(); // missing OR someone else's: same answer on purpose
        }
    }

    /** The row we just inserted, as an object for the response (no need to read it back from the DB). */
    private static Url toUrl(long id, String code, String longUrl, Instant createdAt, Instant expiresAt, long ownerId) {
        Url url = new Url();
        url.setId(id);
        url.setShortCode(code);
        url.setLongUrl(longUrl);
        url.setCreatedAt(createdAt);
        url.setExpiresAt(expiresAt);
        url.setOwnerId(ownerId);
        return url;
    }
}
