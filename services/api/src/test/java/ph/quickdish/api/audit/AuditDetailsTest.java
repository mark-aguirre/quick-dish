package ph.quickdish.api.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The allow-list is the whole defence of a free-form JSON column, so this is the test that keeps it one. A key an
 * event did not declare is a programming error and must fail here, at build time, rather than write a row nobody
 * can read; amounts stay integer centavos; and a change is recorded as the names of the fields that moved, never
 * as the values they moved to.
 */
class AuditDetailsTest {

    @Test
    void anEventAcceptsOnlyTheKeysItDeclares() {
        AuditDetails details = AuditDetails.of(AuditEvent.MENU_PRICE_CHANGED)
                .centavos("previousCentavos", 15_000)
                .centavos("newCentavos", 16_500)
                .build();

        assertThat(details.values()).containsOnlyKeys("previousCentavos", "newCentavos");
        assertThat(details.event()).isEqualTo(AuditEvent.MENU_PRICE_CHANGED);
    }

    @Test
    void aKeyTheEventNeverDeclaredIsRefusedAsTheProgrammingErrorItIs() {
        AuditDetails.Builder builder = AuditDetails.of(AuditEvent.MENU_PRICE_CHANGED);

        assertThatThrownBy(() -> builder.text("customerName", "Maria Santos"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MENU_PRICE_CHANGED")
                .hasMessageContaining("customerName");
        assertThatThrownBy(() -> builder.centavos("amountCentavos", 100))
                .as("a key another event declares is still not this event's key")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAmountIsAnIntegerNumberOfCentavosAndNotAFormattedString() {
        AuditDetails details = AuditDetails.of(AuditEvent.CASH_PAYMENT_COLLECTED)
                .centavos("amountCentavos", 34_200)
                .centavos("tenderedCentavos", 50_000)
                .centavos("changeCentavos", 15_800)
                .text("subjectKind", "ORDER")
                .build();

        assertThat(details.values()).containsEntry("amountCentavos", 34_200L)
                .containsEntry("tenderedCentavos", 50_000L)
                .containsEntry("changeCentavos", 15_800L)
                .containsEntry("subjectKind", "ORDER");
        assertThat(details.values().values()).noneMatch(value -> value instanceof Double
                || value instanceof Float || "34200".equals(value));
    }

    @Test
    void anAbsentValueIsRecordedAsNoKeyRatherThanAsNull() {
        AuditDetails details = AuditDetails.of(AuditEvent.CLAIM_EVIDENCE_PURGED)
                .text("claimStatus", null)
                .id("requestId", null)
                .names("trigger", List.of())
                .text("trigger", "RETENTION_JOB")
                .build();

        assertThat(details.values()).containsOnlyKeys("trigger");
    }

    @Test
    void anIdIsCarriedAsTextSoTheRowCanPointAtTheRecordItActedOn() {
        UUID action = UUID.randomUUID();

        AuditDetails details = AuditDetails.of(AuditEvent.ORDER_REFUNDED)
                .id("orderStaffActionId", action)
                .text("reasonCode", "ITEM_UNAVAILABLE")
                .centavos("amountCentavos", 1_000)
                .build();

        assertThat(details.values()).containsEntry("orderStaffActionId", action.toString());
    }

    @Test
    void anActWithNothingToRecordCarriesAnEmptyDocument() {
        assertThat(AuditDetails.NONE.values()).isEmpty();
        assertThat(AuditDetails.NONE.event()).isNull();
    }

    @Test
    void aChangeIsTheNamesOfTheFieldsThatMovedInDeclarationOrder() {
        Dish before = new Dish("Adobo", 15_000, true);
        Dish after = new Dish("Chicken adobo", 16_500, true);

        assertThat(AuditDetails.changedFieldNames(before, after)).containsExactly("name", "priceCentavos");
        assertThat(AuditDetails.changedFieldNames(before, before))
                .as("a write that changed nothing records nothing").isEmpty();
    }

    @Test
    void aChangeIsOnlyEverBetweenTwoViewsOfTheSameKind() {
        assertThatThrownBy(() -> AuditDetails.changedFieldNames(new Dish("Adobo", 1, true), new Other("Adobo")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same kind");
    }

    @Test
    void aNullFieldIsComparedAsAValueAndNotSkipped() {
        assertThat(AuditDetails.changedFieldNames(new Other(null), new Other("Mains"))).containsExactly("label");
        assertThat(AuditDetails.changedFieldNames(new Other(null), new Other(null))).isEmpty();
    }

    private record Dish(String name, long priceCentavos, boolean available) {
    }

    private record Other(String label) {
    }
}
