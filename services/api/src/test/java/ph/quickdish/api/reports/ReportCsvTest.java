package ph.quickdish.api.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a CSV cell may look like: never a formula, always quoted when it has to be, always two decimal places. */
class ReportCsvTest {

    @ParameterizedTest
    @ValueSource(strings = {"=cmd|'/c calc'!A1", "+1+1", "-2+3", "@SUM(A1)", "\tlead", "\rlead"})
    void aCellThatASpreadsheetWouldReadAsAFormulaIsNeutralised(String dangerous) {
        String cell = ReportCsv.cell(dangerous);

        assertThat(cell.replace("\"", "")).startsWith("'");
    }

    @Test
    void anOrdinaryCellIsLeftAlone() {
        assertThat(ReportCsv.cell("Chicken adobo")).isEqualTo("Chicken adobo");
        assertThat(ReportCsv.cell("")).isEmpty();
        assertThat(ReportCsv.cell("Table 7 / Chair 01")).isEqualTo("Table 7 / Chair 01");
    }

    @Test
    void aCellWithASeparatorOrAQuoteIsQuotedAndItsQuotesAreDoubled() {
        assertThat(ReportCsv.cell("Adobo, rice")).isEqualTo("\"Adobo, rice\"");
        assertThat(ReportCsv.cell("12\" pizza")).isEqualTo("\"12\"\" pizza\"");
        assertThat(ReportCsv.cell("two\nlines")).isEqualTo("\"two\nlines\"");
    }

    @Test
    void neutralisingHappensBeforeQuotingSoTheFormulaMarkIsInsideTheQuotes() {
        assertThat(ReportCsv.cell("=A1,B2")).isEqualTo("\"'=A1,B2\"");
    }

    @Test
    void amountsAreDecimalPesosWithTwoPlaces() {
        assertThat(ReportCsv.amount(0)).isEqualTo("0.00");
        assertThat(ReportCsv.amount(5)).isEqualTo("0.05");
        assertThat(ReportCsv.amount(123456)).isEqualTo("1234.56");
        assertThat(ReportCsv.amount(-250)).isEqualTo("-2.50");
        assertThat(ReportCsv.percent(10_000)).isEqualTo("100.00");
        assertThat(ReportCsv.percent(733)).isEqualTo("7.33");
    }

    @Test
    void aFileLeadsWithTheByteOrderMarkAndEndsEveryLineWithCrLf() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ReportCsv csv = new ReportCsv(out);
        csv.row("Date", "Net sales");
        csv.row("2026-01-01", ReportCsv.amount(123400));
        csv.row(null, 7);
        csv.finish();

        byte[] bytes = out.toByteArray();
        assertThat(new byte[] {bytes[0], bytes[1], bytes[2]}).containsExactly((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        assertThat(new String(bytes, StandardCharsets.UTF_8))
                .isEqualTo("\uFEFFDate,Net sales\r\n2026-01-01,1234.00\r\n,7\r\n");
    }
}
