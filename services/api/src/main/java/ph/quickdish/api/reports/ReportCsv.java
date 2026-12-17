package ph.quickdish.api.reports;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

/**
 * Writes one CSV file straight to the response.
 *
 * <p>Three rules, each for a reason a restaurant would otherwise hit:
 * <ul>
 *   <li>A <strong>byte-order mark</strong> leads the file. Excel opens a BOM-less UTF-8 file in the system code
 *       page, which mangles the peso sign and every accented item name. The BOM is the one byte that fixes it.</li>
 *   <li>A cell whose first character is {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage return is
 *       prefixed with an apostrophe, so a product named {@code =cmd|...} is text rather than a formula in Excel and
 *       LibreOffice. Quoting alone does not prevent it; the prefix does.</li>
 *   <li>Then RFC 4180 quoting: a cell containing a quote, a comma, CR or LF is wrapped in quotes with its own
 *       quotes doubled. Lines end CRLF, which every spreadsheet reads and most text tools tolerate.</li>
 * </ul>
 *
 * <p>Amounts become decimal pesos with two places here and nowhere else. Everything upstream of this class is whole
 * centavos, which is the service's one money representation.
 */
final class ReportCsv {

    private static final String LINE_END = "\r\n";
    private static final char BOM = '\uFEFF';

    private final CsvSink sink;

    private Writer writer;

    /**
     * Wraps a sink without touching it. The stream is opened, and with it the response headers committed, on the
     * first row written — so constructing one of these commits nothing, and the row-count check cannot be
     * ordered after the headers by accident rather than by convention.
     */
    ReportCsv(CsvSink sink) {
        this.sink = sink;
    }

    ReportCsv(OutputStream out) {
        this(() -> out);
    }

    /** The writer, opening the sink and leading the file with its byte-order mark on first use. */
    private Writer writer() {
        if (writer == null) {
            Writer opened = new OutputStreamWriter(sink.open(), StandardCharsets.UTF_8);
            writer = opened;
            writeTo(opened, String.valueOf(BOM));
        }
        return writer;
    }

    /** One row, each value escaped. A null value is written as an empty cell, never as the text "null". */
    void row(Object... values) {
        StringBuilder line = new StringBuilder();
        for (int index = 0; index < values.length; index++) {
            if (index > 0) {
                line.append(',');
            }
            line.append(cell(values[index] == null ? "" : values[index].toString()));
        }
        write(line.append(LINE_END).toString());
    }

    void finish() {
        if (writer == null) {
            return;
        }
        try {
            writer.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void write(String text) {
        writeTo(writer(), text);
    }

    private static void writeTo(Writer target, String text) {
        try {
            target.write(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Pesos with two decimal places, from whole centavos. Negative amounts keep their sign. */
    static String amount(long centavos) {
        return BigDecimal.valueOf(centavos, 2).toPlainString();
    }

    /** A percentage with two decimal places, from basis points. */
    static String percent(int basisPoints) {
        return BigDecimal.valueOf(basisPoints, 2).toPlainString();
    }

    /** One escaped cell: formula-neutralised first, then quoted if it needs it. */
    static String cell(String value) {
        String neutral = startsDangerously(value) ? "'" + value : value;
        if (neutral.indexOf('"') < 0 && neutral.indexOf(',') < 0 && neutral.indexOf('\r') < 0
                && neutral.indexOf('\n') < 0) {
            return neutral;
        }
        return '"' + neutral.replace("\"", "\"\"") + '"';
    }

    private static boolean startsDangerously(String value) {
        if (value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }
}
