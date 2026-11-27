package ph.quickdish.api.diningtable;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.ResultMetadataType;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class QrSvgTest {

    private static final String URL = "https://order.quickdish.test/t/AbCdEfGhIjKlMnOpQrStUvWxYz012345";
    private static final Pattern VIEW_BOX = Pattern.compile("viewBox=\"0 0 (\\d+) (\\d+)\"");
    private static final Pattern RUN = Pattern.compile("M(\\d+),(\\d+)h(\\d+)v1h-\\d+z");
    private static final int SCALE = 6;

    /** Rasterizes the generated SVG (modules only, no text) and decodes it with an independent QR reader. */
    private static Result decode(String svg) throws NotFoundException, com.google.zxing.FormatException,
            com.google.zxing.ChecksumException {
        Matcher box = VIEW_BOX.matcher(svg);
        assertThat(box.find()).as("viewBox").isTrue();
        int width = Integer.parseInt(box.group(1));
        int height = Integer.parseInt(box.group(2));
        int sizePx = width * SCALE;
        int[] pixels = new int[sizePx * (height * SCALE)];
        Arrays.fill(pixels, 0xFFFFFFFF);
        Matcher run = RUN.matcher(svg);
        while (run.find()) {
            int x = Integer.parseInt(run.group(1));
            int y = Integer.parseInt(run.group(2));
            int length = Integer.parseInt(run.group(3));
            for (int py = y * SCALE; py < (y + 1) * SCALE; py++) {
                for (int px = x * SCALE; px < (x + length) * SCALE; px++) {
                    pixels[py * sizePx + px] = 0xFF000000;
                }
            }
        }
        BinaryBitmap bitmap = new BinaryBitmap(new GlobalHistogramBinarizer(
                new RGBLuminanceSource(sizePx, height * SCALE, pixels)));
        return new QRCodeReader().decode(bitmap, Map.of(DecodeHintType.PURE_BARCODE, Boolean.TRUE));
    }

    @Test
    void theEncodedPayloadIsExactlyTheUrlAtHighErrorCorrection() throws Exception {
        Result result = decode(QrSvg.render(URL, "Table 7"));

        assertThat(result.getText()).isEqualTo(URL);
        assertThat(result.getResultMetadata().get(ResultMetadataType.ERROR_CORRECTION_LEVEL)).isEqualTo("H");
    }

    @Test
    void theHumanLabelIsDrawnOutsideTheEncodedContent() throws Exception {
        String svg = QrSvg.render(URL, "Table 7");

        assertThat(svg).contains(">Table 7</text>");
        assertThat(decode(svg).getText()).doesNotContain("Table 7");
    }

    @Test
    void printsReadableTableAndChairLabelsWithoutChangingThePayload() throws Exception {
        String svg = QrSvg.render(URL, "Table 01", "Chair 03");

        assertThat(svg).contains(">Table 01</text>").contains(">Chair 03</text>");
        assertThat(decode(svg).getText()).isEqualTo(URL);
    }

    @Test
    void escapesTheLabelSoItCanNeverInjectMarkup() {
        String svg = QrSvg.render(URL, "<script>alert(1)</script>&\"'");

        assertThat(svg).doesNotContain("<script").doesNotContain("alert(1)</script>");
        assertThat(svg).contains("&lt;script&gt;alert(1)&lt;/script&gt;&amp;&quot;&apos;");
    }

    @Test
    void containsNoActiveContentOrExternalReferences() {
        String svg = QrSvg.render(URL, "Table 7");

        assertThat(svg.replace("xmlns=\"http://www.w3.org/2000/svg\"", "").toLowerCase()).doesNotContain("<script", "<foreignobject", "<image", "<use", "<a ", "href",
                "xlink", "onload", "onclick", "javascript:", "http://", "https://", "<!doctype", "<!entity", "@import",
                "url(");
        // The one allowed URL-like text is the SVG namespace itself.
        assertThat(svg).startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\"");
    }

    @Test
    void theSvgIsWellFormedXml() throws Exception {
        String svg = QrSvg.render(URL, "Patio & Bar \"A\"");

        var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder()
                .parse(new java.io.ByteArrayInputStream(svg.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(document.getDocumentElement().getTagName()).isEqualTo("svg");
    }

    @Test
    void keepsAFourModuleQuietZoneAroundTheCode() {
        String svg = QrSvg.render(URL, "Table 7");

        Matcher run = RUN.matcher(svg);
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        while (run.find()) {
            minX = Math.min(minX, Integer.parseInt(run.group(1)));
            minY = Math.min(minY, Integer.parseInt(run.group(2)));
        }
        assertThat(minX).isGreaterThanOrEqualTo(4);
        assertThat(minY).isGreaterThanOrEqualTo(4);
    }
}
