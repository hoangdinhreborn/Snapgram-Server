package com.example.media.ai;

import com.example.media.exception.InvalidMediaException;
import com.example.media.util.UserContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiCaptionServiceTest {

    @Mock
    private ImagePreprocessor imagePreprocessor;

    @Mock
    private AiCaptionCache captionCache;

    @Mock
    private AiCaptionRateLimiter rateLimiter;

    @Mock
    private OllamaVisionClient ollamaClient;

    @InjectMocks
    private AiCaptionService aiCaptionService;

    @Test
    @DisplayName("Cache hit should return cached suggestions immediately without consuming rate limit")
    void generateSuggestions_CacheHit_ShouldReturnCached() {
        UUID userId = UUID.randomUUID();
        MockMultipartFile file = new MockMultipartFile(
                "file", "image.jpg", "image/jpeg", new byte[]{1, 2, 3}
        );

        ImagePreprocessor.ProcessedVisual visual = new ImagePreprocessor.ProcessedVisual(
                new byte[]{1, 2, 3}, "base64", "hash123", 800, 600
        );
        when(imagePreprocessor.process(any(), any(), any())).thenReturn(visual);

        CaptionSuggestion cached = new CaptionSuggestion(
                List.of("Cached 1", "Cached 2", "Cached 3"),
                List.of("#cached1", "#cached2"),
                "Cached alt text"
        );
        when(captionCache.get("hash123", CaptionTone.FRIENDLY, MediaVisualType.IMAGE))
                .thenReturn(cached);

        try (MockedStatic<UserContext> userContext = mockStatic(UserContext.class)) {
            userContext.when(UserContext::getCurrentUserId).thenReturn(userId);

            AiCaptionResponse response = aiCaptionService.generateSuggestions(
                    file, CaptionTone.FRIENDLY, MediaVisualType.IMAGE
            );

            assertThat(response).isNotNull();
            assertThat(response.cacheHit()).isTrue();
            assertThat(response.captions()).containsExactly("Cached 1", "Cached 2", "Cached 3");
            assertThat(response.hashtags()).containsExactly("#cached1", "#cached2");

            verifyNoInteractions(rateLimiter);
            verifyNoInteractions(ollamaClient);
        }
    }

    @Test
    @DisplayName("Cache miss should check rate limit, call Ollama, store in cache and return")
    void generateSuggestions_CacheMiss_ShouldCallOllamaAndCache() {
        UUID userId = UUID.randomUUID();
        MockMultipartFile file = new MockMultipartFile(
                "file", "sunset.jpg", "image/jpeg", new byte[]{1, 2, 3, 4}
        );

        ImagePreprocessor.ProcessedVisual visual = new ImagePreprocessor.ProcessedVisual(
                new byte[]{1, 2, 3, 4}, "base64_encoded", "hash456", 1024, 768
        );
        when(imagePreprocessor.process(any(), any(), any())).thenReturn(visual);
        when(captionCache.get("hash456", CaptionTone.FUNNY, MediaVisualType.VIDEO)).thenReturn(null);

        CaptionSuggestion fresh = new CaptionSuggestion(
                List.of("Fresh 1", "Fresh 2", "Fresh 3"),
                List.of("#tag1", "#tag2"),
                "Fresh alt text"
        );
        when(ollamaClient.generate("base64_encoded", CaptionTone.FUNNY, MediaVisualType.VIDEO))
                .thenReturn(fresh);

        try (MockedStatic<UserContext> userContext = mockStatic(UserContext.class)) {
            userContext.when(UserContext::getCurrentUserId).thenReturn(userId);

            AiCaptionResponse response = aiCaptionService.generateSuggestions(
                    file, CaptionTone.FUNNY, MediaVisualType.VIDEO
            );

            assertThat(response).isNotNull();
            assertThat(response.cacheHit()).isFalse();
            assertThat(response.captions()).containsExactly("Fresh 1", "Fresh 2", "Fresh 3");

            verify(rateLimiter).checkAndConsume(userId);
            verify(captionCache).put(eq("hash456"), eq(CaptionTone.FUNNY), eq(MediaVisualType.VIDEO), eq(fresh));
        }
    }


    @Test
    void rejectsMissingAndEmptyFilesBeforeCallingDependencies() {
        MockMultipartFile empty = new MockMultipartFile("file", new byte[0]);
        try (MockedStatic<UserContext> userContext = mockStatic(UserContext.class)) {
            assertThatThrownBy(() -> aiCaptionService.generateSuggestions(null, null, null))
                    .isInstanceOf(InvalidMediaException.class);
            assertThatThrownBy(() -> aiCaptionService.generateSuggestions(empty, null, null))
                    .isInstanceOf(InvalidMediaException.class);

            userContext.verifyNoInteractions();
            verifyNoInteractions(imagePreprocessor, captionCache, rateLimiter, ollamaClient);
        }
    }

    @ParameterizedTest
    @CsvSource({"IMAGE, 5242881, 5MB", "VIDEO, 20971521, 20MB"})
    void rejectsOneByteAboveLimit(MediaVisualType type, long size, String limit) {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getSize()).thenReturn(size);

        try (MockedStatic<UserContext> userContext = mockStatic(UserContext.class)) {
            assertThatThrownBy(() -> aiCaptionService.generateSuggestions(file, null, type))
                    .isInstanceOf(InvalidMediaException.class)
                    .hasMessageContaining(limit);

            userContext.verifyNoInteractions();
            verifyNoInteractions(imagePreprocessor, captionCache, rateLimiter, ollamaClient);
        }
    }

    @ParameterizedTest
    @CsvSource({"DEFAULT, IMAGE, 5242880", "VIDEO, VIDEO, 20971520"})
    void acceptsExactLimitAndDefaultsToneAndMediaType(String requestedType, MediaVisualType effectiveType, long size)
            throws IOException {
        MultipartFile file = mock(MultipartFile.class);
        byte[] bytes = {4, 5, 6};
        when(file.getSize()).thenReturn(size);
        when(file.getOriginalFilename()).thenReturn("fixture");
        when(file.getBytes()).thenReturn(bytes);
        when(imagePreprocessor.process(bytes, "fixture", effectiveType))
                .thenReturn(new ImagePreprocessor.ProcessedVisual(bytes, "encoded", "hash", 10, 20));
        CaptionSuggestion suggestion = new CaptionSuggestion(List.of("A caption"), List.of("#test"), "Alt");
        when(captionCache.get("hash", CaptionTone.FRIENDLY, effectiveType)).thenReturn(suggestion);
        MediaVisualType type = "DEFAULT".equals(requestedType) ? null : MediaVisualType.valueOf(requestedType);

        try (MockedStatic<UserContext> ignored = mockStatic(UserContext.class)) {
            var response = aiCaptionService.generateSuggestions(file, null, type);

            assertThat(response).isEqualTo(new AiCaptionResponse(
                    suggestion.captions(), suggestion.hashtags(), suggestion.altText(), true));
            verifyNoInteractions(rateLimiter, ollamaClient);
        }
    }

    @Test
    void rejectsUnreadableFileBeforePreprocessing() throws IOException {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getBytes()).thenThrow(new IOException("read failed"));

        try (MockedStatic<UserContext> ignored = mockStatic(UserContext.class)) {
            assertThatThrownBy(() -> aiCaptionService.generateSuggestions(file, null, null))
                    .isInstanceOf(InvalidMediaException.class);

            verifyNoInteractions(imagePreprocessor, captionCache, rateLimiter, ollamaClient);
        }
    }

    @Test
    void doesNotCallOllamaOrWriteCacheWhenRateLimited() {
        UUID userId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        byte[] bytes = {1};
        MockMultipartFile file = new MockMultipartFile("file", "fixture.png", "image/png", bytes);
        when(imagePreprocessor.process(bytes, "fixture.png", MediaVisualType.IMAGE))
                .thenReturn(new ImagePreprocessor.ProcessedVisual(bytes, "encoded", "hash", 10, 20));
        var rejection = new RateLimitExceededException("rate limited", 12);
        doThrow(rejection).when(rateLimiter).checkAndConsume(userId);

        try (MockedStatic<UserContext> userContext = mockStatic(UserContext.class)) {
            userContext.when(UserContext::getCurrentUserId).thenReturn(userId);

            assertThatThrownBy(() -> aiCaptionService.generateSuggestions(file, null, null))
                    .isSameAs(rejection);
            verify(captionCache).get("hash", CaptionTone.FRIENDLY, MediaVisualType.IMAGE);
            verifyNoMoreInteractions(captionCache);
            verifyNoInteractions(ollamaClient);
        }
    }

    @Test
    void propagatesOllamaTimeoutWithoutCachingAResult() {
        UUID userId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        byte[] bytes = {1};
        var file = new MockMultipartFile("file", "fixture.png", "image/png", bytes);
        when(imagePreprocessor.process(bytes, "fixture.png", MediaVisualType.IMAGE))
                .thenReturn(new ImagePreprocessor.ProcessedVisual(bytes, "encoded", "hash", 10, 20));
        var timeout = new AiTimeoutException("AI timeout");
        when(ollamaClient.generate("encoded", CaptionTone.FRIENDLY, MediaVisualType.IMAGE)).thenThrow(timeout);

        try (MockedStatic<UserContext> userContext = mockStatic(UserContext.class)) {
            userContext.when(UserContext::getCurrentUserId).thenReturn(userId);

            assertThatThrownBy(() -> aiCaptionService.generateSuggestions(file, null, null))
                    .isSameAs(timeout);
            var order = inOrder(captionCache, rateLimiter, ollamaClient);
            order.verify(captionCache).get("hash", CaptionTone.FRIENDLY, MediaVisualType.IMAGE);
            order.verify(rateLimiter).checkAndConsume(userId);
            order.verify(ollamaClient).generate("encoded", CaptionTone.FRIENDLY, MediaVisualType.IMAGE);
            verifyNoMoreInteractions(captionCache);
        }
    }
}
