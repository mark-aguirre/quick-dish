package ph.quickdish.api.diningtable;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.Locale;
import java.util.Map;

/**
 * Renders a QR code as a self-contained SVG. The code uses the highest error-correction level (H), so a printed,
 * scuffed or partly covered table card still scans. The human table label is drawn <em>below</em> the code as text;
 * it is not part of the encoded content.
 *
 * <p>The file is inert by construction: only {@code svg}, {@code title}, {@code rect}, {@code path} and
 * {@code text} elements, no script, style sheet, link, image, font or any external reference. The label is XML
 * escaped and stripped of characters XML cannot carry, so it can never inject markup.
 */
final class QrSvg {

    private static final int QUIET_ZONE_MODULES = 4;
    private static final int LABEL_BAND_MODULES = 7;
    private static final int PIXELS_PER_MODULE = 8;
    private static final double MAX_FONT_MODULES = 3.4;
    private static final double GLYPH_WIDTH_RATIO = 0.62;

    private QrSvg() {
    }

    /**
     * @param content what the QR code encodes (the customer scene URL)
     * @param label   the table label shown under the code
     */
    static String render(String content, String label) {
        BitMatrix matrix = encode(content);
        int size = matrix.getWidth();
        int width = size + 2 * QUIET_ZONE_MODULES;
        int height = width + LABEL_BAND_MODULES - QUIET_ZONE_MODULES;
        String safeLabel = escape(label);
        StringBuilder svg = new StringBuilder(8_192)
                .append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").append(width).append(' ')
                .append(height).append("\" width=\"").append(width * PIXELS_PER_MODULE).append("\" height=\"")
                .append(height * PIXELS_PER_MODULE).append("\" role=\"img\" aria-label=\"QR code for ")
                .append(safeLabel).append("\">")
                .append("<title>QR code for ").append(safeLabel).append("</title>")
                .append("<rect width=\"").append(width).append("\" height=\"").append(height)
                .append("\" fill=\"#ffffff\"/>")
                .append("<path fill=\"#000000\" d=\"");
        for (int y = 0; y < size; y++) {
            int x = 0;
            while (x < size) {
                if (!matrix.get(x, y)) {
                    x++;
                    continue;
                }
                int start = x;
                while (x < size && matrix.get(x, y)) {
                    x++;
                }
                int length = x - start;
                svg.append('M').append(start + QUIET_ZONE_MODULES).append(',').append(y + QUIET_ZONE_MODULES)
                        .append('h').append(length).append("v1h-").append(length).append('z');
            }
        }
        svg.append("\"/>")
                .append("<text x=\"").append(width / 2.0).append("\" y=\"").append(height - 2.2)
                .append("\" text-anchor=\"middle\" font-family=\"sans-serif\" font-weight=\"600\" font-size=\"")
                .append(fontSize(safeLabel, width)).append("\" fill=\"#000000\">").append(safeLabel)
                .append("</text></svg>");
        return svg.toString();
    }

    private static BitMatrix encode(String content) {
        Map<EncodeHintType, Object> hints = Map.of(
                EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H,
                EncodeHintType.CHARACTER_SET, "UTF-8",
                EncodeHintType.MARGIN, 0);
        try {
            return new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints);
        } catch (WriterException e) {
            throw new IllegalStateException("The QR code content is too long to encode", e);
        }
    }

    /** Shrinks the type for long labels so the text always fits inside the width of the image. */
    private static String fontSize(String text, int width) {
        int glyphs = Math.max(1, text.codePointCount(0, text.length()));
        double fitting = (width - 2.0) / (glyphs * GLYPH_WIDTH_RATIO);
        return String.format(Locale.ROOT, "%.2f", Math.min(MAX_FONT_MODULES, fitting));
    }

    /** XML-escapes the label and replaces anything XML 1.0 cannot represent. */
    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        text.codePoints().forEach(cp -> {
            switch (cp) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.appendCodePoint(isXmlChar(cp) ? cp : 0xFFFD);
            }
        });
        return out.toString();
    }

    private static boolean isXmlChar(int cp) {
        return cp == 0x9 || cp == 0xA || cp == 0xD || (cp >= 0x20 && cp <= 0xD7FF)
                || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF);
    }
}
