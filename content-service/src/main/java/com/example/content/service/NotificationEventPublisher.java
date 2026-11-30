package com.example.content.service;

import com.example.content.event.EventIds;
import com.example.content.event.MentionEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
class NotificationEventPublisher {
    private static final String TOPIC_MENTION = "mention.events";

    void mention(UUID postId, UUID commentId, UUID authorId, UUID recipientId, Instant createdAt) {
        String post = postId.toString();
        String recipient = recipientId.toString();
        String comment = commentId == null ? null : commentId.toString();
        publish(TOPIC_MENTION, recipient, MentionEvent.builder()
                .eventId(comment == null ? EventIds.stableFor(TOPIC_MENTION, post, recipient)
                        : EventIds.stableFor(TOPIC_MENTION, post, comment, recipient))
                .postId(post)
                .commentId(comment)
                .authorId(authorId.toString())
                .mentionedUserId(recipient)
                .createdAt(createdAt)
                .build());
    }

    private final KafkaTemplate<String, Object> kafkaTemplate;

    void publish(String topic, String key, Object payload) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send(topic, key, payload);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send(topic, key, payload);
            }
        });
    }

    private void send(String topic, String key, Object payload) {
        try {
            kafkaTemplate.send(topic, key, payload).whenComplete((result, error) -> {
                if (error != null) log.warn("Failed to publish {} event: {}", topic, error.getMessage());
            });
        } catch (Exception e) {
            log.warn("Failed to dispatch {} event: {}", topic, e.getMessage());
        }
    }
}
