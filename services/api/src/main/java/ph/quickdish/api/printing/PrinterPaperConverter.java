package ph.quickdish.api.printing;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Stores a paper width as the column spells it. {@code @Enumerated(STRING)} would write the constant's Java name,
 * which {@code register_printers_paper_valid} refuses, so the wire spelling is written instead.
 */
@Converter
class PrinterPaperConverter implements AttributeConverter<PrinterPaper, String> {

    @Override
    public String convertToDatabaseColumn(PrinterPaper paper) {
        return paper == null ? null : paper.wire();
    }

    @Override
    public PrinterPaper convertToEntityAttribute(String column) {
        return column == null ? null : PrinterPaper.of(column);
    }
}
