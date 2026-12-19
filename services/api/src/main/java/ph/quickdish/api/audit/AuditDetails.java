package ph.quickdish.api.audit;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The few facts an act turned on, as a small flat document. Menu, settings and shift events each need two to six
 * specific facts, so separate columns would be forty nullable ones; a free-form column, on the other hand, is how
 * the thing {@code statutory_claims} encrypts ends up on a screen a manager can read. The allow-list is what keeps
 * it a document of facts and not a store of personal data.
 *
 * <p>Three rules, all enforced here:
 * <ul>
 *   <li>a key must be declared by the event ({@link AuditEvent#detailKeys()}); anything else is a programming
 *       error and fails loudly, before release, rather than writing a row nobody can read;</li>
 *   <li>amounts are integer centavos, never a decimal and never a formatted string;</li>
 *   <li>no diner name, ID reference, token, password, credential or provider secret, ever. Nothing here will put
 *       a value under a key that holds one, so the rule lives in review and in the key list above.</li>
 * </ul>
 */
public final class AuditDetails {

    /** An act whose only facts are its subject and its actor. */
    public static final AuditDetails NONE = new AuditDetails(null, Map.of());

    private final AuditEvent event;
    private final Map<String, Object> values;

    private AuditDetails(AuditEvent event, Map<String, Object> values) {
        this.event = event;
        this.values = values;
    }

    /** Starts a document for one event. Only that event's declared keys may be put into it. */
    public static Builder of(AuditEvent event) {
        return new Builder(Objects.requireNonNull(event, "event"));
    }

    /**
     * Which fields of a read model a write actually changed, by name, in declaration order.
     *
     * <p>Names, never values: an edit to a dish's description is recorded as "description changed", because the
     * trail answers who changed what and when, and copying the menu into it would make it a second copy of the menu
     * with none of the menu's constraints. It also answers the question every emit point asks first — did anything
     * change at all — so a write that changes nothing records nothing.
     *
     * @param before the view as it was read before the change, {@code after} the view the write produced; both must
     *        be the same record type
     */
    public static List<String> changedFieldNames(Record before, Record after) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        if (!before.getClass().equals(after.getClass())) {
            throw new IllegalArgumentException("A change is between two views of the same kind");
        }
        List<String> changed = new ArrayList<>();
        for (RecordComponent component : before.getClass().getRecordComponents()) {
            try {
                Object left = component.getAccessor().invoke(before);
                Object right = component.getAccessor().invoke(after);
                if (!Objects.equals(left, right)) {
                    changed.add(component.getName());
                }
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new IllegalStateException("A record accessor is not readable: " + component.getName(), e);
            }
        }
        return List.copyOf(changed);
    }

    Map<String, Object> values() {
        return values;
    }

    /** The event this document was built for, or null for {@link #NONE}. */
    AuditEvent event() {
        return event;
    }

    /** Collects the declared facts of one event, refusing anything the event did not declare. */
    public static final class Builder {

        private final AuditEvent event;
        private final Map<String, Object> values = new LinkedHashMap<>();

        private Builder(AuditEvent event) {
            this.event = event;
        }

        /** An amount, in integer PHP centavos. */
        public Builder centavos(String key, long centavos) {
            return put(key, centavos);
        }

        public Builder number(String key, long value) {
            return put(key, value);
        }

        public Builder text(String key, String value) {
            return value == null ? this : put(key, value);
        }

        public Builder flag(String key, boolean value) {
            return put(key, value);
        }

        /** A list of names: the fields that changed, the sections that changed, a role set. Never values. */
        public Builder names(String key, Collection<String> names) {
            return names == null || names.isEmpty() ? this : put(key, List.copyOf(names));
        }

        /** An id of this restaurant's own rows, so the row can point at the trail that holds the detail. */
        public Builder id(String key, Object id) {
            return id == null ? this : put(key, id.toString());
        }

        public AuditDetails build() {
            return new AuditDetails(event, Map.copyOf(values));
        }

        private Builder put(String key, Object value) {
            if (!event.detailKeys().contains(key)) {
                throw new IllegalArgumentException(
                        event.name() + " does not declare the audit detail key '" + key + "'");
            }
            values.put(key, value);
            return this;
        }
    }
}
