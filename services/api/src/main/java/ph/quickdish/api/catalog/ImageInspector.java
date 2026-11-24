package ph.quickdish.api.catalog;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import ph.quickdish.api.catalog.InvalidImageException.Reason;

/**
 * Decides, from the bytes alone, whether a file is a JPEG, PNG or WebP image that is safe to store and later serve.
 * The client's file name and content type are never consulted here.
 *
 * <p>The format comes from the file's leading magic bytes. Then the container is walked end to end: every PNG chunk
 * is length- and CRC-checked, every JPEG segment and the entropy-coded data are stepped through to the end-of-image
 * marker, and every WebP chunk must fit the RIFF size. Anything after the end of the image is rejected, which is how
 * appended archives, scripts and executables (polyglots) are caught. Metadata regions (PNG ancillary chunks, JPEG
 * APPn and COM segments, WebP metadata chunks) are scanned for script, markup and executable signatures. Pixel
 * data is not decoded; dimensions come from the headers and are capped so a tiny file cannot expand into a huge
 * bitmap in a later consumer.
 */
final class ImageInspector {
    static final int MAX_SIDE = 12_000;
    static final long MAX_PIXELS = 50_000_000L;

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final int PNG_MAX_CHUNK = Integer.MAX_VALUE;

    /** Lower-case text signatures searched case-insensitively in metadata. */
    private static final List<byte[]> TEXT_SIGNATURES = List.of(
            "<?php", "<?=", "<script", "<html", "<!doctype", "<svg", "<iframe", "<object", "<embed", "javascript:",
            "#!/").stream().map(text -> text.getBytes(StandardCharsets.US_ASCII)).toList();
    /** Exact binary signatures of executables. */
    private static final List<byte[]> BINARY_SIGNATURES = List.of(
            new byte[] {0x7F, 'E', 'L', 'F'},
            new byte[] {'M', 'Z', (byte) 0x90, 0x00},
            new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});

    private ImageInspector() {
    }

    /**
     * Inspects the file.
     *
     * @throws InvalidImageException when it is not an acceptable image
     */
    static InspectedImage inspect(byte[] content) {
        if (startsWith(content, PNG_SIGNATURE)) {
            return png(content);
        }
        if (content.length >= 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8
                && (content[2] & 0xFF) == 0xFF) {
            return jpeg(content);
        }
        if (content.length >= 12 && ascii(content, 0, "RIFF") && ascii(content, 8, "WEBP")) {
            return webp(content);
        }
        throw new InvalidImageException(Reason.UNSUPPORTED_FORMAT);
    }

    // ------------------------------------------------------------------------------------------- PNG

    private static InspectedImage png(byte[] c) {
        int pos = PNG_SIGNATURE.length;
        int width = 0;
        int height = 0;
        boolean sawHeader = false;
        boolean sawData = false;
        while (true) {
            if (c.length - pos < 12) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            long length = u32be(c, pos);
            if (length > PNG_MAX_CHUNK || pos + 12L + length > c.length) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            int dataStart = pos + 8;
            int dataEnd = dataStart + (int) length;
            String type = new String(c, pos + 4, 4, StandardCharsets.ISO_8859_1);
            CRC32 crc = new CRC32();
            crc.update(c, pos + 4, 4 + (int) length);
            if (crc.getValue() != u32be(c, dataEnd)) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            if (!sawHeader && !"IHDR".equals(type)) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            switch (type) {
                case "IHDR" -> {
                    if (sawHeader || length != 13) {
                        throw new InvalidImageException(Reason.MALFORMED);
                    }
                    sawHeader = true;
                    long w = u32be(c, dataStart);
                    long h = u32be(c, dataStart + 4);
                    checkDimensions(w, h);
                    width = (int) w;
                    height = (int) h;
                }
                case "IDAT" -> sawData = true;
                case "PLTE" -> {
                    // Palette entries are pixel data, not metadata.
                }
                case "IEND" -> {
                    if (length != 0 || !sawData) {
                        throw new InvalidImageException(Reason.MALFORMED);
                    }
                    if (dataEnd + 4 != c.length) {
                        throw new InvalidImageException(Reason.TRAILING_DATA);
                    }
                    return new InspectedImage(ImageType.PNG, width, height);
                }
                default -> {
                    if (Character.isUpperCase(type.charAt(0))) {
                        // An unknown critical chunk: a decoder must refuse the file, so do we.
                        throw new InvalidImageException(Reason.MALFORMED);
                    }
                    rejectSuspicious(c, dataStart, dataEnd);
                }
            }
            pos = dataEnd + 4;
        }
    }

    // ------------------------------------------------------------------------------------------ JPEG

    private static InspectedImage jpeg(byte[] c) {
        int pos = 2;
        int width = 0;
        int height = 0;
        boolean sawFrame = false;
        boolean sawScan = false;
        while (true) {
            while (pos + 1 < c.length && (c[pos] & 0xFF) == 0xFF && (c[pos + 1] & 0xFF) == 0xFF) {
                pos++; // fill bytes before a marker
            }
            if (pos + 2 > c.length || (c[pos] & 0xFF) != 0xFF) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            int marker = c[pos + 1] & 0xFF;
            pos += 2;
            if (marker == 0xD9) {
                if (!sawFrame || !sawScan) {
                    throw new InvalidImageException(Reason.MALFORMED);
                }
                if (pos != c.length) {
                    throw new InvalidImageException(Reason.TRAILING_DATA);
                }
                return new InspectedImage(ImageType.JPEG, width, height);
            }
            if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                throw new InvalidImageException(Reason.MALFORMED); // standalone markers do not occur here
            }
            if (pos + 2 > c.length) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            int length = u16be(c, pos);
            if (length < 2 || pos + length > c.length) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            int dataStart = pos + 2;
            int dataEnd = pos + length;
            if (isStartOfFrame(marker)) {
                if (length < 8) {
                    throw new InvalidImageException(Reason.MALFORMED);
                }
                height = u16be(c, dataStart + 1);
                width = u16be(c, dataStart + 3);
                checkDimensions(width, height);
                sawFrame = true;
            } else if ((marker >= 0xE0 && marker <= 0xEF) || marker == 0xFE) {
                rejectSuspicious(c, dataStart, dataEnd);
            }
            pos = dataEnd;
            if (marker == 0xDA) {
                if (!sawFrame) {
                    throw new InvalidImageException(Reason.MALFORMED);
                }
                sawScan = true;
                pos = skipEntropyCodedData(c, pos);
            }
        }
    }

    private static boolean isStartOfFrame(int marker) {
        return marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
    }

    /** Steps over scan data up to the next real marker (stuffed 0xFF00, restart markers and fill bytes stay inside). */
    private static int skipEntropyCodedData(byte[] c, int start) {
        int pos = start;
        while (pos < c.length) {
            if ((c[pos] & 0xFF) != 0xFF) {
                pos++;
                continue;
            }
            if (pos + 1 >= c.length) {
                break;
            }
            int next = c[pos + 1] & 0xFF;
            if (next == 0x00 || (next >= 0xD0 && next <= 0xD7)) {
                pos += 2;
            } else if (next == 0xFF) {
                pos++;
            } else {
                return pos;
            }
        }
        throw new InvalidImageException(Reason.MALFORMED);
    }

    // ------------------------------------------------------------------------------------------ WebP

    private static InspectedImage webp(byte[] c) {
        long riffSize = u32le(c, 4);
        long end = riffSize + 8;
        if (riffSize < 12 || end > c.length) {
            throw new InvalidImageException(Reason.MALFORMED);
        }
        if (end < c.length) {
            throw new InvalidImageException(Reason.TRAILING_DATA);
        }
        int limit = (int) end;
        int pos = 12;
        int canvasWidth = 0;
        int canvasHeight = 0;
        int bitstreamWidth = 0;
        int bitstreamHeight = 0;
        boolean sawImage = false;
        boolean first = true;
        while (pos < limit) {
            if (limit - pos < 8) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            String fourcc = new String(c, pos, 4, StandardCharsets.ISO_8859_1);
            long size = u32le(c, pos + 4);
            long padded = size + (size & 1);
            int dataStart = pos + 8;
            if (dataStart + padded > limit) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            int dataEnd = dataStart + (int) size;
            if (first && !List.of("VP8 ", "VP8L", "VP8X").contains(fourcc)) {
                throw new InvalidImageException(Reason.MALFORMED);
            }
            first = false;
            switch (fourcc) {
                case "VP8X" -> {
                    if (size < 10) {
                        throw new InvalidImageException(Reason.MALFORMED);
                    }
                    canvasWidth = 1 + u24le(c, dataStart + 4);
                    canvasHeight = 1 + u24le(c, dataStart + 7);
                    checkDimensions(canvasWidth, canvasHeight);
                }
                case "VP8L" -> {
                    if (size < 5 || (c[dataStart] & 0xFF) != 0x2F) {
                        throw new InvalidImageException(Reason.MALFORMED);
                    }
                    long bits = u32le(c, dataStart + 1);
                    bitstreamWidth = (int) (bits & 0x3FFF) + 1;
                    bitstreamHeight = (int) ((bits >> 14) & 0x3FFF) + 1;
                    sawImage = true;
                }
                case "VP8 " -> {
                    if (size < 10 || (c[dataStart + 3] & 0xFF) != 0x9D || (c[dataStart + 4] & 0xFF) != 0x01
                            || (c[dataStart + 5] & 0xFF) != 0x2A) {
                        throw new InvalidImageException(Reason.MALFORMED);
                    }
                    bitstreamWidth = u16le(c, dataStart + 6) & 0x3FFF;
                    bitstreamHeight = u16le(c, dataStart + 8) & 0x3FFF;
                    sawImage = true;
                }
                case "ANMF" -> sawImage = true; // an animation frame carries its own bitstream
                case "ALPH", "ANIM" -> {
                    // Alpha and animation parameters are pixel data, not metadata.
                }
                default -> rejectSuspicious(c, dataStart, dataEnd); // EXIF, XMP, ICCP and unknown chunks
            }
            pos = dataStart + (int) padded;
        }
        if (!sawImage) {
            throw new InvalidImageException(Reason.MALFORMED);
        }
        int width = canvasWidth > 0 ? canvasWidth : bitstreamWidth;
        int height = canvasHeight > 0 ? canvasHeight : bitstreamHeight;
        checkDimensions(width, height);
        return new InspectedImage(ImageType.WEBP, width, height);
    }

    // ----------------------------------------------------------------------------------------- shared

    private static void checkDimensions(long width, long height) {
        if (width < 1 || height < 1 || width > MAX_SIDE || height > MAX_SIDE || width * height > MAX_PIXELS) {
            throw new InvalidImageException(Reason.DIMENSIONS);
        }
    }

    private static void rejectSuspicious(byte[] c, int from, int to) {
        for (byte[] signature : BINARY_SIGNATURES) {
            if (indexOf(c, from, to, signature, false) >= 0) {
                throw new InvalidImageException(Reason.SUSPICIOUS_CONTENT);
            }
        }
        for (byte[] signature : TEXT_SIGNATURES) {
            if (indexOf(c, from, to, signature, true) >= 0) {
                throw new InvalidImageException(Reason.SUSPICIOUS_CONTENT);
            }
        }
    }

    /** Finds the needle in c[from, to); with {@code ignoreCase} the needle is lower case and ASCII letters fold. */
    private static int indexOf(byte[] c, int from, int to, byte[] needle, boolean ignoreCase) {
        int last = to - needle.length;
        outer:
        for (int i = from; i <= last; i++) {
            for (int j = 0; j < needle.length; j++) {
                int actual = c[i + j];
                if (ignoreCase && actual >= 'A' && actual <= 'Z') {
                    actual += 'a' - 'A';
                }
                if (actual != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        if (content.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (content[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean ascii(byte[] c, int offset, String text) {
        for (int i = 0; i < text.length(); i++) {
            if (c[offset + i] != text.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static long u32be(byte[] c, int o) {
        return ((long) (c[o] & 0xFF) << 24) | ((c[o + 1] & 0xFF) << 16) | ((c[o + 2] & 0xFF) << 8) | (c[o + 3] & 0xFF);
    }

    private static long u32le(byte[] c, int o) {
        return ((long) (c[o + 3] & 0xFF) << 24) | ((c[o + 2] & 0xFF) << 16) | ((c[o + 1] & 0xFF) << 8) | (c[o] & 0xFF);
    }

    private static int u24le(byte[] c, int o) {
        return ((c[o + 2] & 0xFF) << 16) | ((c[o + 1] & 0xFF) << 8) | (c[o] & 0xFF);
    }

    private static int u16be(byte[] c, int o) {
        return ((c[o] & 0xFF) << 8) | (c[o + 1] & 0xFF);
    }

    private static int u16le(byte[] c, int o) {
        return ((c[o + 1] & 0xFF) << 8) | (c[o] & 0xFF);
    }
}
