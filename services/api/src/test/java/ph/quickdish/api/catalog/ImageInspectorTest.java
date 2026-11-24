package ph.quickdish.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ph.quickdish.api.catalog.InvalidImageException.Reason;

class ImageInspectorTest {

    // ----------------------------------------------------------------------------------- accepted

    @Test
    void acceptsAPngAndReportsItsDimensions() {
        InspectedImage image = ImageInspector.inspect(TestImages.png(40, 30));

        assertThat(image.type()).isEqualTo(ImageType.PNG);
        assertThat(image.width()).isEqualTo(40);
        assertThat(image.height()).isEqualTo(30);
        assertThat(image.type().contentType()).isEqualTo("image/png");
        assertThat(image.type().extension()).isEqualTo("png");
    }

    @Test
    void acceptsAJpegAndReportsItsDimensions() {
        InspectedImage image = ImageInspector.inspect(TestImages.jpeg(64, 48));

        assertThat(image.type()).isEqualTo(ImageType.JPEG);
        assertThat(image.width()).isEqualTo(64);
        assertThat(image.height()).isEqualTo(48);
        assertThat(image.type().contentType()).isEqualTo("image/jpeg");
        assertThat(image.type().extension()).isEqualTo("jpg");
    }

    @Test
    void acceptsAWebpAndReportsItsDimensions() {
        InspectedImage image = ImageInspector.inspect(TestImages.webp(320, 200, 33));

        assertThat(image.type()).isEqualTo(ImageType.WEBP);
        assertThat(image.width()).isEqualTo(320);
        assertThat(image.height()).isEqualTo(200);
        assertThat(image.type().contentType()).isEqualTo("image/webp");
        assertThat(image.type().extension()).isEqualTo("webp");
    }

    @Test
    void acceptsBenignMetadataInEveryFormat() {
        assertThat(ImageInspector.inspect(TestImages.pngWithText(TestImages.png(8, 8), "Lunch special")).type())
                .isEqualTo(ImageType.PNG);
        assertThat(ImageInspector.inspect(TestImages.jpegWithComment(TestImages.jpeg(8, 8), "Lunch special")).type())
                .isEqualTo(ImageType.JPEG);
        assertThat(ImageInspector.inspect(TestImages.webpWithMetadata(8, 8, "Lunch special")).type())
                .isEqualTo(ImageType.WEBP);
    }

    @Test
    void acceptsFilesPaddedToExactlyFiveMebibytes() {
        assertThat(ImageInspector.inspect(TestImages.padPng(TestImages.png(8, 8), TestImages.FIVE_MIB)).type())
                .isEqualTo(ImageType.PNG);
        assertThat(ImageInspector.inspect(TestImages.padJpeg(TestImages.jpeg(8, 8), TestImages.FIVE_MIB)).type())
                .isEqualTo(ImageType.JPEG);
        assertThat(ImageInspector.inspect(TestImages.webpPadded(TestImages.FIVE_MIB)).type())
                .isEqualTo(ImageType.WEBP);
    }

    // ----------------------------------------------------------------------------------- rejected

    static Stream<Arguments> rejected() {
        byte[] png = TestImages.png(16, 16);
        byte[] jpeg = TestImages.jpeg(16, 16);
        byte[] webp = TestImages.webp(16, 16, 24);
        byte[] zip = {'P', 'K', 3, 4, 0, 0, 0, 0};
        byte[] script = "<script>alert(1)</script>".getBytes(StandardCharsets.US_ASCII);
        byte[] php = "<?php system($_GET['c']); ?>".getBytes(StandardCharsets.US_ASCII);
        byte[] elf = {0x7F, 'E', 'L', 'F', 2, 1, 1, 0};
        byte[] pe = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};
        return Stream.of(
                Arguments.of("empty", new byte[0], Reason.UNSUPPORTED_FORMAT),
                Arguments.of("one byte", new byte[] {1}, Reason.UNSUPPORTED_FORMAT),
                Arguments.of("windows executable", TestImages.concat(pe, new byte[64]), Reason.UNSUPPORTED_FORMAT),
                Arguments.of("linux executable", TestImages.concat(elf, new byte[64]), Reason.UNSUPPORTED_FORMAT),
                Arguments.of("shell script", "#!/bin/sh\nrm -rf /\n".getBytes(StandardCharsets.US_ASCII),
                        Reason.UNSUPPORTED_FORMAT),
                Arguments.of("html", "<html><script>1</script></html>".getBytes(StandardCharsets.US_ASCII),
                        Reason.UNSUPPORTED_FORMAT),
                Arguments.of("svg", "<svg xmlns='http://www.w3.org/2000/svg'><script/></svg>"
                        .getBytes(StandardCharsets.US_ASCII), Reason.UNSUPPORTED_FORMAT),
                Arguments.of("gif", "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1),
                        Reason.UNSUPPORTED_FORMAT),
                Arguments.of("png signature alone", TestImages.pngSignatureOnly(), Reason.MALFORMED),
                Arguments.of("truncated png", Arrays.copyOf(png, png.length - 20), Reason.MALFORMED),
                Arguments.of("truncated jpeg", Arrays.copyOf(jpeg, jpeg.length - 20), Reason.MALFORMED),
                Arguments.of("truncated webp", Arrays.copyOf(webp, webp.length - 3), Reason.MALFORMED),
                Arguments.of("png with wrong chunk crc", corruptPngCrc(png), Reason.MALFORMED),
                Arguments.of("riff that is not webp", riffOf("WAVE"), Reason.UNSUPPORTED_FORMAT),
                Arguments.of("png followed by script", TestImages.withTrailing(png, script), Reason.TRAILING_DATA),
                Arguments.of("png followed by zip", TestImages.withTrailing(png, zip), Reason.TRAILING_DATA),
                Arguments.of("png followed by executable", TestImages.withTrailing(png, pe), Reason.TRAILING_DATA),
                Arguments.of("jpeg followed by zip", TestImages.withTrailing(jpeg, zip), Reason.TRAILING_DATA),
                Arguments.of("jpeg followed by php", TestImages.withTrailing(jpeg, php), Reason.TRAILING_DATA),
                Arguments.of("webp followed by script", TestImages.withTrailing(webp, script), Reason.TRAILING_DATA),
                Arguments.of("png text chunk with php", TestImages.pngWithText(png, "x<?php echo 1;"),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("png text chunk with script", TestImages.pngWithText(png, "<SCRIPT src=x>"),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("png text chunk with executable", TestImages.insertPngChunk(png, "tEXt",
                        TestImages.concat("Comment\0".getBytes(StandardCharsets.ISO_8859_1), pe)),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("jpeg comment with script", TestImages.jpegWithComment(jpeg, "<script>x</script>"),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("jpeg comment with html", TestImages.jpegWithComment(jpeg, "<!DOCTYPE html><html>"),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("jpeg comment with elf", TestImages.jpegWithComment(jpeg,
                        new String(elf, StandardCharsets.ISO_8859_1)), Reason.SUSPICIOUS_CONTENT),
                Arguments.of("webp metadata with php", TestImages.webpWithMetadata(8, 8, "<?php"),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("webp metadata with svg", TestImages.webpWithMetadata(8, 8, "<svg onload=1>"),
                        Reason.SUSPICIOUS_CONTENT),
                Arguments.of("zero width png", withPngSize(png, 0, 16), Reason.DIMENSIONS),
                Arguments.of("huge png", withPngSize(png, 40_000, 40_000), Reason.DIMENSIONS),
                Arguments.of("huge webp", TestImages.webp(16_000, 16_000, 8), Reason.DIMENSIONS));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejected")
    void rejectsHostileOrBrokenContent(String name, byte[] content, Reason reason) {
        assertThatThrownBy(() -> ImageInspector.inspect(content))
                .isInstanceOfSatisfying(InvalidImageException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void rejectionMessagesNeverEchoTheUploadedBytes() {
        byte[] hostile = TestImages.pngWithText(TestImages.png(8, 8), "<?php SECRET-MARKER ?>");

        assertThatThrownBy(() -> ImageInspector.inspect(hostile))
                .isInstanceOf(InvalidImageException.class)
                .message().doesNotContain("SECRET-MARKER").doesNotContain("<?php");
    }

    // ------------------------------------------------------------------------------------ helpers

    private static byte[] corruptPngCrc(byte[] png) {
        byte[] copy = png.clone();
        // The IHDR CRC sits right after its 13 data bytes: signature 8 + length 4 + type 4 + data 13.
        copy[8 + 4 + 4 + 13] ^= 0x55;
        return copy;
    }

    private static byte[] withPngSize(byte[] png, int width, int height) {
        byte[] copy = png.clone();
        putInt(copy, 16, width);
        putInt(copy, 20, height);
        // Keep the IHDR CRC valid so only the dimensions are wrong.
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(copy, 12, 4 + 13);
        putInt(copy, 29, (int) crc.getValue());
        return copy;
    }

    private static void putInt(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 24);
        target[offset + 1] = (byte) (value >>> 16);
        target[offset + 2] = (byte) (value >>> 8);
        target[offset + 3] = (byte) value;
    }

    private static byte[] riffOf(String form) {
        byte[] riff = TestImages.webp(8, 8, 8);
        System.arraycopy(form.getBytes(StandardCharsets.US_ASCII), 0, riff, 8, 4);
        return riff;
    }
}
