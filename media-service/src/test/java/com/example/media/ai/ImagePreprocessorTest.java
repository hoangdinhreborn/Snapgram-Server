package com.example.media.ai;

import com.example.media.exception.InvalidMediaException;
import net.coobird.thumbnailator.Thumbnails;
import org.jcodec.api.FrameGrab;
import org.jcodec.common.model.Picture;
import org.jcodec.scale.AWTUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

class ImagePreprocessorTest {

    private final ImagePreprocessor preprocessor = new ImagePreprocessor();

    private byte[] createSampleJpeg(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", baos);
        return baos.toByteArray();
    }

    private byte[] createSamplePng(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", baos);
        return baos.toByteArray();
    }

    @Test
    @DisplayName("Process valid JPEG image: should resize, compress and compute hash")
    void process_ValidJpeg_ShouldSucceed() throws IOException {
        byte[] jpegBytes = createSampleJpeg(1200, 800);

        ImagePreprocessor.ProcessedVisual result = preprocessor.process(jpegBytes, "test.jpg", MediaVisualType.IMAGE);

        assertThat(result).isNotNull();
        assertThat(result.jpegBytes()).isNotEmpty();
        assertThat(result.base64()).isNotEmpty();
        assertThat(result.sha256Hex()).hasSize(64);
        assertThat(result.width()).isEqualTo(1200);
        assertThat(result.height()).isEqualTo(800);
    }

    @Test
    @DisplayName("Process valid PNG image: should convert to JPEG and compute sha256")
    void process_ValidPng_ShouldSucceed() throws IOException {
        byte[] pngBytes = createSamplePng(500, 500);

        ImagePreprocessor.ProcessedVisual result = preprocessor.process(pngBytes, "test.png", MediaVisualType.IMAGE);

        assertThat(result).isNotNull();
        assertThat(result.jpegBytes()).isNotEmpty();
        assertThat(result.sha256Hex()).hasSize(64);
    }

    @Test
    @DisplayName("Magic bytes validator rejects fake executable file disguised as jpg")
    void validateImageMagicBytes_FakeImage_ShouldThrowInvalidMedia() {
        byte[] fakeBytes = new byte[]{0x4D, 0x5A, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};

        assertThatThrownBy(() -> preprocessor.validateImageMagicBytes(fakeBytes))
                .isInstanceOf(InvalidMediaException.class)
                .hasMessageContaining("Unsupported file type");
    }

    @Test
    @DisplayName("Empty or tiny byte array should throw InvalidMediaException")
    void process_EmptyBytes_ShouldThrowInvalidMedia() {
        assertThatThrownBy(() -> preprocessor.process(new byte[0], "empty.jpg", MediaVisualType.IMAGE))
                .isInstanceOf(InvalidMediaException.class)
                .hasMessageContaining("File is empty");
    }

    @Test
    @DisplayName("SHA-256 computation is deterministic for same input")
    void computeSha256_ShouldBeConsistent() {
        byte[] input = "Snapgram AI Caption Test Content".getBytes();
        String hash1 = preprocessor.computeSha256(input);
        String hash2 = preprocessor.computeSha256(input);

        assertThat(hash1).isEqualTo(hash2);
        assertThat(hash1).hasSize(64);
    }


    @Test
    void rejectsMissingContentAndRecognizesTooShortInput() {
        assertThatThrownBy(() -> preprocessor.process(null, "missing.png", MediaVisualType.IMAGE))
                .isInstanceOf(InvalidMediaException.class)
                .hasMessage("File is empty or missing");
        assertThatThrownBy(() -> preprocessor.process(new byte[11], "short.png", MediaVisualType.IMAGE))
                .isInstanceOf(InvalidMediaException.class)
                .hasMessage("File is too small to be a valid image");
    }

    @ParameterizedTest
    @ValueSource(strings = {"JPEG", "PNG", "WEBP"})
    void rejectsImageHeaderIfAnyRequiredSignatureByteIsWrong(String format) {
        byte[] header = new byte[12];
        int[] significantOffsets = switch (format) {
            case "JPEG" -> {
                header[0] = (byte) 0xff;
                header[1] = (byte) 0xd8;
                header[2] = (byte) 0xff;
                yield new int[]{0, 1, 2};
            }
            case "PNG" -> {
                header[0] = (byte) 0x89;
                header[1] = 'P';
                header[2] = 'N';
                header[3] = 'G';
                yield new int[]{0, 1, 2, 3};
            }
            case "WEBP" -> {
                System.arraycopy("RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII), 0, header, 0, 12);
                yield new int[]{0, 1, 2, 3, 8, 9, 10, 11};
            }
            default -> throw new AssertionError(format);
        };

        preprocessor.validateImageMagicBytes(header);
        for (int offset : significantOffsets) {
            byte[] damaged = header.clone();
            damaged[offset] = 0;
            assertThatThrownBy(() -> preprocessor.validateImageMagicBytes(damaged))
                    .as("%s signature byte at offset %d", format, offset)
                    .isInstanceOf(InvalidMediaException.class)
                    .hasMessageContaining("Unsupported file type");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 5, 6, 7})
    void doesNotIdentifyMp4IfAnyFtypByteIsWrong(int offset) {
        byte[] header = "0000ftyp0000".getBytes(StandardCharsets.US_ASCII);

        assertThat(preprocessor.isMp4Video(header)).isTrue();
        header[offset] = 0;
        assertThat(preprocessor.isMp4Video(header)).isFalse();
    }

    @Test
    void convertsDetectedMp4KeyframeAndCleansUpTemporaryFile() throws Exception {
        byte[] videoHeader = "0000ftyp0000".getBytes(StandardCharsets.US_ASCII);
        Picture picture = mock(Picture.class);
        var temporaryFile = new AtomicReference<File>();
        BufferedImage frame = new BufferedImage(1200, 600, BufferedImage.TYPE_INT_RGB);

        try (var frames = mockStatic(FrameGrab.class); var awt = mockStatic(AWTUtil.class)) {
            frames.when(() -> FrameGrab.getFrameFromFile(any(File.class), eq(0))).thenAnswer(call -> {
                File file = call.getArgument(0);
                temporaryFile.set(file);
                assertThat(Files.readAllBytes(file.toPath())).containsExactly(videoHeader);
                return picture;
            });
            awt.when(() -> AWTUtil.toBufferedImage(picture)).thenReturn(frame);

            var result = preprocessor.process(videoHeader, "upload", MediaVisualType.IMAGE);

            assertThat(result.width()).isEqualTo(1200);
            assertThat(result.height()).isEqualTo(600);
            assertThat(Base64.getDecoder().decode(result.base64())).containsExactly(result.jpegBytes());
            BufferedImage jpeg = ImageIO.read(new ByteArrayInputStream(result.jpegBytes()));
            assertThat(jpeg.getWidth()).isEqualTo(1024);
            assertThat(jpeg.getHeight()).isEqualTo(512);
            frames.verify(() -> FrameGrab.getFrameFromFile(temporaryFile.get(), 0));
            assertThat(temporaryFile.get()).doesNotExist();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void fallsBackToImageWhenVideoDecoderCannotReturnFrame(boolean decoderThrows) throws Exception {
        byte[] png = createSamplePng(640, 320);
        var temporaryFile = new AtomicReference<File>();
        try (var frames = mockStatic(FrameGrab.class)) {
            frames.when(() -> FrameGrab.getFrameFromFile(any(File.class), eq(0))).thenAnswer(call -> {
                temporaryFile.set(call.getArgument(0));
                if (decoderThrows) {
                    throw new IOException("frame extraction failed");
                }
                return null;
            });

            var result = preprocessor.process(png, "upload", MediaVisualType.VIDEO);

            assertThat(result.width()).isEqualTo(640);
            assertThat(result.height()).isEqualTo(320);
            assertThat(result.jpegBytes()).startsWith((byte) 0xff, (byte) 0xd8);
            assertThat(temporaryFile.get()).doesNotExist();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsImageWithAcceptedHeaderWhenDecoderCannotReadIt(boolean decoderThrows) {
        byte[] header = "RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII);
        try (var imageIo = mockStatic(ImageIO.class)) {
            if (decoderThrows) {
                imageIo.when(() -> ImageIO.read(any(InputStream.class)))
                        .thenThrow(new IOException("image decoding failed"));
            }
            assertThatThrownBy(() -> preprocessor.process(header, "upload.webp", MediaVisualType.IMAGE))
                    .isInstanceOf(InvalidMediaException.class)
                    .hasMessage(decoderThrows ? "Invalid or corrupted image file" : "Could not read visual media content");
        }
    }

    @Test
    void translatesThumbnailEncoderFailureToInvalidMedia() throws IOException {
        byte[] png = createSamplePng(48, 32);
        try (var thumbnails = mockStatic(Thumbnails.class)) {
            thumbnails.when(() -> Thumbnails.of(any(BufferedImage.class)))
                    .thenThrow(new IllegalArgumentException("encoding failed"));

            assertThatThrownBy(() -> preprocessor.process(png, "upload.png", MediaVisualType.IMAGE))
                    .isInstanceOf(InvalidMediaException.class)
                    .hasMessage("Failed to preprocess media for AI vision analysis");
        }
    }
}
