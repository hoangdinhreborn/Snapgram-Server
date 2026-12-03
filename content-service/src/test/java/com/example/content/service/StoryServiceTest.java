package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.dto.story.CreateStoryRequest;
import com.example.content.dto.story.StoryResponse;
import com.example.content.entity.Story;
import com.example.content.entity.FollowStatus;
import com.example.content.entity.StoryMediaType;
import com.example.content.entity.Visibility;
import com.example.content.event.StoryCreatedEvent;
import com.example.content.exception.AccessDeniedException;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.repository.CloseFriendRepository;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.StoryRepository;
import com.example.content.repository.StoryViewRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StoryServiceTest {

    @Mock
    private StoryRepository storyRepository;
    @Mock
    private StoryViewRepository storyViewRepository;
    @Mock
    private FollowRepository followRepository;
    @Mock
    private CloseFriendRepository closeFriendRepository;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private AuthServiceClient authServiceClient;

    @InjectMocks
    private StoryService storyService;

    private final UUID storyId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();
    private final UUID viewerId = UUID.randomUUID();

    @Test
    void publicStoryEventContainsAcceptedFollowerIdsAndStableStoryId() {
        StoryService storyService = new StoryService(storyRepository, storyViewRepository, followRepository,
                closeFriendRepository, kafkaTemplate, authServiceClient);
        ReflectionTestUtils.setField(storyService, "storyTtlHours", 24);
        UUID authorId = UUID.randomUUID();
        UUID storyId = UUID.randomUUID();
        UUID followerId = UUID.randomUUID();
        when(followRepository.findAcceptedFollowerIds(authorId)).thenReturn(List.of(followerId));
        when(storyRepository.save(org.mockito.ArgumentMatchers.any(Story.class))).thenAnswer(invocation -> {
            Story saved = invocation.getArgument(0);
            saved.setId(storyId);
            saved.setCreatedAt(Instant.now());
            return saved;
        });

        CreateStoryRequest request = new CreateStoryRequest();
        request.setMediaUrl("https://example.test/story.jpg");
        request.setMediaType("IMAGE");
        request.setVisibility("PUBLIC");
        storyService.createStory(authorId, request);

        ArgumentCaptor<StoryCreatedEvent> eventCaptor = ArgumentCaptor.forClass(StoryCreatedEvent.class);
        verify(kafkaTemplate).send(eq("content.story-created"), eq(storyId.toString()), eventCaptor.capture());
        assertThat(eventCaptor.getValue().getEventId()).isEqualTo(storyId.toString());
        assertThat(eventCaptor.getValue().getFollowerIds()).containsExactly(followerId.toString());
    }

    @Test
    void privateStoryDoesNotFanOutToFollowers() {
        StoryService storyService = new StoryService(storyRepository, storyViewRepository, followRepository,
                closeFriendRepository, kafkaTemplate, authServiceClient);
        ReflectionTestUtils.setField(storyService, "storyTtlHours", 24);
        UUID authorId = UUID.randomUUID();
        UUID storyId = UUID.randomUUID();
        when(storyRepository.save(org.mockito.ArgumentMatchers.any(Story.class))).thenAnswer(invocation -> {
            Story saved = invocation.getArgument(0);
            saved.setId(storyId);
            saved.setCreatedAt(Instant.now());
            return saved;
        });

        CreateStoryRequest request = new CreateStoryRequest();
        request.setMediaUrl("https://example.test/story.jpg");
        request.setMediaType("IMAGE");
        request.setVisibility(Visibility.PRIVATE.name());
        storyService.createStory(authorId, request);

        ArgumentCaptor<StoryCreatedEvent> eventCaptor = ArgumentCaptor.forClass(StoryCreatedEvent.class);
        verify(kafkaTemplate).send(eq("content.story-created"), eq(storyId.toString()), eventCaptor.capture());
        assertThat(eventCaptor.getValue().getFollowerIds()).isEmpty();
        verify(followRepository, org.mockito.Mockito.never()).findAcceptedFollowerIds(authorId);
    }

    @Test
    void expiredStoryIsHiddenFromOtherViewersButAvailableToOwner() {
        var story = story(Visibility.PRIVATE, Instant.EPOCH);
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        assertThatThrownBy(() -> storyService.getStory(storyId, viewerId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Story has expired");
        verifyNoInteractions(storyViewRepository);
        assertThat(storyService.getStory(storyId, ownerId).getId()).isEqualTo(storyId.toString());
    }

    @Test
    void followerStoryRequiresAnAcceptedRelationship() {
        var story = story(Visibility.FOLLOWERS, Instant.now().plusSeconds(3600));
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));
        when(followRepository.existsByFollowerIdAndFollowingIdAndStatus(viewerId, ownerId, FollowStatus.ACCEPTED))
                .thenReturn(false, true);

        assertThatThrownBy(() -> storyService.getStory(storyId, viewerId))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("followers");
        when(storyViewRepository.existsByIdStoryIdAndIdViewerId(storyId, viewerId)).thenReturn(true);
        assertThat(storyService.getStory(storyId, viewerId).isViewedByMe()).isTrue();
    }

    @Test
    void closeFriendsStoryRequiresMembershipInOwnersList() {
        var story = story(Visibility.CLOSE_FRIENDS, Instant.now().plusSeconds(3600));
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        assertThatThrownBy(() -> storyService.getStory(storyId, viewerId))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("close friends");

        verify(closeFriendRepository).existsByIdOwnerIdAndIdFriendId(ownerId, viewerId);
        verifyNoInteractions(storyViewRepository);
    }

    @Test
    void viewIsRecordedOnceAndNeverForTheOwner() {
        when(storyRepository.findById(storyId))
                .thenReturn(Optional.of(story(Visibility.PUBLIC, Instant.now().plusSeconds(3600))));
        when(storyViewRepository.existsByIdStoryIdAndIdViewerId(storyId, viewerId)).thenReturn(false, true);

        storyService.viewStory(storyId, viewerId);
        storyService.viewStory(storyId, viewerId);
        storyService.viewStory(storyId, ownerId);

        verify(storyViewRepository).save(argThat(view -> view.getId().getStoryId().equals(storyId)
                && view.getId().getViewerId().equals(viewerId)));
        verify(storyViewRepository, never()).existsByIdStoryIdAndIdViewerId(storyId, ownerId);
    }

    @Test
    void blockedViewerCannotRecordView() {
        when(storyRepository.findById(storyId))
                .thenReturn(Optional.of(story(Visibility.PUBLIC, Instant.now().plusSeconds(3600))));
        when(authServiceClient.isMutuallyBlocked(viewerId, ownerId)).thenReturn(true);

        assertThatThrownBy(() -> storyService.viewStory(storyId, viewerId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Story not found");
        verifyNoInteractions(storyViewRepository);
    }

    @Test
    void feedExcludesBlockedFollowedAuthorsAndQueriesOnlyFeedVisibilities() {
        var blocked = UUID.randomUUID();
        var pageable = PageRequest.of(0, 5);
        var story = story(Visibility.PUBLIC, Instant.now().plusSeconds(3600));
        when(followRepository.findAcceptedFollowingIds(viewerId)).thenReturn(List.of(ownerId, blocked));
        when(authServiceClient.getMutualBlockedUserIds(viewerId)).thenReturn(List.of(blocked));
        when(storyRepository.findActiveStoriesForFeed(eq(List.of(viewerId, ownerId)), any(Instant.class),
                eq(List.of(Visibility.PUBLIC, Visibility.FOLLOWERS)), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(story), pageable, 6));

        var feed = storyService.getStoryFeed(viewerId, pageable);

        assertThat(feed.getTotalElements()).isEqualTo(6);
        assertThat(feed.getContent()).singleElement()
                .satisfies(response -> assertThat(response.getId()).isEqualTo(storyId.toString()));
    }

    @Test
    void nonOwnerCannotDeleteOrListViewers() {
        var story = story(Visibility.PUBLIC, Instant.now().plusSeconds(3600));
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        assertThatThrownBy(() -> storyService.deleteStory(storyId, viewerId)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> storyService.getViewers(storyId, viewerId, PageRequest.of(0, 5)))
                .isInstanceOf(AccessDeniedException.class);
        verify(storyRepository, never()).delete(any());
        verifyNoInteractions(storyViewRepository);

        storyService.deleteStory(storyId, ownerId);
        verify(storyRepository).delete(story);
    }

    @Test
    void archiveUsesAnExpiryCutoffAndMarksOwnersStoryViewed() {
        var expired = story(Visibility.PRIVATE, Instant.EPOCH);
        var pageable = PageRequest.of(0, 4);
        when(storyRepository.findByAuthorIdAndExpiresAtLessThanEqualOrderByCreatedAtDesc(
                eq(ownerId), any(Instant.class), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(expired), pageable, 6));
        var before = Instant.now();

        var page = storyService.getMyArchivedStories(ownerId, pageable);

        assertThat(page.getTotalElements()).isEqualTo(6);
        assertThat(page.getContent()).singleElement().satisfies(response -> {
            assertThat(response.getId()).isEqualTo(storyId.toString());
            assertThat(response.isViewedByMe()).isTrue();
        });
        var cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(storyRepository).findByAuthorIdAndExpiresAtLessThanEqualOrderByCreatedAtDesc(
                eq(ownerId), cutoff.capture(), eq(pageable));
        assertThat(cutoff.getValue()).isBetween(before, Instant.now());
        verifyNoInteractions(storyViewRepository);
    }

    private Story story(Visibility visibility, Instant expiresAt) {
        var story = new Story();
        story.setId(storyId);
        story.setAuthorId(ownerId);
        story.setVisibility(visibility);
        story.setMediaType(StoryMediaType.IMAGE);
        story.setExpiresAt(expiresAt);
        return story;
    }

    @Test
    void expiredStoryDoesNotRecordAViewEvenForAnUnblockedViewer() {
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story(Visibility.PUBLIC, Instant.EPOCH)));

        storyService.viewStory(storyId, viewerId);

        verify(authServiceClient).isMutuallyBlocked(viewerId, ownerId);
        verifyNoInteractions(storyViewRepository);
    }

    @Test
    void acceptedCloseFriendCanReadMediaAndAuthorInformation() {
        var story = story(Visibility.CLOSE_FRIENDS, Instant.now().plusSeconds(3600));
        var mediaId = UUID.randomUUID();
        story.setMediaId(mediaId);
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));
        when(closeFriendRepository.existsByIdOwnerIdAndIdFriendId(ownerId, viewerId)).thenReturn(true);
        when(authServiceClient.getUserSummary(ownerId))
                .thenReturn(AuthServiceClient.UserSummary.builder().username("story-owner").build());

        var result = storyService.getStory(storyId, viewerId);

        assertThat(result.getId()).isEqualTo(storyId.toString());
        assertThat(result.getMediaId()).isEqualTo(mediaId.toString());
        assertThat(result.getAuthorUsername()).isEqualTo("story-owner");
        verifyNoInteractions(followRepository);
    }

    @Test
    void missingStoryCannotBeDeletedOrViewed() {
        assertThatThrownBy(() -> storyService.deleteStory(storyId, ownerId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Story not found");
        assertThatThrownBy(() -> storyService.viewStory(storyId, viewerId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Story not found");

        verify(storyRepository, never()).delete(any());
        verifyNoInteractions(storyViewRepository);
    }

    @Test
    void ownStoryHistoryPreservesPageOrderAndIncludesExpiredStories() {
        var expired = story(Visibility.PRIVATE, Instant.EPOCH);
        var active = story(Visibility.PUBLIC, Instant.now().plusSeconds(3600));
        active.setId(UUID.randomUUID());
        var pageable = PageRequest.of(0, 2);
        when(storyRepository.findByAuthorIdOrderByCreatedAtDesc(ownerId, pageable))
                .thenReturn(new PageImpl<>(List.of(active, expired), pageable, 2));

        var result = storyService.getMyAllStories(ownerId, pageable);

        assertThat(result.getContent()).extracting(StoryResponse::getId)
                .containsExactly(active.getId().toString(), expired.getId().toString());
        assertThat(result.getContent()).allSatisfy(story -> assertThat(story.isViewedByMe()).isTrue());
        assertThat(result.getPageable()).isEqualTo(pageable);
        verifyNoInteractions(storyViewRepository, followRepository, closeFriendRepository);
    }
}
