package ph.quickdish.api.diningtable;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** Business limits and normalization for chairs within one dining table. */
final class ChairRules {

    static final int LABEL_MAX = 40;
    static final int NOTE_MAX = 500;
    static final int MIN_PER_TABLE = 1;
    static final int MAX_PER_TABLE = 20;

    private ChairRules() {
    }

    static String label(String raw) {
        String label = raw == null ? "" : raw.strip();
        if (label.isEmpty() || label.length() > LABEL_MAX || label.chars().anyMatch(Character::isISOControl)) {
            throw TableRules.invalid("Chair label must be 1-%d characters without control characters."
                    .formatted(LABEL_MAX));
        }
        return label;
    }

    static List<String> labels(List<String> rawLabels) {
        if (rawLabels == null || rawLabels.size() < MIN_PER_TABLE || rawLabels.size() > MAX_PER_TABLE) {
            throw TableRules.invalid("A table must have between %d and %d chairs."
                    .formatted(MIN_PER_TABLE, MAX_PER_TABLE));
        }
        List<String> labels = rawLabels.stream().map(ChairRules::label).toList();
        HashSet<String> unique = new HashSet<>();
        if (labels.stream().map(value -> value.toLowerCase(Locale.ROOT)).anyMatch(value -> !unique.add(value))) {
            throw TableRules.invalid("Chair labels must be unique within this table.");
        }
        return labels;
    }

    static String note(String raw) {
        if (raw == null) {
            return null;
        }
        String note = raw.strip();
        if (note.isEmpty()) {
            return null;
        }
        if (note.length() > NOTE_MAX || note.chars().anyMatch(Character::isISOControl)) {
            throw TableRules.invalid("Chair note must be at most %d characters without control characters."
                    .formatted(NOTE_MAX));
        }
        return note;
    }
}
