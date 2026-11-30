package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.client.RecommenderClient;
import com.example.content.dto.follow.FollowCountsResponse;
import com.example.content.dto.follow.FollowResponse;
import com.example.content.dto.follow.FollowStatusResponse;
import com.example.content.entity.*;
import com.example.content.event.FollowEvent;
import com.example.content.exception.AccessDeniedException;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PrivateAccountAccessTest {

    @Mock private FollowRepository followRepository;
    @Mock private UserPrivacyViewRepository userPrivacyViewRepository;
    @Mock private CloseFriendRepository closeFriendRepository;
    @Mock private AuthServiceClient authServiceClient;
    @Mock private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock private PostRepository postRepository;
    @Mock private PostMediaRepository postMediaRepository;
    @Mock private MuteRepository muteRepository;
    @Mock private HashtagRepository hashtagRepository;
    @Mock private PostHashtagRepository postHashtagRepository;
    @Mock private PostMentionRepository postMentionRepository;
    @Mock private InteractionRepository interactionRepository;
    @Mock private SavedPostRepository savedPostRepository;
    @Mock private RecommenderClient recommenderClient;
    @Mock private HighlightRepository highlightRepository;
    @Mock private HighlightItemRepository highlightItemRepository;
    @Mock private StoryRepository storyRepository;

    private PrivacyAccessService privacyAccessService;
    private FollowService followService;
    private PostService postService;
    private HighlightService highlightService;

    private final UUID privateOwner = UUID.randomUUID();
    private final UUID stranger = UUID.randomUUID();
    private final UUID acceptedFollower = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        privacyAccessService = new PrivacyAccessService(
                userPrivacyViewRepository, followRepository, closeFriendRepository, authServiceClient);
        followService = new FollowService(
                followRepository, userPrivacyViewRepository, kafkaTemplate, authServiceClient, privacyAccessService);
        MentionService mentionService = new MentionService(
                authServiceClient, userPrivacyViewRepository, followRepository, closeFriendRepository);
        postService = new PostService(postRepository, postMediaRepository, followRepository,
                muteRepository, closeFriendRepository, hashtagRepository, postHashtagRepository, postMentionRepository,
                interactionRepository, savedPostRepository, kafkaTemplate, recommenderClient, authServiceClient,
                mentionService, new NotificationEventPublisher(kafkaTemplate), privacyAccessService);
        highlightService = new HighlightService(
                highlightRepository, highlightItemRepository, storyRepository, authServiceClient, privacyAccessService);
    }

    private UserPrivacyView privateView(UUID userId) {
        UserPrivacyView view = new UserPrivacyView();
        view.setUserId(userId);
        view.setPrivate(true);
        return view;
    }

    @Test
    void followPrivateAccountCreatesPendingWithDistinctEventIdAndFollowingFalse() {
        UUID followId = UUID.randomUUID();
        when(userPrivacyViewRepository.findById(privateOwner)).thenReturn(Optional.of(privateView(privateOwner)));
        when(followRepository.findByFollowerIdAndFollowingId(stranger, privateOwner)).thenReturn(Optional.empty());
        when(followRepository.save(any(Follow.class))).thenAnswer(inv -> {
            Follow f = inv.getArgument(0);
            if (f.getId() == null) f.setId(followId);
            if (f.getCreatedAt() == null) f.setCreatedAt(Instant.now());
            return f;
        });

        FollowResponse pending = followService.follow(stranger, privateOwner);
        assertThat(pending.getStatus()).isEqualTo("PENDING");

        Follow savedPending = new Follow();
        savedPending.setId(followId);
        savedPending.setFollowerId(stranger);
        savedPending.setFollowingId(privateOwner);
        savedPending.setStatus(FollowStatus.PENDING);

        when(followRepository.findByFollowerIdAndFollowingId(stranger, privateOwner)).thenReturn(Optional.of(savedPending));
        FollowStatusResponse statusPending = followService.getFollowStatus(stranger, privateOwner);
        assertThat(statusPending.isFollowing()).isFalse();
        assertThat(statusPending.getStatus()).isEqualTo("PENDING");

        when(followRepository.findById(followId)).thenReturn(Optional.of(savedPending));
        FollowResponse accepted = followService.acceptRequest(followId, privateOwner);
        assertThat(accepted.getStatus()).isEqualTo("ACCEPTED");

        FollowStatusResponse statusAccepted = followService.getFollowStatus(stranger, privateOwner);
        assertThat(statusAccepted.isFollowing()).isTrue();
        assertThat(statusAccepted.getStatus()).isEqualTo("ACCEPTED");

        ArgumentCaptor<FollowEvent> captor = ArgumentCaptor.forClass(FollowEvent.class);
        verify(kafkaTemplate, times(2)).send(eq("follow.events"), eq(stranger.toString()), captor.capture());
        List<FollowEvent> sent = captor.getAllValues();
        assertThat(sent.get(0).getStatus()).isEqualTo("PENDING");
        assertThat(sent.get(1).getStatus()).isEqualTo("ACCEPTED");
        assertThat(sent.get(0).getEventId()).isNotEqualTo(sent.get(1).getEventId());
    }

    @Test
    void followRejectsMutuallyBlockedUsers() {
        when(authServiceClient.isMutuallyBlocked(stranger, privateOwner)).thenReturn(true);
        assertThatThrownBy(() -> followService.follow(stranger, privateOwner))
                .isInstanceOf(ContentNotFoundException.class);
        verify(followRepository, never()).save(any());
    }

    @Test
    void batchFollowStatusesDistinguishesAcceptedPendingSelfAndNone() {
        UUID pendingTarget = UUID.randomUUID();
        UUID noneTarget = UUID.randomUUID();

        Follow accepted = new Follow();
        accepted.setFollowerId(stranger);
        accepted.setFollowingId(acceptedFollower);
        accepted.setStatus(FollowStatus.ACCEPTED);

        Follow pending = new Follow();
        pending.setFollowerId(stranger);
        pending.setFollowingId(pendingTarget);
        pending.setStatus(FollowStatus.PENDING);

        when(followRepository.findByFollowerIdAndFollowingIdIn(eq(stranger), any()))
                .thenReturn(List.of(accepted, pending));

        Map<String, FollowStatusResponse> statuses = followService.getFollowStatuses(
                stranger, List.of(stranger, acceptedFollower, pendingTarget, noneTarget));

        assertThat(statuses.get(stranger.toString()).getStatus()).isEqualTo("SELF");
        assertThat(statuses.get(acceptedFollower.toString()).isFollowing()).isTrue();
        assertThat(statuses.get(acceptedFollower.toString()).getStatus()).isEqualTo("ACCEPTED");
        assertThat(statuses.get(pendingTarget.toString()).isFollowing()).isFalse();
        assertThat(statuses.get(pendingTarget.toString()).getStatus()).isEqualTo("PENDING");
        assertThat(statuses.get(noneTarget.toString()).isFollowing()).isFalse();
        assertThat(statuses.get(noneTarget.toString()).getStatus()).isNull();
    }

    @Test
    void privateAccountBlocksStrangerFromFollowersListPostsHighlightsAndStories() {
        when(userPrivacyViewRepository.findById(privateOwner)).thenReturn(Optional.of(privateView(privateOwner)));
        when(followRepository.existsByFollowerIdAndFollowingIdAndStatus(stranger, privateOwner, FollowStatus.ACCEPTED))
                .thenReturn(false);

        // Followers / Following lists denied for stranger
        assertThatThrownBy(() -> followService.getFollowers(privateOwner, stranger, PageRequest.of(0, 20)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> followService.getFollowing(privateOwner, stranger, PageRequest.of(0, 20)))
                .isInstanceOf(AccessDeniedException.class);

        // Counts still accessible on profile header
        when(followRepository.countByFollowingIdAndStatus(privateOwner, FollowStatus.ACCEPTED)).thenReturn(12L);
        when(followRepository.countByFollowerIdAndStatus(privateOwner, FollowStatus.ACCEPTED)).thenReturn(5L);
        FollowCountsResponse counts = followService.getFollowCounts(privateOwner, stranger);
        assertThat(counts.getFollowersCount()).isEqualTo(12L);
        assertThat(counts.getFollowingCount()).isEqualTo(5L);

        // Direct post read denied even when post visibility is PUBLIC
        Post post = new Post();
        post.setId(UUID.randomUUID());
        post.setAuthorId(privateOwner);
        post.setVisibility(Visibility.PUBLIC);
        assertThatThrownBy(() -> privacyAccessService.assertCanViewPost(post, stranger))
                .isInstanceOf(AccessDeniedException.class);

        // Direct story read denied even when story visibility is PUBLIC
        Story story = new Story();
        story.setId(UUID.randomUUID());
        story.setAuthorId(privateOwner);
        story.setVisibility(Visibility.PUBLIC);
        assertThatThrownBy(() -> privacyAccessService.assertCanViewStory(story, stranger))
                .isInstanceOf(AccessDeniedException.class);

        // User posts endpoint returns empty content (no leak) while preserving post count
        when(postRepository.countByAuthorIdAndStatusNot(privateOwner, PostStatus.DELETED)).thenReturn(7L);
        Page<?> userPosts = postService.getUserPosts(privateOwner, stranger, PageRequest.of(0, 20));
        assertThat(userPosts.getContent()).isEmpty();
        assertThat(userPosts.getTotalElements()).isEqualTo(7L);

        // Highlights hidden from stranger
        assertThat(highlightService.getUserHighlights(privateOwner, stranger)).isEmpty();
        Highlight hl = new Highlight();
        hl.setId(UUID.randomUUID());
        hl.setUserId(privateOwner);
        when(highlightRepository.findById(hl.getId())).thenReturn(Optional.of(hl));
        assertThatThrownBy(() -> highlightService.getHighlightDetail(hl.getId(), stranger))
                .isInstanceOf(AccessDeniedException.class);

        // Accepted follower CAN view post & story
        when(followRepository.existsByFollowerIdAndFollowingIdAndStatus(acceptedFollower, privateOwner, FollowStatus.ACCEPTED))
                .thenReturn(true);
        assertThat(privacyAccessService.canViewPost(post, acceptedFollower)).isTrue();
        privacyAccessService.assertCanViewStory(story, acceptedFollower);
    }

    @Test
    void exploreAndReelsExcludePrivateAccountsFromNonFollowers() {
        when(userPrivacyViewRepository.findPrivateUserIds()).thenReturn(List.of(privateOwner));
        when(followRepository.findAcceptedFollowingIds(stranger)).thenReturn(List.of());
        when(authServiceClient.getMutualBlockedUserIds(stranger)).thenReturn(List.of());
        when(postRepository.findReelsExcludingAuthors(any(), eq(PostStatus.PUBLISHED), eq(Visibility.PUBLIC),
                eq(List.of(privateOwner)), any())).thenReturn(new PageImpl<>(List.of()));

        postService.getReels(stranger, PageRequest.of(0, 10));
        verify(postRepository).findReelsExcludingAuthors(any(), eq(PostStatus.PUBLISHED), eq(Visibility.PUBLIC),
                eq(List.of(privateOwner)), any());

        when(recommenderClient.getExploreFeedRecommendations(eq(stranger), eq(0), eq(10))).thenReturn(List.of());
        when(postRepository.findPublicPostsExcludingAuthors(eq(PostStatus.PUBLISHED), eq(Visibility.PUBLIC),
                eq(List.of(privateOwner)), any())).thenReturn(new PageImpl<>(List.of()));

        postService.getExplorePosts(stranger, PageRequest.of(0, 10));
        verify(postRepository).findPublicPostsExcludingAuthors(eq(PostStatus.PUBLISHED), eq(Visibility.PUBLIC),
                eq(List.of(privateOwner)), any());
    }
}
