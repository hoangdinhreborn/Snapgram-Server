package com.example.content.service;

import com.example.content.dto.interaction.InteractionRequest;
import com.example.content.entity.Interaction;
import com.example.content.entity.InteractionType;
import com.example.content.entity.Post;
import com.example.content.entity.PostStatus;
import com.example.content.event.ContentInteractionEvent;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.repository.InteractionRepository;
import com.example.content.repository.PostRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InteractionServiceTest {

    @Mock
    private InteractionRepository interactionRepository;

    @Mock
    private PostRepository postRepository;

    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    @InjectMocks
    private InteractionService interactionService;

    @Test
    void publishesLikeWithStableIdAndPostOwnerRecipient() {
        UUID postId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID postOwnerId = UUID.randomUUID();
        UUID interactionId = UUID.randomUUID();
        Post post = new Post();
        post.setAuthorId(postOwnerId);
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(interactionRepository.existsByUserIdAndPostIdAndType(eq(actorId), eq(postId), any()))
                .thenReturn(false);
        when(interactionRepository.save(any(Interaction.class))).thenAnswer(invocation -> {
            Interaction saved = invocation.getArgument(0);
            saved.setId(interactionId);
            return saved;
        });
        when(kafkaTemplate.send(eq("content.interaction"), eq(postId.toString()), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        InteractionRequest request = new InteractionRequest();
        request.setType("LIKE");
        interactionService.interact(postId, actorId, request);

        ArgumentCaptor<ContentInteractionEvent> eventCaptor = ArgumentCaptor.forClass(ContentInteractionEvent.class);
        verify(kafkaTemplate).send(eq("content.interaction"), eq(postId.toString()), eventCaptor.capture());
        assertThat(eventCaptor.getValue().getEventId()).isEqualTo(interactionId.toString());
        assertThat(eventCaptor.getValue().getUserId()).isEqualTo(actorId.toString());
        assertThat(eventCaptor.getValue().getTargetUserId()).isEqualTo(postOwnerId.toString());
        assertThat(eventCaptor.getValue().getPostId()).isEqualTo(postId.toString());
        assertThat(eventCaptor.getValue().getType()).isEqualTo("LIKE");
        verify(postRepository).incrementLikeCount(postId);
    }

    @Test
    void existingLikeDoesNotIncrementCountSaveOrPublishAgain() {
        var postId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(new Post()));
        when(interactionRepository.existsByUserIdAndPostIdAndType(userId, postId, InteractionType.LIKE))
                .thenReturn(true);

        interactionService.interact(postId, userId, request("LIKE"));

        verify(postRepository, never()).incrementLikeCount(postId);
        verify(interactionRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void viewStoresWatchTimeAndRatingAndOnlyIncrementsViewCount() {
        var postId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var post = new Post();
        post.setAuthorId(UUID.randomUUID());
        var request = request("VIEW");
        request.setWatchTimeRatio(new BigDecimal("0.75"));
        request.setExplicitRating(new BigDecimal("8.5"));
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(interactionRepository.save(any())).thenAnswer(invocation -> {
            Interaction interaction = invocation.getArgument(0);
            interaction.setId(UUID.randomUUID());
            return interaction;
        });
        when(kafkaTemplate.send(eq("content.interaction"), eq(postId.toString()), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        interactionService.interact(postId, userId, request);

        verify(postRepository).incrementViewCount(postId);
        verify(postRepository, never()).incrementLikeCount(postId);
        var captured = ArgumentCaptor.forClass(Interaction.class);
        verify(interactionRepository).save(captured.capture());
        assertThat(captured.getValue().getType()).isEqualTo(InteractionType.VIEW);
        assertThat(captured.getValue().getWatchTimeRatio()).isEqualByComparingTo("0.75");
        assertThat(captured.getValue().getExplicitRating()).isEqualByComparingTo("8.5");
        verify(kafkaTemplate).send(eq("content.interaction"), eq(postId.toString()),
                argThat(value -> value instanceof ContentInteractionEvent event
                        && Double.valueOf(0.75).equals(event.getWatchTimeRatio())));
    }

    @Test
    void rejectsInvalidTypeAndMissingPostWithoutPersisting() {
        var postId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED))
                .thenReturn(Optional.of(new Post()), Optional.empty());

        assertThatThrownBy(() -> interactionService.interact(postId, userId, request("unsupported")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid interaction type: unsupported");
        assertThatThrownBy(() -> interactionService.interact(postId, userId, request("LIKE")))
                .isInstanceOf(ContentNotFoundException.class);
        verifyNoInteractions(interactionRepository, kafkaTemplate);
    }

    @Test
    void unlikeOnlyRemovesAndDecrementsForExistingLikes() {
        var postId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        when(interactionRepository.existsByUserIdAndPostIdAndType(userId, postId, InteractionType.LIKE))
                .thenReturn(true, false);

        interactionService.unlike(postId, userId);
        interactionService.unlike(postId, userId);

        verify(interactionRepository).deleteByUserIdAndPostIdAndType(userId, postId, InteractionType.LIKE);
        verify(postRepository).decrementLikeCount(postId);
        verifyNoInteractions(kafkaTemplate);
    }

    private InteractionRequest request(String type) {
        var request = new InteractionRequest();
        request.setType(type);
        return request;
    }

    @Test
    void sharePersistsAndDoesNotChangeCountersWhenKafkaAcknowledgementFails() {
        var postId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var post = new Post();
        post.setAuthorId(UUID.randomUUID());
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(interactionRepository.save(any())).thenAnswer(call -> {
            Interaction interaction = call.getArgument(0);
            interaction.setId(UUID.randomUUID());
            return interaction;
        });
        when(kafkaTemplate.send(eq("content.interaction"), eq(postId.toString()), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));

        interactionService.interact(postId, userId, request("SHARE"));

        verify(interactionRepository).save(argThat(interaction -> interaction.getType() == InteractionType.SHARE
                && userId.equals(interaction.getUserId()) && postId.equals(interaction.getPostId())));
        verify(postRepository, never()).incrementLikeCount(any());
        verify(postRepository, never()).incrementViewCount(any());
        verify(kafkaTemplate).send(eq("content.interaction"), eq(postId.toString()),
                argThat(value -> value instanceof ContentInteractionEvent event && "SHARE".equals(event.getType())));
    }
}
