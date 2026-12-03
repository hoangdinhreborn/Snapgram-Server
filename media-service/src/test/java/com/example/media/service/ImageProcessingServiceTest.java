package com.example.media.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class ImageProcessingServiceTest {

    private final ImageProcessingService service = new ImageProcessingService();

    @Test
    void extractsOriginalDimensionsFromPng() throws IOException {
        assertThat(service.extractDimensions(png(321, 123)))
                .isEqualTo(new ImageProcessingService.Dimensions(321, 123));
    }

    @ParameterizedTest
    @CsvSource({"800,400,400,200", "400,800,200,400"})
    void generatesDecodableJpegWithoutChangingAspectRatio(
            int width, int height, int thumbnailWidth, int thumbnailHeight) throws IOException {
        byte[] thumbnail = service.generateThumbnail(png(width, height));

        assertThat(thumbnail).startsWith((byte) 0xff, (byte) 0xd8);
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(thumbnail));
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isEqualTo(thumbnailWidth);
        assertThat(decoded.getHeight()).isEqualTo(thumbnailHeight);
        Color center = new Color(decoded.getRGB(thumbnailWidth / 2, thumbnailHeight / 2));
        assertThat(center.getRed()).isGreaterThan(200);
        assertThat(center.getGreen()).isLessThan(30);
        assertThat(center.getBlue()).isLessThan(30);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "invalid image")
    void returnsAbsentDimensionsAndThumbnailForUnreadableInput(String input) {
        byte[] bytes = input == null ? null : input.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(service.extractDimensions(bytes)).isEqualTo(new ImageProcessingService.Dimensions(null, null));
        assertThat(service.generateThumbnail(bytes)).isNull();
    }

    private byte[] png(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.RED);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        try (var output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }
}
