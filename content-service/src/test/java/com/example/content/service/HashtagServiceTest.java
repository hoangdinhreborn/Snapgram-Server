package com.example.content.service;

import com.example.content.dto.hashtag.HashtagResponse;
import com.example.content.entity.*;
import com.example.content.exception.ContentNotFoundException;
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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HashtagServiceTest {
    @Mock HashtagRepository hashtagRepository;
    @Mock PostHashtagRepository postHashtagRepository;
    @Mock PostRepository postRepository;
    @Mock PostMediaRepository postMediaRepository;
    @InjectMocks HashtagService service;

    @Test
    void ignoresBlankSearchWithoutQueryingRepository() {
        assertThat(service.searchHashtags(null)).isEmpty();
        assertThat(service.searchHashtags("  ")).isEmpty();
        verifyNoInteractions(hashtagRepository);
    }

    @Test
    void normalizesPrefixAndPreservesRepositoryRankingUpToTwentyResults() {
        var tags = IntStream.range(0, 21).mapToObj(index -> {
            var tag = new Hashtag();
            tag.setId(UUID.randomUUID());
            tag.setTag("sun_set" + index);
            return tag;
        }).toList();
        when(hashtagRepository.findByTagStartingWithIgnoreCaseOrderByPostCountDesc("sun_set")).thenReturn(tags);

        assertThat(service.searchHashtags(" #SUN_SET! ")).extracting(HashtagResponse::getTag)
                .containsExactlyElementsOf(tags.subList(0, 20).stream().map(Hashtag::getTag).toList());
    }

    @Test
    void missingHashtagStopsBeforeLoadingPosts() {
        assertThatThrownBy(() -> service.getPostsByHashtag("missing", PageRequest.of(0, 5)))
                .isInstanceOf(ContentNotFoundException.class).hasMessageContaining("missing");
        verifyNoInteractions(postHashtagRepository, postRepository, postMediaRepository);
    }

    @Test
    void filtersPrivateAndMissingPostsAndUsesFirstMediaAsFallback() {
        var tag = new Hashtag();
        tag.setId(UUID.randomUUID());
        var publicPost = new Post();
        publicPost.setId(UUID.randomUUID());
        publicPost.setAuthorId(UUID.randomUUID());
        publicPost.setVisibility(Visibility.PUBLIC);
        publicPost.setContentType(PostType.IMAGE);
        publicPost.setStatus(PostStatus.PUBLISHED);
        var privatePost = new Post();
        privatePost.setVisibility(Visibility.PRIVATE);
        var privateId = UUID.randomUUID();
        var missingId = UUID.randomUUID();
        var pageable = PageRequest.of(0, 3);
        var media = new PostMedia();
        media.setId(UUID.randomUUID());
        media.setPost(publicPost);
        media.setMediaType(PostMediaType.IMAGE);
        media.setMediaUrl("https://example.test/image");
        when(hashtagRepository.findByTagIgnoreCase("Travel")).thenReturn(Optional.of(tag));
        when(postHashtagRepository.findPostIdsByHashtagId(tag.getId(), pageable))
                .thenReturn(new PageImpl<>(List.of(privateId, publicPost.getId(), missingId), pageable, 7));
        when(postRepository.findByIdAndStatusNot(privateId, PostStatus.DELETED)).thenReturn(Optional.of(privatePost));
        when(postRepository.findByIdAndStatusNot(publicPost.getId(), PostStatus.DELETED))
                .thenReturn(Optional.of(publicPost));
        when(postMediaRepository.findByPostIdInOrderBySortOrderAsc(List.of(publicPost.getId())))
                .thenReturn(List.of(media));

        var page = service.getPostsByHashtag("Travel", pageable);

        assertThat(page.getTotalElements()).isEqualTo(7);
        assertThat(page.getContent()).singleElement().satisfies(post -> {
            assertThat(post.getId()).isEqualTo(publicPost.getId().toString());
            assertThat(post.getMediaUrl()).isEqualTo(media.getMediaUrl());
            assertThat(post.getMediaItems()).singleElement()
                    .satisfies(item -> assertThat(item.getMediaType()).isEqualTo("IMAGE"));
        });
    }

    @Test
    void hashtagPageWithNoVisiblePostsSkipsMediaBatch() {
        var tag = new Hashtag();
        tag.setId(UUID.randomUUID());
        var privatePost = new Post();
        privatePost.setId(UUID.randomUUID());
        privatePost.setVisibility(Visibility.PRIVATE);
        var pageable = PageRequest.of(0, 4);
        when(hashtagRepository.findByTagIgnoreCase("travel")).thenReturn(Optional.of(tag));
        when(postHashtagRepository.findPostIdsByHashtagId(tag.getId(), pageable))
                .thenReturn(new PageImpl<>(List.of(privatePost.getId()), pageable, 1));
        when(postRepository.findByIdAndStatusNot(privatePost.getId(), PostStatus.DELETED))
                .thenReturn(Optional.of(privatePost));

        var page = service.getPostsByHashtag("travel", pageable);

        assertThat(page.getContent()).isEmpty();
        assertThat(page.getPageable()).isEqualTo(pageable);
        verifyNoInteractions(postMediaRepository);
    }

    @Test
    void publicHashtagResultKeepsStoredCoverAndMapsAttachmentId() {
        var tag = new Hashtag();
        tag.setId(UUID.randomUUID());
        var post = new Post();
        post.setId(UUID.randomUUID());
        post.setAuthorId(UUID.randomUUID());
        post.setStatus(PostStatus.PUBLISHED);
        post.setContentType(PostType.IMAGE);
        post.setVisibility(Visibility.PUBLIC);
        post.setMediaId(UUID.randomUUID());
        post.setMediaUrl("https://example.test/cover");
        var media = new PostMedia();
        media.setId(UUID.randomUUID());
        media.setMediaId(UUID.randomUUID());
        media.setMediaType(PostMediaType.IMAGE);
        media.setMediaUrl("https://example.test/attachment");
        media.setPost(post);
        var pageable = PageRequest.of(0, 3);
        when(hashtagRepository.findByTagIgnoreCase("travel")).thenReturn(Optional.of(tag));
        when(postHashtagRepository.findPostIdsByHashtagId(tag.getId(), pageable))
                .thenReturn(new PageImpl<>(List.of(post.getId()), pageable, 1));
        when(postRepository.findByIdAndStatusNot(post.getId(), PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(postMediaRepository.findByPostIdInOrderBySortOrderAsc(List.of(post.getId()))).thenReturn(List.of(media));

        assertThat(service.getPostsByHashtag("travel", pageable).getContent()).singleElement().satisfies(result -> {
            assertThat(result.getMediaUrl()).isEqualTo(post.getMediaUrl());
            assertThat(result.getMediaId()).isEqualTo(post.getMediaId().toString());
            assertThat(result.getMediaItems()).singleElement()
                    .satisfies(item -> assertThat(item.getMediaId()).isEqualTo(media.getMediaId().toString()));
        });
    }
}
