package ph.quickdish.api.printing;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * The roll width a pairing was made on, which decides the character width of the byte stream built for it.
 *
 * <p>The wire and the column both spell it {@code 58MM} and {@code 80MM}, which is not a Java identifier, so the
 * constant carries the spelling rather than being named it. {@link PrinterPaperConverter} writes the same string
 * to the column the migration's {@code check} constraint names.
 */
public enum PrinterPaper {
    MM58("58MM", 32),
    MM80("80MM", 48);

    private final String wire;
    private final int characters;

    PrinterPaper(String wire, int characters) {
        this.wire = wire;
        this.characters = characters;
    }

    /** The spelling the contract, the column and the browser all use. */
    @JsonValue
    public String wire() {
        return wire;
    }

    /** How many characters one line of this roll holds in the printer's default font. */
    public int characters() {
        return characters;
    }

    /** The paper this spelling names. */
    @JsonCreator
    public static PrinterPaper of(String value) {
        for (PrinterPaper paper : values()) {
            if (paper.wire.equalsIgnoreCase(value)) {
                return paper;
            }
        }
        throw new IllegalArgumentException("Unknown printer paper");
    }
}
