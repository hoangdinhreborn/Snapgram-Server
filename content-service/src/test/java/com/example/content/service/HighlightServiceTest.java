package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.dto.story.CreateHighlightRequest;
import com.example.content.entity.*;
import com.example.content.exception.AccessDeniedException;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HighlightServiceTest {
    @Mock HighlightRepository highlightRepository;
    @Mock HighlightItemRepository highlightItemRepository;
    @Mock StoryRepository storyRepository;
    @Mock AuthServiceClient authServiceClient;
    @InjectMocks HighlightService service;

    private final UUID ownerId = UUID.randomUUID();
    private final UUID viewerId = UUID.randomUUID();
    private final UUID highlightId = UUID.randomUUID();
    private final UUID storyId = UUID.randomUUID();

    @Test
    void createsHighlightWithTrimmedNameAndFirstStoryAsDefaultCover() {
        var request = new CreateHighlightRequest();
        request.setName("  Travel  ");
        request.setStoryIds(List.of(storyId));
        when(highlightRepository.save(any())).thenAnswer(invocation -> {
            Highlight saved = invocation.getArgument(0);
            saved.setId(highlightId);
            return saved;
        });
        var story = story();
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        var response = service.createHighlight(ownerId, request);

        assertThat(response.getName()).isEqualTo("Travel");
        assertThat(response.getCoverStoryId()).isEqualTo(storyId.toString());
        assertThat(response.getCoverMediaUrl()).isEqualTo(story.getMediaUrl());
        assertThat(response.getStoryCount()).isEqualTo(1);
        verify(highlightItemRepository).save(argThat(item -> item.getId().equals(item(storyId).getId())));
    }

    @Test
    void blockedViewerCannotListHighlightsOrLoadTheirDetails() {
        when(authServiceClient.isMutuallyBlocked(viewerId, ownerId)).thenReturn(true);
        assertThat(service.getUserHighlights(ownerId, viewerId)).isEmpty();
        verifyNoInteractions(highlightRepository);

        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight()));
        assertThatThrownBy(() -> service.getHighlightDetail(highlightId, viewerId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Highlight not found");
        verifyNoInteractions(highlightItemRepository, storyRepository);
    }

    @Test
    void detailSkipsMissingStoriesAndUsesFirstAvailableStoryForCover() {
        var story = story();
        var missingId = UUID.randomUUID();
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight()));
        when(highlightItemRepository.findByIdHighlightIdOrderByCreatedAtDesc(highlightId))
                .thenReturn(List.of(item(missingId), item(storyId)));
        when(storyRepository.findById(missingId)).thenReturn(Optional.empty());
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        var detail = service.getHighlightDetail(highlightId, viewerId);

        assertThat(detail.getStoryCount()).isEqualTo(1);
        assertThat(detail.getCoverMediaUrl()).isEqualTo(story.getMediaUrl());
        assertThat(detail.getStories()).singleElement()
                .satisfies(response -> assertThat(response.getId()).isEqualTo(storyId.toString()));
    }

    @Test
    void highlightListFallsBackToLatestItemIfConfiguredCoverIsMissing() {
        var highlight = highlight();
        var missingCoverId = UUID.randomUUID();
        highlight.setCoverStoryId(missingCoverId);
        var story = story();
        when(highlightRepository.findByUserIdOrderByCreatedAtDesc(ownerId)).thenReturn(List.of(highlight));
        when(highlightItemRepository.findByIdHighlightIdOrderByCreatedAtDesc(highlightId))
                .thenReturn(List.of(item(storyId)));
        when(storyRepository.findById(missingCoverId)).thenReturn(Optional.empty());
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        assertThat(service.getUserHighlights(ownerId, viewerId)).singleElement().satisfies(response -> {
            assertThat(response.getCoverMediaUrl()).isEqualTo(story.getMediaUrl());
            assertThat(response.getStoryCount()).isEqualTo(1);
        });
    }

    @Test
    void addingFirstStorySetsCoverAndDuplicateDoesNotPersistAgain() {
        var highlight = highlight();
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight));
        var itemId = item(storyId).getId();
        when(highlightItemRepository.existsById(itemId)).thenReturn(false, true);

        service.addStoryToHighlight(highlightId, storyId, ownerId);
        service.addStoryToHighlight(highlightId, storyId, ownerId);

        assertThat(highlight.getCoverStoryId()).isEqualTo(storyId);
        verify(highlightRepository).save(highlight);
        verify(highlightItemRepository).save(argThat(item -> itemId.equals(item.getId())));
    }

    @Test
    void removingCoverPromotesNewestRemainingItem() {
        var highlight = highlight();
        highlight.setCoverStoryId(storyId);
        var nextId = UUID.randomUUID();
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight));
        when(highlightItemRepository.findByIdHighlightIdOrderByCreatedAtDesc(highlightId))
                .thenReturn(List.of(item(nextId), item(UUID.randomUUID())));

        service.removeStoryFromHighlight(highlightId, storyId, ownerId);

        assertThat(highlight.getCoverStoryId()).isEqualTo(nextId);
        verify(highlightItemRepository).deleteByIdHighlightIdAndIdStoryId(highlightId, storyId);
        verify(highlightRepository).save(highlight);
    }

    @Test
    void nonOwnerCannotEditOrDeleteHighlight() {
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight()));

        assertThatThrownBy(() -> service.addStoryToHighlight(highlightId, storyId, viewerId))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.removeStoryFromHighlight(highlightId, storyId, viewerId))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.deleteHighlight(highlightId, viewerId))
                .isInstanceOf(AccessDeniedException.class);

        verifyNoInteractions(highlightItemRepository);
        verify(highlightRepository, never()).save(any());
        verify(highlightRepository, never()).delete(any());
    }

    @Test
    void removingLastStoryClearsCover() {
        var highlight = highlight();
        highlight.setCoverStoryId(storyId);
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight));

        service.removeStoryFromHighlight(highlightId, storyId, ownerId);

        assertThat(highlight.getCoverStoryId()).isNull();
        var writes = inOrder(highlightItemRepository, highlightRepository);
        writes.verify(highlightItemRepository).deleteByIdHighlightIdAndIdStoryId(highlightId, storyId);
        writes.verify(highlightRepository).save(highlight);
    }

    @Test
    void ownerCanDeleteHighlight() {
        var highlight = highlight();
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight));

        service.deleteHighlight(highlightId, ownerId);

        verify(highlightRepository).delete(highlight);
    }

    private Highlight highlight() {
        var highlight = new Highlight();
        highlight.setId(highlightId);
        highlight.setUserId(ownerId);
        return highlight;
    }

    private Story story() {
        var story = new Story();
        story.setId(storyId);
        story.setAuthorId(ownerId);
        story.setVisibility(Visibility.PUBLIC);
        story.setMediaType(StoryMediaType.IMAGE);
        story.setMediaUrl("https://example.test/story");
        return story;
    }

    private HighlightItem item(UUID id) {
        var key = new HighlightItem.HighlightItemId();
        key.setHighlightId(highlightId);
        key.setStoryId(id);
        var item = new HighlightItem();
        item.setId(key);
        return item;
    }

    @Test
    void removingNonCoverStoryLeavesTheCurrentCoverUntouched() {
        var highlight = highlight();
        highlight.setCoverStoryId(storyId);
        var otherStory = UUID.randomUUID();
        when(highlightRepository.findById(highlightId)).thenReturn(Optional.of(highlight));

        service.removeStoryFromHighlight(highlightId, otherStory, ownerId);

        assertThat(highlight.getCoverStoryId()).isEqualTo(storyId);
        verify(highlightItemRepository).deleteByIdHighlightIdAndIdStoryId(highlightId, otherStory);
        verify(highlightItemRepository, never()).findByIdHighlightIdOrderByCreatedAtDesc(any());
        verify(highlightRepository, never()).save(any());
    }

    @Test
    void absentHighlightCannotBeModified() {
        assertThatThrownBy(() -> service.addStoryToHighlight(highlightId, storyId, ownerId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Highlight not found");
        verifyNoInteractions(highlightItemRepository, storyRepository, authServiceClient);
    }

    @Test
    void anonymousListingKeepsKnownCoverEvenWithoutHighlightItems() {
        var highlight = highlight();
        highlight.setCoverStoryId(storyId);
        var story = story();
        when(highlightRepository.findByUserIdOrderByCreatedAtDesc(ownerId)).thenReturn(List.of(highlight));
        when(storyRepository.findById(storyId)).thenReturn(Optional.of(story));

        assertThat(service.getUserHighlights(ownerId, null)).singleElement().satisfies(response -> {
            assertThat(response.getCoverStoryId()).isEqualTo(storyId.toString());
            assertThat(response.getCoverMediaUrl()).isEqualTo(story.getMediaUrl());
            assertThat(response.getStoryCount()).isZero();
        });
        verifyNoInteractions(authServiceClient);
    }
}
