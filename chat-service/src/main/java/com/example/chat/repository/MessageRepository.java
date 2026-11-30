package com.example.chat.repository;

import com.example.chat.entity.Message;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface MessageRepository extends JpaRepository<Message, UUID> {

    Page<Message> findByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId, Pageable pageable);

    Optional<Message> findFirstByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId);

    Optional<Message> findByIdAndConversationId(UUID id, UUID conversationId);

    /** Use the ID as a tie-breaker so messages with the cursor's timestamp are not skipped. */
    @Query("""
            SELECT m FROM Message m
            WHERE m.conversationId = :conversationId
              AND (m.createdAt < :before OR (m.createdAt = :before AND m.id < :beforeId))
            ORDER BY m.createdAt DESC, m.id DESC
            """)
    Page<Message> findPageBefore(@Param("conversationId") UUID conversationId,
                                 @Param("before") Instant before,
                                 @Param("beforeId") UUID beforeId,
                                 Pageable pageable);

    @Query("""
            SELECT m.senderId FROM Message m
            WHERE m.id = :id AND m.conversationId = :conversationId
            """)
    Optional<UUID> findSenderId(@Param("id") UUID id, @Param("conversationId") UUID conversationId);

    /** Only the transaction that changes the row from live to recalled emits the event. */
    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE Message m SET m.isDeleted = true, m.editedAt = :editedAt
            WHERE m.id = :id AND m.conversationId = :conversationId
              AND m.senderId = :senderId AND m.isDeleted = false
            """)
    int recallIfLive(@Param("id") UUID id,
                     @Param("conversationId") UUID conversationId,
                     @Param("senderId") UUID senderId,
                     @Param("editedAt") Instant editedAt);

    /**
     * Số tin chưa đọc: tin của người khác, chưa xoá.
     * Tách 2 method thay vì dùng `:after IS NULL` — PostgreSQL không suy luận được
     * kiểu của tham số NULL ("could not determine data type of parameter").
     */
    @Query("""
            SELECT COUNT(m) FROM Message m
            WHERE m.conversationId = :conversationId
              AND m.isDeleted = false
              AND m.senderId <> :userId
            """)
    long countUnreadAll(@Param("conversationId") UUID conversationId,
                        @Param("userId") UUID userId);

    @Query("""
            SELECT COUNT(m) FROM Message m
            WHERE m.conversationId = :conversationId
              AND m.isDeleted = false
              AND m.senderId <> :userId
              AND m.createdAt > :after
            """)
    long countUnreadAfter(@Param("conversationId") UUID conversationId,
                          @Param("userId") UUID userId,
                          @Param("after") Instant after);
}
