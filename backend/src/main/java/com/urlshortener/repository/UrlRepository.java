package com.urlshortener.repository;

import com.urlshortener.model.Url;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UrlRepository extends JpaRepository<Url, Long> {

    /**
     * Reserves the next id from the Postgres sequence. A sequence never hands out the same
     * number twice, even to concurrent transactions, and it never rolls back: a failed insert
     * leaves a gap. Gaps are fine; duplicates are not.
     */
    @Query(value = "SELECT nextval('urls_id_seq')", nativeQuery = true)
    long nextId();

    /**
     * Inserts the link unless the short code is already taken. Returns 1 (inserted) or 0 (taken).
     *
     * Why not "SELECT first, then INSERT": two requests can both see the code as free and both
     * insert (check-then-act race). The UNIQUE index is the only thing that decides reliably.
     *
     * Why ON CONFLICT instead of catching the duplicate-key error: in Postgres an error aborts the
     * whole transaction, so no retry would be possible in it. ON CONFLICT DO NOTHING just reports
     * 0 rows, and the caller tries another code in the same transaction.
     *
     * The conflict target is (short_code) only. A clash on the primary key would be a real bug,
     * so it still fails loudly instead of being silently ignored.
     */
    @Modifying
    @Query(value = """
            INSERT INTO urls (id, short_code, long_url, created_at, expires_at, owner_id)
            VALUES (:id, :code, :longUrl, :createdAt, :expiresAt, :ownerId)
            ON CONFLICT (short_code) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") long id,
                       @Param("code") String code,
                       @Param("longUrl") String longUrl,
                       @Param("createdAt") Instant createdAt,
                       @Param("expiresAt") Instant expiresAt,
                       @Param("ownerId") long ownerId);

    /** Redirect lookup. Uses the UNIQUE index on short_code (a B-tree): O(log n). */
    Optional<Url> findByShortCode(String shortCode);

    /**
     * Atomic increment: the database reads and writes the value in ONE statement while holding
     * the row lock, so two simultaneous clicks both count.
     * The naive alternative (load entity, count + 1 in Java, save) lets two requests read the
     * same old value and both write old + 1: a "lost update".
     */
    @Modifying
    @Query("UPDATE Url u SET u.clickCount = u.clickCount + 1 WHERE u.id = :id")
    int incrementClickCount(@Param("id") long id);

    /**
     * One page of a user's links, newest first, using KEYSET pagination:
     *   WHERE owner_id = ? AND id < :beforeId ORDER BY id DESC LIMIT n
     * Served by idx_urls_owner_id (V4). Unlike OFFSET, the cost does not grow with the page number.
     */
    List<Url> findByOwnerIdAndIdLessThanOrderByIdDesc(long ownerId, long beforeId, Limit limit);

    /** Single DELETE statement. The owner check is in the WHERE, so nobody can delete others' links. */
    @Modifying
    @Query("DELETE FROM Url u WHERE u.shortCode = :code AND u.ownerId = :ownerId")
    int deleteOwned(@Param("code") String code, @Param("ownerId") long ownerId);
}
