package com.example.auth.service.user;

import com.example.auth.dto.user.NoteRequest;
import com.example.auth.entity.AuthNote;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthNoteRepository;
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

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceNoteTest {
    private static final UUID OWNER = UUID.fromString("065759c8-e764-404d-a0be-34959953af2b");
    private static final UUID NOTE_ID = UUID.fromString("2258d2d2-8dc9-4206-82bb-c920ff1d85e3");
    private static final String CONTENT = "Out for lunch";

    @Mock private AuthUserRepository users;
    @Mock private AuthNoteRepository notes;
    @InjectMocks private UserService service;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void upsertStoresATwentyFourHourNoteAndReplacesPreviousOne(boolean previousNoteExists) {
        when(users.findById(OWNER)).thenReturn(Optional.of(new AuthUser()));
        var previous = previousNoteExists ? List.of(note("Old note", 3600)) : List.<AuthNote>of();
        when(notes.findAllByUserIdOrderByCreatedAtDesc(OWNER)).thenReturn(previous);
        when(notes.save(any(AuthNote.class))).thenAnswer(call -> {
            AuthNote created = call.getArgument(0);
            created.setId(NOTE_ID);
            created.setCreatedAt(Instant.now());
            return created;
        });
        Instant before = Instant.now();

        var response = service.upsertNote(OWNER, request());

        Instant after = Instant.now();
        var saved = ArgumentCaptor.forClass(AuthNote.class);
        var order = inOrder(notes);
        if (previousNoteExists) {
            order.verify(notes).deleteAll(previous);
        } else {
            verify(notes, never()).deleteAll(any());
        }
        order.verify(notes).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(OWNER);
        assertThat(response.getId()).isEqualTo(NOTE_ID.toString());
        assertThat(response.getContent()).isEqualTo(CONTENT);
        assertThat(response.getCreatedAt()).isBetween(before, after);
        assertThat(response.getExpiresAt()).isBetween(before.plus(Duration.ofDays(1)), after.plus(Duration.ofDays(1)));
    }

    @Test
    void unknownOwnerCannotCreateNote() {
        assertThatThrownBy(() -> service.upsertNote(OWNER, request()))
                .isInstanceOf(UserNotFoundException.class).hasMessage("User not found");

        verifyNoInteractions(notes);
    }

    @Test
    void activeNoteSkipsExpiredRecordsAndReturnsFirstActiveRecord() {
        AuthNote active = note(CONTENT, 3600);
        when(notes.findAllByUserIdOrderByCreatedAtDesc(OWNER))
                .thenReturn(List.of(note("Expired", -3600), active, note("Older active", 500)));

        var result = service.getActiveNote(OWNER);

        assertThat(result.getContent()).isEqualTo(CONTENT);
        assertThat(result.getExpiresAt()).isEqualTo(active.getExpiresAt());
    }

    @Test
    void expiredOnlyNotesYieldNoActiveNote() {
        when(notes.findAllByUserIdOrderByCreatedAtDesc(OWNER)).thenReturn(List.of(note("Expired", -3600)));

        assertThat(service.getActiveNote(OWNER)).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesOnlyNotesReturnedForTheOwner(boolean existing) {
        var owned = existing ? List.of(note(CONTENT, 3600)) : List.<AuthNote>of();
        when(notes.findAllByUserIdOrderByCreatedAtDesc(OWNER)).thenReturn(owned);

        service.deleteNote(OWNER);

        if (existing) {
            verify(notes).deleteAll(owned);
        } else {
            verify(notes, never()).deleteAll(any());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cleanupDeletesOnlyExpiredRecordsFoundBeforeTheCurrentCutoff(boolean existing) {
        var expired = existing ? List.of(note(CONTENT, -3600)) : List.<AuthNote>of();
        when(notes.findAllByExpiresAtBefore(any(Instant.class))).thenReturn(expired);
        Instant before = Instant.now();

        service.deleteExpiredNotes();

        Instant after = Instant.now();
        verify(notes).findAllByExpiresAtBefore(argThat(at -> !at.isBefore(before) && !at.isAfter(after)));
        if (existing) {
            verify(notes).deleteAll(expired);
        } else {
            verify(notes, never()).deleteAll(any());
        }
    }

    private static NoteRequest request() {
        var request = new NoteRequest();
        request.setContent(CONTENT);
        return request;
    }

    private static AuthNote note(String content, long secondsUntilExpiry) {
        var note = new AuthNote();
        note.setId(NOTE_ID);
        note.setUserId(OWNER);
        note.setContent(content);
        note.setExpiresAt(Instant.now().plusSeconds(secondsUntilExpiry));
        return note;
    }
}
