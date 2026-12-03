package com.example.media.service;

import com.example.media.dto.media.PresignedUrlRequest;
import com.example.media.entity.MediaFile;
import com.example.media.entity.MediaMetadata;
import com.example.media.entity.MediaStatus;
import com.example.media.event.MediaUploadedEvent;
import com.example.media.exception.InvalidMediaException;
import com.example.media.repository.MediaFileRepository;
import com.example.media.repository.MediaMetadataRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MediaUploadTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID MEDIA = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");
    private static final byte[] SOURCE = {1, 2, 3};
    private static final byte[] THUMB = {4, 5};
    private static final String BASE_URL = "https://media.example.test/";

    @Mock private MediaFileRepository files;
    @Mock private MediaMetadataRepository metadata;
    @Mock private StorageService storage;
    @Mock private ImageProcessingService images;
    @Mock private KafkaTemplate<String, Object> kafka;
    @InjectMocks private MediaService service;

    @Test
    void imageUploadStoresOriginalAndThumbnailBeforeSavingAndPublishingMetadata() throws IOException {
        var file = new MockMultipartFile("file", "camera photo.png", "image/png", SOURCE);
        stubPersistence();
        when(images.extractDimensions(SOURCE)).thenReturn(new ImageProcessingService.Dimensions(640, 480));
        when(images.generateThumbnail(SOURCE)).thenReturn(THUMB);

        var response = service.upload(OWNER, file);

        var key = ArgumentCaptor.forClass(String.class);
        var original = ArgumentCaptor.forClass(InputStream.class);
        var thumbnail = ArgumentCaptor.forClass(InputStream.class);
        var saved = ArgumentCaptor.forClass(MediaFile.class);
        var savedMetadata = ArgumentCaptor.forClass(MediaMetadata.class);
        var event = ArgumentCaptor.forClass(MediaUploadedEvent.class);
        var writes = inOrder(storage, files, metadata, kafka);
        writes.verify(storage).upload(key.capture(), original.capture(), eq(3L), eq("image/png"));
        String objectKey = key.getValue();
        assertSafeKey(objectKey, "png");
        String thumbKey = objectKey.replaceFirst("[.]png$", "_thumb.jpg");
        writes.verify(storage).upload(eq(thumbKey), thumbnail.capture(), eq(2L), eq("image/jpeg"));
        writes.verify(files).save(saved.capture());
        writes.verify(metadata).save(savedMetadata.capture());
        writes.verify(kafka).send(eq("media.uploaded"), eq(MEDIA.toString()), event.capture());

        assertThat(original.getValue().readAllBytes()).containsExactly(SOURCE);
        assertThat(thumbnail.getValue().readAllBytes()).containsExactly(THUMB);
        assertThat(saved.getValue().getObjectKey()).isEqualTo(objectKey);
        assertThat(saved.getValue().getBucket()).isEqualTo("media-test");
        assertThat(saved.getValue().getOwnerId()).isEqualTo(OWNER);
        assertThat(saved.getValue().getStatus()).isEqualTo(MediaStatus.READY);
        assertThat(savedMetadata.getValue().getMediaFile()).isSameAs(saved.getValue());
        assertThat(savedMetadata.getValue().isExifStripped()).isTrue();
        assertThat(response.getId()).isEqualTo(MEDIA.toString());
        assertThat(response.getWidth()).isEqualTo(640);
        assertThat(response.getHeight()).isEqualTo(480);
        assertThat(response.getUrl()).isEqualTo(BASE_URL + objectKey);
        assertThat(response.getThumbnailUrl()).isEqualTo(BASE_URL + thumbKey);
        assertThat(event.getValue().getOwnerId()).isEqualTo(OWNER.toString());
        assertThat(event.getValue().getWidth()).isEqualTo(640);
        assertThat(event.getValue().getHeight()).isEqualTo(480);
        assertThat(event.getValue().getUploadedAt()).isEqualTo(CREATED);
    }

    @Test
    void thumbnailUnavailableDoesNotDiscardImageOrRemainingDimensions() {
        var file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", SOURCE);
        stubPersistence();
        when(images.extractDimensions(SOURCE)).thenReturn(new ImageProcessingService.Dimensions(null, 480));

        var response = service.upload(OWNER, file);

        assertThat(response.getStatus()).isEqualTo("READY");
        assertThat(response.getThumbnailUrl()).isNull();
        assertThat(response.getWidth()).isNull();
        assertThat(response.getHeight()).isEqualTo(480);
        verify(storage, times(1)).upload(anyString(), any(), anyLong(), anyString());
        verify(metadata).save(argThat(value -> value.getWidth() == null && value.getHeight() == 480));
    }

    @Test
    void videoUploadSkipsImageProcessingAndRemainsReadyWhenEventPublisherFails() {
        var file = new MockMultipartFile("file", "clip.mov", "video/quicktime", SOURCE);
        stubPersistence();
        when(kafka.send(eq("media.uploaded"), eq(MEDIA.toString()), any()))
                .thenThrow(new IllegalStateException("broker unavailable"));

        var response = service.upload(OWNER, file);

        assertThat(response.getStatus()).isEqualTo("READY");
        assertThat(response.getMimeType()).isEqualTo("video/quicktime");
        assertThat(response.getUrl()).endsWith(".mov");
        assertThat(response.getThumbnailUrl()).isNull();
        assertThat(response.getWidth()).isNull();
        verify(kafka).send(eq("media.uploaded"), eq(MEDIA.toString()), argThat(payload ->
                payload instanceof MediaUploadedEvent event && event.getWidth() == null && event.getHeight() == null));
        verifyNoInteractions(images, metadata);
    }

    @Test
    void nullAndEmptyFilesStopBeforeSideEffects() {
        assertThatThrownBy(() -> service.upload(OWNER, null))
                .isInstanceOf(InvalidMediaException.class).hasMessage("File is empty or missing");
        var empty = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
        assertThatThrownBy(() -> service.upload(OWNER, empty))
                .isInstanceOf(InvalidMediaException.class).hasMessage("File is empty or missing");

        verifyNoInteractions(storage, images, files, metadata, kafka);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"application/octet-stream", "IMAGE/PNG"})
    void invalidMimeTypeStopsBeforeReadingBytesOrUsingStorage(String mimeType) {
        var file = mock(MultipartFile.class);
        when(file.getContentType()).thenReturn(mimeType);

        assertThatThrownBy(() -> service.upload(OWNER, file))
                .isInstanceOf(InvalidMediaException.class).hasMessage("Unsupported media type: " + mimeType);

        verify(file, never()).getSize();
        verifyNoInteractions(storage, images, files, metadata, kafka);
    }

    @Test
    void fileReadFailureIsWrappedWithCauseBeforeAnyStorageOperation() throws IOException {
        var file = mock(MultipartFile.class);
        var failure = new IOException("cannot read upload");
        when(file.getContentType()).thenReturn("image/png");
        when(file.getBytes()).thenThrow(failure);

        assertThatThrownBy(() -> service.upload(OWNER, file))
                .hasMessage("Media upload processing failed: cannot read upload").hasCause(failure);

        verifyNoInteractions(storage, images, files, metadata, kafka);
    }

    @Test
    void storageUploadFailureStopsBeforeProcessingAndPersistence() {
        var file = new MockMultipartFile("file", "photo.png", "image/png", SOURCE);
        var failure = new IllegalStateException("storage unavailable");
        doThrow(failure).when(storage).upload(anyString(), any(), eq(3L), eq("image/png"));

        assertThatThrownBy(() -> service.upload(OWNER, file))
                .hasMessage("Media upload processing failed: storage unavailable").hasCause(failure);

        verify(storage, never()).buildPublicUrl(anyString());
        verifyNoInteractions(images, files, metadata, kafka);
    }

    @Test
    void metadataWriteFailurePreventsUploadEvent() {
        var file = new MockMultipartFile("file", "photo.png", "image/png", SOURCE);
        var failure = new IllegalStateException("metadata unavailable");
        stubPersistence();
        when(images.extractDimensions(SOURCE)).thenReturn(new ImageProcessingService.Dimensions(640, 480));
        when(metadata.save(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.upload(OWNER, file))
                .hasMessage("Media upload processing failed: metadata unavailable").hasCause(failure);

        verify(files).save(any());
        verifyNoInteractions(kafka);
    }

    @ParameterizedTest
    @CsvSource({"image/webp,webp", "image/gif,gif", "video/mp4,mp4", "video/webm,webm"})
    void presignStoresUploadingRecordAndReturnsMatchingPublicAndSignedUrls(String mime, String extension) {
        var request = request(mime);
        stubPersistence();
        when(storage.generatePresignedUploadUrl(anyString(), eq(mime), eq(900)))
                .thenAnswer(call -> "https://upload.example.test/" + call.getArgument(0));

        var response = service.createPresignedUpload(OWNER, request);

        var saved = ArgumentCaptor.forClass(MediaFile.class);
        verify(files).save(saved.capture());
        var row = saved.getValue();
        assertSafeKey(row.getObjectKey(), extension);
        assertThat(row.getStatus()).isEqualTo(MediaStatus.UPLOADING);
        assertThat(row.getOwnerId()).isEqualTo(OWNER);
        assertThat(row.getSizeBytes()).isEqualTo(1024L);
        assertThat(row.getMimeType()).isEqualTo(mime);
        assertThat(response.getFileUrl()).isEqualTo(BASE_URL + row.getObjectKey());
        assertThat(response.getUploadUrl()).isEqualTo("https://upload.example.test/" + row.getObjectKey());
        assertThat(response.getMediaId()).isEqualTo(MEDIA.toString());
        assertThat(response.getExpiresInSeconds()).isEqualTo(900);
        verifyNoInteractions(images, metadata, kafka);
    }

    @Test
    void presignRejectsUnsupportedTypeBeforeStorageOrDatabase() {
        assertThatThrownBy(() -> service.createPresignedUpload(OWNER, request("text/plain")))
                .isInstanceOf(InvalidMediaException.class).hasMessage("Unsupported media type: text/plain");
        verifyNoInteractions(storage, files, images, metadata, kafka);
    }

    @Test
    void failedPresignDoesNotCreateUploadingRecord() {
        var failure = new IllegalStateException("presign unavailable");
        when(storage.generatePresignedUploadUrl(anyString(), eq("video/mp4"), eq(900))).thenThrow(failure);

        assertThatThrownBy(() -> service.createPresignedUpload(OWNER, request("video/mp4"))).isSameAs(failure);

        verifyNoInteractions(files, metadata, kafka);
    }

    private void stubPersistence() {
        when(storage.getBucket()).thenReturn("media-test");
        when(storage.buildPublicUrl(anyString())).thenAnswer(call -> BASE_URL + call.getArgument(0));
        when(files.save(any())).thenAnswer(call -> {
            MediaFile row = call.getArgument(0);
            row.setId(MEDIA);
            row.setCreatedAt(CREATED);
            return row;
        });
    }

    private static PresignedUrlRequest request(String mime) {
        var request = new PresignedUrlRequest();
        request.setFileName("ignored original filename");
        request.setMimeType(mime);
        request.setSizeBytes(1024L);
        return request;
    }

    private static void assertSafeKey(String key, String extension) {
        assertThat(key).matches("users/" + OWNER + "/[0-9]{4}/[0-9]{2}/[0-9]{2}/[0-9a-f-]{36}[.]" + extension);
    }
}
