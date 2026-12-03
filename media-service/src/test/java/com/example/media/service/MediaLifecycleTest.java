package com.example.media.service;

import com.example.media.dto.media.MediaResponse;
import com.example.media.entity.MediaFile;
import com.example.media.entity.MediaMetadata;
import com.example.media.entity.MediaStatus;
import com.example.media.event.MediaUploadedEvent;
import com.example.media.exception.MediaNotFoundException;
import com.example.media.exception.UnauthorizedException;
import com.example.media.repository.MediaFileRepository;
import com.example.media.repository.MediaMetadataRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaLifecycleTest {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_USER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID MEDIA_ID = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final String KEY = "users/example/original.png";
    private static final String URL = "https://media.example.test/" + KEY;
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    @Mock private MediaFileRepository files;
    @Mock private MediaMetadataRepository metadata;
    @Mock private StorageService storage;
    @Mock private ImageProcessingService imageProcessing;
    @Mock private KafkaTemplate<String, Object> kafka;
    @InjectMocks private MediaService service;

    @Test
    void confirmsUploadOnceAndPublishesSavedDimensions() {
        MediaFile file = media(MediaStatus.UPLOADING);
        MediaMetadata details = new MediaMetadata();
        details.setWidth(640);
        details.setHeight(480);
        file.setMetadata(details);
        when(files.findById(MEDIA_ID)).thenReturn(Optional.of(file));

        MediaResponse confirmed = service.confirmPresignedUpload(OWNER, MEDIA_ID);
        MediaResponse repeated = service.confirmPresignedUpload(OWNER, MEDIA_ID);

        assertThat(file.getStatus()).isEqualTo(MediaStatus.READY);
        assertThat(confirmed.getStatus()).isEqualTo("READY");
        assertThat(repeated).usingRecursiveComparison().isEqualTo(confirmed);
        ArgumentCaptor<MediaUploadedEvent> event = ArgumentCaptor.forClass(MediaUploadedEvent.class);
        var order = inOrder(files, kafka);
        order.verify(files).save(file);
        order.verify(kafka).send(eq("media.uploaded"), eq(MEDIA_ID.toString()), event.capture());
        assertThat(event.getValue()).satisfies(payload -> {
            assertThat(payload.getWidth()).isEqualTo(640);
            assertThat(payload.getHeight()).isEqualTo(480);
            assertThat(payload.getUploadedAt()).isEqualTo(CREATED_AT);
        });
        verify(files).save(file);
        verifyNoMoreInteractions(kafka);
        verifyNoInteractions(storage, metadata, imageProcessing);
    }

    @Test
    void cannotConfirmAnotherUsersUpload() {
        MediaFile file = media(MediaStatus.UPLOADING);
        when(files.findById(MEDIA_ID)).thenReturn(Optional.of(file));

        assertThatThrownBy(() -> service.confirmPresignedUpload(OTHER_USER, MEDIA_ID))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("You do not have permission to modify this media");

        assertThat(file.getStatus()).isEqualTo(MediaStatus.UPLOADING);
        verify(files).findById(MEDIA_ID);
        verifyNoMoreInteractions(files);
        verifyNoInteractions(storage, kafka);
    }

    @Test
    void cannotConfirmMissingUpload() {
        when(files.findById(MEDIA_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmPresignedUpload(OWNER, MEDIA_ID))
                .isInstanceOf(MediaNotFoundException.class)
                .hasMessage("Media not found");
        verify(files).findById(MEDIA_ID);
        verifyNoMoreInteractions(files);
        verifyNoInteractions(storage, kafka);
    }

    @Test
    void mapsMediaDetailsAndRequestsOnlyNonDeletedRows() {
        MediaFile file = media(MediaStatus.READY);
        MediaMetadata details = new MediaMetadata();
        details.setWidth(640);
        details.setHeight(480);
        details.setDurationSec(12);
        file.setMetadata(details);
        when(files.findByIdAndStatusNot(MEDIA_ID, MediaStatus.DELETED)).thenReturn(Optional.of(file));

        assertThat(service.getMedia(MEDIA_ID)).satisfies(response -> {
            assertThat(response.getId()).isEqualTo(MEDIA_ID.toString());
            assertThat(response.getOwnerId()).isEqualTo(OWNER.toString());
            assertThat(response.getMimeType()).isEqualTo("image/png");
            assertThat(response.getUrl()).isEqualTo(URL);
            assertThat(response.getSizeBytes()).isEqualTo(1024L);
            assertThat(response.getCreatedAt()).isEqualTo(CREATED_AT);
            assertThat(response.getWidth()).isEqualTo(640);
            assertThat(response.getHeight()).isEqualTo(480);
            assertThat(response.getDurationSec()).isEqualTo(12);
        });
    }

    @Test
    void reportsNotFoundWhenRepositoryReturnsNoVisibleMedia() {
        when(files.findByIdAndStatusNot(MEDIA_ID, MediaStatus.DELETED)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getMedia(MEDIA_ID))
                .isInstanceOf(MediaNotFoundException.class)
                .hasMessage("Media not found");
        verifyNoInteractions(storage, kafka);
    }

    @Test
    void mapsPageInRepositoryOrderAndPreservesPagination() {
        var request = PageRequest.of(1, 2);
        var secondId = UUID.fromString("00000000-0000-0000-0000-000000000004");
        MediaFile newer = media(MediaStatus.UPLOADING);
        newer.setCreatedAt(CREATED_AT.plusSeconds(30));
        MediaFile older = media(MediaStatus.READY);
        older.setId(secondId);
        when(files.findByOwnerIdAndStatusNotOrderByCreatedAtDesc(OWNER, MediaStatus.DELETED, request))
                .thenReturn(new PageImpl<>(List.of(newer, older), request, 6));

        Page<MediaResponse> page = service.getMyMedia(OWNER, request);

        assertThat(page.getPageable()).isEqualTo(request);
        assertThat(page.getTotalElements()).isEqualTo(6);
        assertThat(page.getTotalPages()).isEqualTo(3);
        assertThat(page.getContent()).extracting(MediaResponse::getId)
                .containsExactly(MEDIA_ID.toString(), secondId.toString());
        assertThat(page.getContent()).extracting(MediaResponse::getStatus)
                .containsExactly("UPLOADING", "READY");
    }

    @Test
    void deletesOriginalAndThumbnailBeforeSoftDelete() {
        MediaFile file = media(MediaStatus.READY);
        file.setThumbnailUrl("https://media.example.test/users/example/original_thumb.jpg");
        when(files.findById(MEDIA_ID)).thenReturn(Optional.of(file));

        service.deleteMedia(OWNER, MEDIA_ID);

        var order = inOrder(storage, files);
        order.verify(files).findById(MEDIA_ID);
        order.verify(storage).delete(KEY);
        order.verify(storage).delete("users/example/original_thumb.jpg");
        order.verify(files).save(file);
        assertThat(file.getStatus()).isEqualTo(MediaStatus.DELETED);
        verifyNoInteractions(kafka);
    }

    @Test
    void deletesOnlyOriginalWhenThereIsNoThumbnail() {
        MediaFile file = media(MediaStatus.READY);
        when(files.findById(MEDIA_ID)).thenReturn(Optional.of(file));

        service.deleteMedia(OWNER, MEDIA_ID);

        verify(storage).delete(KEY);
        verifyNoMoreInteractions(storage);
        verify(files).save(file);
        assertThat(file.getStatus()).isEqualTo(MediaStatus.DELETED);
    }

    @Test
    void cannotDeleteAnotherUsersMedia() {
        MediaFile file = media(MediaStatus.READY);
        when(files.findById(MEDIA_ID)).thenReturn(Optional.of(file));

        assertThatThrownBy(() -> service.deleteMedia(OTHER_USER, MEDIA_ID))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("You do not have permission to delete this media");

        assertThat(file.getStatus()).isEqualTo(MediaStatus.READY);
        verify(files).findById(MEDIA_ID);
        verifyNoMoreInteractions(files);
        verifyNoInteractions(storage, kafka);
    }

    @Test
    void cannotDeleteMissingMedia() {
        when(files.findById(MEDIA_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteMedia(OWNER, MEDIA_ID))
                .isInstanceOf(MediaNotFoundException.class)
                .hasMessage("Media not found");
        verify(files).findById(MEDIA_ID);
        verifyNoMoreInteractions(files);
        verifyNoInteractions(storage, kafka);
    }

    private MediaFile media(MediaStatus status) {
        MediaFile file = new MediaFile();
        file.setId(MEDIA_ID);
        file.setOwnerId(OWNER);
        file.setObjectKey(KEY);
        file.setUrl(URL);
        file.setMimeType("image/png");
        file.setSizeBytes(1024L);
        file.setCreatedAt(CREATED_AT);
        file.setStatus(status);
        return file;
    }
}
