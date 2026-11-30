package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.client.AuthServiceClient.UserSummary;
import com.example.content.entity.FollowStatus;
import com.example.content.entity.Post;
import com.example.content.entity.UserPrivacyView;
import com.example.content.entity.Visibility;
import com.example.content.repository.CloseFriendRepository;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MentionServiceTest {
    @Mock AuthServiceClient auth;
    @Mock UserPrivacyViewRepository privacy;
    @Mock FollowRepository follows;
    @Mock CloseFriendRepository closeFriends;
    @InjectMocks MentionService service;

    private final UUID owner = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void extractsExactUniqueNamesInOrderWithoutEmailOrPartialMatches() {
        String oversized = "u".repeat(51);
        assertThat(MentionService.usernames(" Hi (@Alice.One), @Alice.One, @bob_99; alice+bob@host.test "
                + "@" + oversized + " @@ignored á@ignored @ignored名 @a @ALICE.One @trailing.dot."))
                .containsExactly("Alice.One", "bob_99", "ALICE.One", "trailing.dot.");
        String manyNames = String.join(" ", IntStream.range(0, 12).mapToObj(i -> "@name" + i).toList());
        assertThat(MentionService.usernames(manyNames)).containsExactlyElementsOf(
                IntStream.range(0, 10).mapToObj(i -> "name" + i).toList());
    }

    @Test
    void cappedExactRequestsExcludeSelfAndOnlyAcceptAuthMatches() {
        List<UUID> explicit = IntStream.range(0, 12).mapToObj(i -> UUID.randomUUID()).toList();
        when(auth.resolveMentions(owner, List.of("Alice", "BOB"), explicit.subList(0, 10)))
                .thenReturn(Optional.of(List.of(summary(alice, "Alice"), summary(bob, "Bob"), summary(owner, "Alice"))));
        when(privacy.findById(owner)).thenReturn(Optional.of(new UserPrivacyView()));
        List<UUID> requestIds = new java.util.ArrayList<>();
        requestIds.add(null);
        requestIds.add(owner);
        requestIds.add(explicit.getFirst());
        requestIds.addAll(explicit);

        assertThat(service.resolve(post(Visibility.PUBLIC), owner, "@Alice @BOB", requestIds))
                .hasValue(List.of(alice));
    }

    @Test
    void privateVisibilityDoesNotExposePostOrInvokeLookup() {
        assertThat(service.resolve(post(Visibility.PRIVATE), owner, "@Alice", List.of(bob))).hasValue(List.of());
        verifyNoInteractions(auth, follows, closeFriends, privacy);
    }

    @Test
    void followersOnlyVisibilityRequiresAcceptedFollow() {
        stubCandidates();
        stubAliceAccepted();

        assertThat(service.resolve(post(Visibility.FOLLOWERS_ONLY), owner, "@Alice @Bob", List.of()))
                .hasValue(List.of(alice));
        verifyNoInteractions(privacy, closeFriends);
    }

    @Test
    void publicPostFromPrivateAccountRequiresAcceptedFollow() {
        stubCandidates();
        stubAliceAccepted();
        UserPrivacyView view = new UserPrivacyView();
        view.setPrivate(true);
        when(privacy.findById(owner)).thenReturn(Optional.of(view));

        assertThat(service.resolve(post(Visibility.PUBLIC), owner, "@Alice @Bob", List.of()))
                .hasValue(List.of(alice));
    }

    @Test
    void closeFriendsRequireMembershipInAdditionToAccountPrivacy() {
        stubCandidates();
        UserPrivacyView view = new UserPrivacyView();
        view.setPrivate(true);
        when(privacy.findById(owner)).thenReturn(Optional.of(view));
        when(closeFriends.existsByIdOwnerIdAndIdFriendId(owner, alice)).thenReturn(true);
        stubAliceAccepted();

        assertThat(service.resolve(post(Visibility.CLOSE_FRIENDS), owner, "@Alice @Bob", List.of()))
                .hasValue(List.of(alice));
    }

    @Test
    void commentRecipientsMustAlsoPassAuthChecksAgainstPostOwner() {
        UUID commenter = UUID.randomUUID();
        when(privacy.findById(owner)).thenReturn(Optional.of(new UserPrivacyView()));
        when(auth.resolveMentions(commenter, List.of("Alice", "Bob", "Owner"), List.of()))
                .thenReturn(Optional.of(List.of(summary(alice, "Alice"), summary(bob, "Bob"), summary(owner, "Owner"))));
        when(auth.resolveMentions(owner, List.of(), List.of(alice, bob)))
                .thenReturn(Optional.of(List.of(summary(alice, "Alice"))));

        assertThat(service.resolve(post(Visibility.PUBLIC), commenter, "@Alice @Bob @Owner", List.of()))
                .hasValue(List.of(alice, owner));
    }

    private void stubCandidates() {
        when(auth.resolveMentions(owner, List.of("Alice", "Bob"), List.of()))
                .thenReturn(Optional.of(List.of(summary(bob, "Bob"), summary(alice, "Alice"))));
    }

    private void stubAliceAccepted() {
        when(follows.existsByFollowerIdAndFollowingIdAndStatus(alice, owner, FollowStatus.ACCEPTED)).thenReturn(true);
    }

    private Post post(Visibility visibility) {
        Post post = new Post();
        post.setAuthorId(owner);
        post.setVisibility(visibility);
        return post;
    }

    private static UserSummary summary(UUID id, String username) {
        return UserSummary.builder().id(id.toString()).username(username).build();
    }
}
