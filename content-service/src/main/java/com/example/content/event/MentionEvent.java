package com.example.content.event;

import lombok.*;
import java.time.Instant;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class MentionEvent {
    private String eventId;
    private String mentionedUserId;
    private String postId;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String commentId;
    private String authorId;
    private Instant createdAt;
}
