package ph.quickdish.api.catalog;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;

/** Builds small, structurally valid sample images and deliberately hostile variants of them. */
final class TestImages {
    static final int FIVE_MIB = 5 * 1024 * 1024;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private TestImages() {
    }

    static byte[] png(int width, int height) {
        return encode(width, height, "png");
    }

    static byte[] jpeg(int width, int height) {
        return encode(width, height, "jpg");
    }

    private static byte[] encode(int width, int height, String format) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                image.setRGB(x, y, (x * 31 + y * 17) & 0xFFFFFF);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, format, out)) {
                throw new IllegalStateException("No writer for " + format);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /**
     * A WebP container with the right framing and a VP8L header for the given size. The bitstream is
     * filler: the service validates structure, it does not decode pixels.
     */
    static byte[] webp(int width, int height, int bitstreamBytes) {
        ByteBuffer chunk = ByteBuffer.allocate(5 + bitstreamBytes).order(ByteOrder.LITTLE_ENDIAN);
        chunk.put((byte) 0x2F);
        chunk.putInt((width - 1) | ((height - 1) << 14));
        chunk.put(new byte[bitstreamBytes]);
        return riff(chunk(new byte[0], "VP8L", chunk.array()));
    }

    static byte[] webpWithMetadata(int width, int height, String metadata) {
        byte[] image = webp(width, height, 16);
        byte[] exif = chunk(new byte[0], "EXIF", metadata.getBytes(StandardCharsets.ISO_8859_1));
        byte[] body = Arrays.copyOfRange(image, 12, image.length);
        return riff(concat(body, exif));
    }

    private static byte[] riff(byte[] chunks) {
        ByteBuffer out = ByteBuffer.allocate(12 + chunks.length).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        out.putInt(4 + chunks.length);
        out.put("WEBP".getBytes(StandardCharsets.US_ASCII));
        out.put(chunks);
        return out.array();
    }

    private static byte[] chunk(byte[] prefix, String fourcc, byte[] data) {
        int padded = data.length + (data.length & 1);
        ByteBuffer out = ByteBuffer.allocate(prefix.length + 8 + padded).order(ByteOrder.LITTLE_ENDIAN);
        out.put(prefix).put(fourcc.getBytes(StandardCharsets.US_ASCII)).putInt(data.length).put(data);
        return out.array();
    }

    /** Pads a valid PNG with a benign ancillary text chunk so the file is exactly {@code size} bytes. */
    static byte[] padPng(byte[] png, int size) {
        int fill = size - png.length - 12 - "Comment\0".length();
        if (fill < 0) {
            throw new IllegalArgumentException("Image is already larger than " + size);
        }
        byte[] data = concat("Comment\0".getBytes(StandardCharsets.ISO_8859_1), filler(fill));
        return insertPngChunk(png, "tEXt", data);
    }

    static byte[] pngWithText(byte[] png, String text) {
        return insertPngChunk(png, "tEXt", ("Comment\0" + text).getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Inserts a chunk just before IEND, with a correct CRC. */
    static byte[] insertPngChunk(byte[] png, String type, byte[] data) {
        int iend = png.length - 12;
        ByteBuffer chunk = ByteBuffer.allocate(12 + data.length);
        chunk.putInt(data.length).put(type.getBytes(StandardCharsets.US_ASCII)).put(data);
        CRC32 crc = new CRC32();
        crc.update(chunk.array(), 4, 4 + data.length);
        chunk.putInt((int) crc.getValue());
        return concat(Arrays.copyOfRange(png, 0, iend), chunk.array(), Arrays.copyOfRange(png, iend, png.length));
    }

    /** Pads a JPEG with COM segments of benign filler so the file is exactly {@code size} bytes. */
    static byte[] padJpeg(byte[] jpeg, int size) {
        int remaining = size - jpeg.length;
        ByteArrayOutputStream segments = new ByteArrayOutputStream();
        while (remaining > 0) {
            int segment = Math.min(remaining, 65_535 + 2);
            if (remaining - segment > 0 && remaining - segment < 4) {
                segment -= 4;
            }
            if (segment < 4) {
                throw new IllegalArgumentException("Cannot pad by " + remaining);
            }
            segments.write(0xFF);
            segments.write(0xFE);
            int length = segment - 2;
            segments.write(length >> 8);
            segments.write(length & 0xFF);
            segments.writeBytes(filler(segment - 4));
            remaining -= segment;
        }
        return concat(Arrays.copyOfRange(jpeg, 0, 2), segments.toByteArray(), Arrays.copyOfRange(jpeg, 2, jpeg.length));
    }

    static byte[] jpegWithComment(byte[] jpeg, String comment) {
        byte[] text = comment.getBytes(StandardCharsets.ISO_8859_1);
        byte[] segment = {(byte) 0xFF, (byte) 0xFE, (byte) ((text.length + 2) >> 8), (byte) ((text.length + 2) & 0xFF)};
        return concat(Arrays.copyOfRange(jpeg, 0, 2), segment, text, Arrays.copyOfRange(jpeg, 2, jpeg.length));
    }

    static byte[] webpPadded(int size) {
        int overhead = webp(1, 1, 0).length;
        return webp(1, 1, size - overhead);
    }

    static byte[] withTrailing(byte[] image, byte[] trailing) {
        return concat(image, trailing);
    }

    static byte[] filler(int length) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) 'A');
        return bytes;
    }

    static byte[] pngSignatureOnly() {
        return PNG_SIGNATURE.clone();
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
