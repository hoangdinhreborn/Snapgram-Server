package com.example.media.service;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.http.Method;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StorageServiceTest {

    private static final String BUCKET = "test-media";
    private static final String KEY = "users/example/photo.png";

    @Mock private MinioClient storageClient;
    @Mock private MinioClient signingClient;
    private StorageService service;

    @BeforeEach
    void setUp() {
        service = new StorageService(storageClient, signingClient);
        ReflectionTestUtils.setField(service, "bucket", BUCKET);
    }

    @Test
    void uploadsOriginalStreamWithItsContentTypeAndSize() throws Exception {
        byte[] bytes = {1, 2, 3};
        var stream = new ByteArrayInputStream(bytes);

        service.upload(KEY, stream, bytes.length, "image/png");

        var args = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(storageClient).putObject(args.capture());
        assertThat(args.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(args.getValue().object()).isEqualTo(KEY);
        assertThat(args.getValue().contentType()).isEqualTo("image/png");
        assertThat(args.getValue().objectSize()).isEqualTo(bytes.length);
        assertThat(args.getValue().stream().readAllBytes()).containsExactly(bytes);
        verifyNoInteractions(signingClient);
    }

    @Test
    void reportsStorageUploadFailureWithOriginalCause() throws Exception {
        var failure = new IOException("write failed");
        when(storageClient.putObject(any(PutObjectArgs.class))).thenThrow(failure);

        assertThatThrownBy(() -> service.upload(KEY, new ByteArrayInputStream(new byte[]{1}), 1, "image/png"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Storage upload failed: write failed")
                .hasCauseReference(failure);
    }

    @Test
    void deletesTheObjectFromConfiguredBucket() throws Exception {
        service.delete(KEY);

        var args = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(storageClient).removeObject(args.capture());
        assertThat(args.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(args.getValue().object()).isEqualTo(KEY);
        verifyNoInteractions(signingClient);
    }

    @Test
    void doesNotPropagateStorageDeleteFailure() throws Exception {
        doThrow(new IOException("delete failed")).when(storageClient).removeObject(any(RemoveObjectArgs.class));

        assertThatCode(() -> service.delete(KEY)).doesNotThrowAnyException();
        verify(storageClient).removeObject(any(RemoveObjectArgs.class));
    }

    @Test
    void signsPutWithDedicatedClientAndRequestedExpiry() throws Exception {
        String signedUrl = "https://uploads.example.test/test-media/" + KEY;
        when(signingClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class))).thenReturn(signedUrl);

        assertThat(service.generatePresignedUploadUrl(KEY, "image/png", 900)).isEqualTo(signedUrl);

        var args = ArgumentCaptor.forClass(GetPresignedObjectUrlArgs.class);
        verify(signingClient).getPresignedObjectUrl(args.capture());
        assertThat(args.getValue().method()).isEqualTo(Method.PUT);
        assertThat(args.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(args.getValue().object()).isEqualTo(KEY);
        assertThat(args.getValue().expiry()).isEqualTo(900);
        verifyNoInteractions(storageClient);
    }

    @Test
    void preservesSigningFailureCause() throws Exception {
        var failure = new IOException("signing failed");
        when(signingClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class))).thenThrow(failure);

        assertThatThrownBy(() -> service.generatePresignedUploadUrl(KEY, "image/png", 900))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Could not generate upload URL: signing failed")
                .hasCauseReference(failure);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://media.example.test/assets", "https://media.example.test/assets/"})
    void joinsPublicBaseAndKeyWithOneSlash(String publicBase) {
        ReflectionTestUtils.setField(service, "publicUrl", publicBase);

        assertThat(service.buildPublicUrl(KEY)).isEqualTo("https://media.example.test/assets/" + KEY);
        verifyNoInteractions(storageClient, signingClient);
    }
}
