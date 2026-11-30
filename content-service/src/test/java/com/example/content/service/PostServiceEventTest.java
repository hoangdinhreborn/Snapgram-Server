package com.example.content.service;

import com.example.content.client.AuthServiceClient.UserSummary;
import com.example.content.dto.post.CreatePostRequest;
import com.example.content.dto.post.UpdatePostRequest;
import com.example.content.entity.Hashtag;
import com.example.content.entity.Post;
import com.example.content.entity.PostHashtag;
import com.example.content.entity.PostMention;
import com.example.content.entity.PostStatus;
import com.example.content.entity.PostType;
import com.example.content.entity.UserPrivacyView;
import com.example.content.entity.Visibility;
import com.example.content.event.EventIds;
import com.example.content.event.MentionEvent;
import com.example.content.event.PostCreatedEvent;
import com.example.content.repository.CloseFriendRepository;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.HashtagRepository;
import com.example.content.repository.InteractionRepository;
import com.example.content.repository.MuteRepository;
import com.example.content.repository.PostHashtagRepository;
import com.example.content.repository.PostMediaRepository;
import com.example.content.repository.PostMentionRepository;
import com.example.content.repository.SavedPostRepository;
import com.example.content.repository.PostRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostServiceEventTest {

    @Mock private PostRepository postRepository;
    @Mock private PostMediaRepository postMediaRepository;
    @Mock private FollowRepository followRepository;
    @Mock private MuteRepository muteRepository;
    @Mock private CloseFriendRepository closeFriendRepository;
    @Mock private UserPrivacyViewRepository userPrivacyViewRepository;
    @Mock private HashtagRepository hashtagRepository;
    @Mock private PostHashtagRepository postHashtagRepository;
    @Mock private PostMentionRepository postMentionRepository;
    @Mock private InteractionRepository interactionRepository;
    @Mock private SavedPostRepository savedPostRepository;
    @Mock private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock private com.example.content.client.RecommenderClient recommenderClient;
    @Mock private com.example.content.client.AuthServiceClient authServiceClient;

    private PostService postService;

    @BeforeEach
    void setUp() {
        MentionService mentionService = new MentionService(authServiceClient, userPrivacyViewRepository, followRepository,
                closeFriendRepository);
        PrivacyAccessService privacyAccess = new PrivacyAccessService(userPrivacyViewRepository, followRepository,
                closeFriendRepository, authServiceClient);
        postService = new PostService(postRepository, postMediaRepository, followRepository,
                muteRepository, closeFriendRepository, hashtagRepository, postHashtagRepository, postMentionRepository,
                interactionRepository, savedPostRepository, kafkaTemplate, recommenderClient, authServiceClient,
                mentionService, new NotificationEventPublisher(kafkaTemplate), privacyAccess);
    }

    @Test
    void postCreatedEventUsesPostIdAndAcceptedFollowers() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID followerId = UUID.randomUUID();
        when(followRepository.findAcceptedFollowerIds(authorId)).thenReturn(List.of(followerId));
        when(postRepository.save(any(Post.class))).thenAnswer(invocation -> {
            Post saved = invocation.getArgument(0);
            saved.setId(postId);
            saved.setStatus(PostStatus.PUBLISHED);
            saved.setCreatedAt(Instant.now());
            saved.setUpdatedAt(saved.getCreatedAt());
            return saved;
        });

        postService.createPost(authorId, new CreatePostRequest());

        ArgumentCaptor<PostCreatedEvent> eventCaptor = ArgumentCaptor.forClass(PostCreatedEvent.class);
        verify(kafkaTemplate).send(eq("content.post-created"), eq(postId.toString()), eventCaptor.capture());
        assertThat(eventCaptor.getValue().getEventId()).isEqualTo(postId.toString());
        assertThat(eventCaptor.getValue().getFollowerIds()).containsExactly(followerId.toString());
    }

    @Test
    void createMergesTypedAndExplicitMentionsAndReaddingUsesSameEventId() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID typed = UUID.randomUUID();
        UUID explicit = UUID.randomUUID();
        PostMention existing = relation(postId, typed);
        PostMention second = relation(postId, explicit);
        Post post = post(postId, authorId);
        when(postRepository.save(any(Post.class))).thenReturn(post);
        when(postRepository.findForUpdate(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(userPrivacyViewRepository.findById(authorId)).thenReturn(Optional.of(new UserPrivacyView()));
        when(authServiceClient.resolveMentions(authorId, List.of("Alice"), List.of(explicit, typed)))
                .thenReturn(Optional.of(List.of(summary(typed, "Alice"), summary(explicit, "Bob"))));
        when(authServiceClient.resolveMentions(authorId, List.of("Alice"), List.of()))
                .thenReturn(Optional.of(List.of(summary(typed, "Alice"))));
        when(kafkaTemplate.send(eq("mention.events"), any(String.class), any(MentionEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(postMentionRepository.findByIdPostId(postId)).thenReturn(List.of(existing, second), List.of(existing), List.of());

        post.setCaption("Hi @Alice, @Alice");
        CreatePostRequest request = new CreatePostRequest();
        request.setCaption(post.getCaption());
        request.setMentionedUserIds(List.of(explicit, typed, explicit));
        assertThat(postService.createPost(authorId, request).getMentionedUserIds())
                .containsExactly(typed.toString(), explicit.toString());
        assertThat(postService.updatePost(postId, authorId, update("Still @Alice")).getMentionedUserIds())
                .containsExactly(typed.toString());
        assertThat(postService.updatePost(postId, authorId, update("")).getMentionedUserIds()).isNull();
        assertThat(postService.updatePost(postId, authorId, update("Back @Alice")).getMentionedUserIds())
                .containsExactly(typed.toString());

        verify(postMentionRepository).delete(existing);
        verify(postMentionRepository).delete(second);
        verify(postMentionRepository, times(3)).save(any(PostMention.class));
        ArgumentCaptor<MentionEvent> events = ArgumentCaptor.forClass(MentionEvent.class);
        verify(kafkaTemplate, times(2)).send(eq("mention.events"), eq(typed.toString()), events.capture());
        String expected = EventIds.stableFor("mention.events", postId.toString(), typed.toString());
        assertThat(events.getAllValues()).allSatisfy(event -> {
            assertThat(event.getEventId()).isEqualTo(expected);
            assertThat(event.getCommentId()).isNull();
        });
    }

    @Test
    void captionEditSyncsHashtagDeltasWithoutTouchingMentionsWhenAuthFails() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID mentioned = UUID.randomUUID();
        Post post = post(postId, authorId);
        post.setCaption("#removed #keep");
        when(postRepository.findForUpdate(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(postRepository.save(post)).thenReturn(post);
        when(authServiceClient.resolveMentions(authorId, List.of("Alice"), List.of())).thenReturn(Optional.empty());
        when(postMentionRepository.findByIdPostId(postId)).thenReturn(List.of(relation(postId, mentioned)));
        Hashtag removed = tag("removed");
        Hashtag existing = tag("keep");
        Hashtag added = tag("new");
        Hashtag explicit = tag("explicit");
        PostHashtag remove = relation(postId, removed);
        PostHashtag keep = relation(postId, existing);
        PostHashtag explicitRelation = relation(postId, explicit);
        when(postHashtagRepository.findByIdPostId(postId)).thenReturn(List.of(remove, keep, explicitRelation));
        when(hashtagRepository.findAllById(List.of(removed.getId(), existing.getId(), explicit.getId())))
                .thenReturn(List.of(removed, existing, explicit));
        when(hashtagRepository.findByTagIgnoreCase("new")).thenReturn(Optional.of(added));

        var response = postService.updatePost(postId, authorId, update("@Alice #Keep #new #NEW"));

        assertThat(response.getHashtags()).containsExactly("keep", "new", "explicit");
        assertThat(response.getMentionedUserIds()).containsExactly(mentioned.toString());
        verify(postMentionRepository, never()).delete(any());
        verify(postMentionRepository, never()).save(any());
        verify(postHashtagRepository).delete(remove);
        verify(postHashtagRepository, never()).delete(keep);
        verify(postHashtagRepository).save(relation(postId, added));
        verify(hashtagRepository).decrementPostCount(removed.getId());
        verify(hashtagRepository).incrementPostCount(added.getId());
        verify(hashtagRepository, never()).incrementPostCount(existing.getId());
        verify(hashtagRepository, never()).decrementPostCount(existing.getId());
    }

    @Test
    void nonCaptionEditDoesNotResolveMentionsOrModifyHashtags() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        Post post = post(postId, authorId);
        when(postRepository.findForUpdate(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(postRepository.save(post)).thenReturn(post);

        post.setCaption("#legacy @Alice");
        postService.updatePost(postId, authorId, update("#legacy @Alice"));
        postService.updatePost(postId, authorId, new UpdatePostRequest());

        verify(authServiceClient, never()).resolveMentions(any(), any(), any());
        verifyNoInteractions(hashtagRepository);
        verify(postHashtagRepository, never()).delete(any());
    }

    private static Post post(UUID postId, UUID authorId) {
        Post post = new Post();
        post.setId(postId);
        post.setAuthorId(authorId);
        post.setContentType(PostType.TEXT);
        post.setStatus(PostStatus.PUBLISHED);
        post.setVisibility(Visibility.PUBLIC);
        post.setCreatedAt(Instant.now());
        return post;
    }

    private static PostMention relation(UUID postId, UUID recipient) {
        PostMention.PostMentionId id = new PostMention.PostMentionId();
        id.setPostId(postId);
        id.setMentionedUserId(recipient);
        PostMention relation = new PostMention();
        relation.setId(id);
        return relation;
    }

    private static PostHashtag relation(UUID postId, Hashtag hashtag) {
        PostHashtag.PostHashtagId id = new PostHashtag.PostHashtagId();
        id.setPostId(postId);
        id.setHashtagId(hashtag.getId());
        PostHashtag relation = new PostHashtag();
        relation.setId(id);
        return relation;
    }

    private static Hashtag tag(String name) {
        Hashtag tag = new Hashtag();
        tag.setId(UUID.randomUUID());
        tag.setTag(name);
        return tag;
    }

    private static UpdatePostRequest update(String caption) {
        UpdatePostRequest request = new UpdatePostRequest();
        request.setCaption(caption);
        return request;
    }

    private static UserSummary summary(UUID id, String username) {
        return UserSummary.builder().id(id.toString()).username(username).build();
    }
}
