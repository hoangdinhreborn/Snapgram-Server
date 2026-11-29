package com.example.content.service;

import com.example.content.dto.post.SavePostRequest;
import com.example.content.dto.post.CreateCollectionRequest;
import com.example.content.entity.*;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.exception.DuplicateResourceException;
import com.example.content.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SavedPostServiceTest {
    @Mock SavedPostRepository savedPostRepository;
    @Mock CollectionRepository collectionRepository;
    @Mock PostRepository postRepository;
    @InjectMocks SavedPostService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID postId = UUID.randomUUID();
    private final UUID collectionId = UUID.randomUUID();

    @Test
    void savesPostWithoutCollectionWhenBodyIsAbsent() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(new Post()));

        service.savePost(userId, postId, null);

        verify(savedPostRepository).save(argThat(saved -> saved.getId().getUserId().equals(userId)
                && saved.getId().getPostId().equals(postId) && saved.getCollectionId() == null));
        verifyNoInteractions(collectionRepository);
    }

    @Test
    void missingPostStopsBeforeLookingUpSavedEntriesOrCollections() {
        assertThatThrownBy(() -> service.savePost(userId, postId, null))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Post not found");

        verify(postRepository).findByIdAndStatusNot(postId, PostStatus.DELETED);
        verifyNoInteractions(savedPostRepository, collectionRepository);
    }

    @Test
    void checksCollectionOwnershipBeforeSavingPost() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(new Post()));
        when(collectionRepository.findByIdAndUserId(collectionId, userId)).thenReturn(Optional.of(new Collection()));
        var request = new SavePostRequest();
        request.setCollectionId(collectionId);

        service.savePost(userId, postId, request);

        verify(savedPostRepository).save(argThat(saved -> collectionId.equals(saved.getCollectionId())));
    }

    @Test
    void rejectsInaccessibleCollectionWithoutSaving() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(new Post()));
        var request = new SavePostRequest();
        request.setCollectionId(collectionId);

        assertThatThrownBy(() -> service.savePost(userId, postId, request))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Collection not found");
        verify(savedPostRepository, never()).save(any());
    }

    @Test
    void duplicateSavedPostDoesNotWriteOrLookUpCollection() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(new Post()));
        when(savedPostRepository.existsByIdUserIdAndIdPostId(userId, postId)).thenReturn(true);

        assertThatThrownBy(() -> service.savePost(userId, postId, null)).isInstanceOf(DuplicateResourceException.class);
        verify(savedPostRepository, never()).save(any());
        verifyNoInteractions(collectionRepository);
    }

    @Test
    void unsavingTwiceOnlyDeletesExistingEntry() {
        when(savedPostRepository.existsByIdUserIdAndIdPostId(userId, postId)).thenReturn(true, false);

        service.unsavePost(userId, postId);
        service.unsavePost(userId, postId);

        verify(savedPostRepository).deleteByIdUserIdAndIdPostId(userId, postId);
    }

    @Test
    void savedPostPageFiltersDeletedAndMissingPostsWhileKeepingReportedTotal() {
        var live = new Post();
        live.setId(postId);
        live.setAuthorId(userId);
        live.setContentType(PostType.IMAGE);
        live.setVisibility(Visibility.PUBLIC);
        live.setStatus(PostStatus.PUBLISHED);
        var deleted = new Post();
        deleted.setStatus(PostStatus.DELETED);
        var deletedId = UUID.randomUUID();
        var missingId = UUID.randomUUID();
        var pageable = PageRequest.of(0, 3);
        when(savedPostRepository.findByIdUserIdOrderBySavedAtDesc(userId, pageable))
                .thenReturn(new PageImpl<>(List.of(saved(postId), saved(deletedId), saved(missingId)), pageable, 8));
        when(postRepository.findById(postId)).thenReturn(Optional.of(live));
        when(postRepository.findById(deletedId)).thenReturn(Optional.of(deleted));

        var page = service.getSavedPosts(userId, pageable);

        assertThat(page.getTotalElements()).isEqualTo(8);
        assertThat(page.getContent()).singleElement()
                .satisfies(post -> assertThat(post.getId()).isEqualTo(postId.toString()));
    }

    @Test
    void createsPrivateCollectionAndReturnsOnlyTheOwnersCollections() {
        var request = new CreateCollectionRequest();
        request.setName("Travel");
        request.setPrivate(true);
        var collection = new Collection();
        collection.setId(collectionId);
        collection.setUserId(userId);
        collection.setName("Travel");
        collection.setPrivate(true);
        when(collectionRepository.save(any())).thenReturn(collection);
        when(collectionRepository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(collection));

        var created = service.createCollection(userId, request);

        verify(collectionRepository).save(argThat(value -> userId.equals(value.getUserId())
                && value.isPrivate() && value.getName().equals("Travel")));
        assertThat(created.getId()).isEqualTo(collectionId.toString());
        assertThat(service.getMyCollections(userId)).containsExactly(created);
    }

    @Test
    void deletesCollectionOnlyForItsOwner() {
        var collection = new Collection();
        var otherUser = UUID.randomUUID();
        when(collectionRepository.findByIdAndUserId(collectionId, userId)).thenReturn(Optional.of(collection));
        when(collectionRepository.findByIdAndUserId(collectionId, otherUser)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteCollection(collectionId, otherUser))
                .isInstanceOf(ContentNotFoundException.class);
        verify(collectionRepository, never()).delete(any());
        service.deleteCollection(collectionId, userId);

        verify(collectionRepository).delete(collection);
    }

    private SavedPost saved(UUID id) {
        var key = new SavedPost.SavedPostId();
        key.setUserId(userId);
        key.setPostId(id);
        var saved = new SavedPost();
        saved.setId(key);
        return saved;
    }

    @Test
    void persistenceFailureIsReturnedToCallerWithoutAttemptingAnotherWrite() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(new Post()));
        var error = new IllegalStateException("save failed");
        when(savedPostRepository.save(any())).thenThrow(error);

        assertThatThrownBy(() -> service.savePost(userId, postId, null)).isSameAs(error);
        verify(savedPostRepository).save(argThat(saved -> saved.getId().getUserId().equals(userId)
                && saved.getId().getPostId().equals(postId)));
        verifyNoInteractions(collectionRepository);
    }

    @Test
    void savedPostAndCollectionResponsesPreserveMediaAndCoverIds() {
        var mediaId = UUID.randomUUID();
        var post = new Post();
        post.setId(postId);
        post.setAuthorId(userId);
        post.setContentType(PostType.IMAGE);
        post.setStatus(PostStatus.PUBLISHED);
        post.setVisibility(Visibility.PUBLIC);
        post.setMediaId(mediaId);
        var collection = new Collection();
        collection.setId(collectionId);
        collection.setUserId(userId);
        collection.setCoverPostId(postId);
        var pageable = PageRequest.of(0, 2);
        when(savedPostRepository.findByIdUserIdOrderBySavedAtDesc(userId, pageable))
                .thenReturn(new PageImpl<>(List.of(saved(postId)), pageable, 1));
        when(postRepository.findById(postId)).thenReturn(Optional.of(post));
        when(collectionRepository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(collection));

        assertThat(service.getSavedPosts(userId, pageable).getContent()).singleElement()
                .satisfies(result -> assertThat(result.getMediaId()).isEqualTo(mediaId.toString()));
        assertThat(service.getMyCollections(userId)).singleElement()
                .satisfies(result -> assertThat(result.getCoverPostId()).isEqualTo(postId.toString()));
    }
}
