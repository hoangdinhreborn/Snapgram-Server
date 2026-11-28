package com.example.auth.service.user;

import com.example.auth.entity.AuthBlock;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthBlockRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.service.UserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceBlockingTest {
    private static final UUID OWNER = UUID.fromString("031835f8-5c6a-4d21-9382-d86d039b4ebf");
    private static final UUID TARGET = UUID.fromString("87cb5f9d-e06e-4a70-9498-31ac31a2be23");

    @Mock private AuthUserRepository users;
    @Mock private AuthBlockRepository blocks;
    @Mock private KafkaTemplate<String, Object> kafka;
    @InjectMocks private UserService service;

    @Test
    void cannotBlockOrUnblockYourOwnAccount() {
        assertThatThrownBy(() -> service.blockUser(OWNER, OWNER))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Cannot block yourself");
        assertThatThrownBy(() -> service.unblockUser(OWNER, OWNER))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Cannot unblock yourself");

        verifyNoInteractions(users, blocks, kafka);
    }

    @Test
    void cannotBlockAMissingAccount() {
        assertThatThrownBy(() -> service.blockUser(OWNER, TARGET))
                .isInstanceOf(UserNotFoundException.class).hasMessage("User not found");

        verifyNoInteractions(blocks, kafka);
    }

    @Test
    void alreadyBlockedRelationshipAvoidsDuplicateWriteAndEvent() {
        when(users.existsById(TARGET)).thenReturn(true);
        when(blocks.existsByBlockerIdAndBlockedId(OWNER, TARGET)).thenReturn(true);

        service.blockUser(OWNER, TARGET);

        verify(blocks, never()).save(any());
        verifyNoInteractions(kafka);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void blockAndUnblockKeepDatabaseChangesWhenPublishingFails(boolean blocking) {
        when(kafka.send(eq("user.events"), eq(OWNER.toString()), anyMap()))
                .thenThrow(new IllegalStateException("Kafka unavailable"));
        if (blocking) {
            when(users.existsById(TARGET)).thenReturn(true);

            assertThatCode(() -> service.blockUser(OWNER, TARGET)).doesNotThrowAnyException();

            var saved = ArgumentCaptor.forClass(AuthBlock.class);
            verify(blocks).save(saved.capture());
            assertThat(saved.getValue().getBlockerId()).isEqualTo(OWNER);
            assertThat(saved.getValue().getBlockedId()).isEqualTo(TARGET);
        } else {
            assertThatCode(() -> service.unblockUser(OWNER, TARGET)).doesNotThrowAnyException();

            verify(blocks).deleteByBlockerIdAndBlockedId(OWNER, TARGET);
        }
    }

    @Test
    void mapsBlockedAccountsAndKeepsRepositoryPagination() {
        var pageable = PageRequest.of(1, 1);
        var block = new AuthBlock();
        block.setBlockedId(TARGET);
        block.setCreatedAt(Instant.parse("2024-05-18T10:15:30Z"));
        var target = new AuthUser();
        target.setId(TARGET);
        target.setUsername("target");
        target.setDisplayName("Target");
        when(blocks.findAllByBlockerIdOrderByCreatedAtDesc(OWNER, pageable))
                .thenReturn(new PageImpl<>(List.of(block), pageable, 2));
        when(users.findById(TARGET)).thenReturn(Optional.of(target));

        var page = service.getBlockedUsers(OWNER, pageable);

        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).singleElement().satisfies(response -> {
            assertThat(response.getUserId()).isEqualTo(TARGET.toString());
            assertThat(response.getUsername()).isEqualTo("target");
            assertThat(response.getDisplayName()).isEqualTo("Target");
            assertThat(response.getBlockedAt()).isEqualTo(block.getCreatedAt());
        });
    }

    @Test
    void missingBlockParticipantsReturnNoRelationships() {
        assertThat(service.isMutuallyBlocked(null, TARGET)).isFalse();
        assertThat(service.isMutuallyBlocked(OWNER, null)).isFalse();
        assertThat(service.getMutualBlockedUserIds(null)).isEmpty();

        verifyNoInteractions(blocks);
    }

    @Test
    void returnsMutualBlockedIdsForExistingParticipant() {
        when(blocks.findMutualBlockedUserIds(OWNER)).thenReturn(List.of(TARGET));

        assertThat(service.getMutualBlockedUserIds(OWNER)).containsExactly(TARGET);
    }
}
