package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Which of PayMongo's four reason values each of this product's seven reason codes is sent as, and the fact that
 * the staff member's own note is not one of the things the gateway command can carry.
 */
class RefundReasonMappingTest {

    @ParameterizedTest
    @EnumSource(OrderActionReason.class)
    void everyReasonCodeMapsToOneOfTheProvidersFourValues(OrderActionReason reason) {
        String value = RefundFixtures.policy().providerReason(reason);

        assertThat(value).isNotNull();
        assertThat(RefundProperties.PROVIDER_REASONS).contains(value);
    }

    @Test
    void theDefaultMappingIsTheOneTheDesignStates() {
        RefundPolicy policy = RefundFixtures.policy();

        assertThat(policy.providerReason(OrderActionReason.CUSTOMER_CANCELLED)).isEqualTo("requested_by_customer");
        assertThat(policy.providerReason(OrderActionReason.DUPLICATE_ORDER)).isEqualTo("duplicate");
        assertThat(policy.providerReason(OrderActionReason.ITEM_UNAVAILABLE)).isEqualTo("others");
        assertThat(policy.providerReason(OrderActionReason.WRONG_ORDER)).isEqualTo("others");
        assertThat(policy.providerReason(OrderActionReason.KITCHEN_ERROR)).isEqualTo("others");
        assertThat(policy.providerReason(OrderActionReason.PRICE_DISPUTE)).isEqualTo("others");
        assertThat(policy.providerReason(OrderActionReason.OTHER)).isEqualTo("others");
    }

    @Test
    void theOthersOnlyFallbackMappingIsAlsoComplete() {
        // §11 step 2: if the provider refuses requested_by_customer, every code is configured as others instead.
        RefundProperties properties = RefundFixtures.withProviderReasons(Map.of(
                OrderActionReason.CUSTOMER_CANCELLED, "others",
                OrderActionReason.DUPLICATE_ORDER, "others"));
        RefundPolicy policy = RefundFixtures.policy(properties);

        for (OrderActionReason reason : OrderActionReason.values()) {
            assertThat(policy.providerReason(reason)).as("%s", reason).isEqualTo("others");
        }
    }

    @Test
    void aConfiguredValueOutsideTheProvidersFourStopsTheBoot() {
        assertThatThrownBy(() -> RefundFixtures.withProviderReasons(
                Map.of(OrderActionReason.OTHER, "because_we_felt_like_it")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.refund.provider-reasons.OTHER");
    }

    @Test
    void theProvidersFourValuesAreTheOnesTheDatabaseAllows() {
        assertThat(RefundProperties.PROVIDER_REASONS)
                .containsExactlyInAnyOrder("duplicate", "fraudulent", "requested_by_customer", "others");
    }

    @Test
    void theStaffNoteIsNotAFieldOfTheGatewayCommandAndIsNotInItsStringForm() {
        UUID refundId = UUID.randomUUID();
        CreateRefundCommand command = new CreateRefundCommand(new TenantId(UUID.randomUUID()),
                PaymentEnvironment.TEST, refundId, "pay_AbCdEf1234567890", "card", 14_286,
                "requested_by_customer", "20260323-0007");

        assertThat(CreateRefundCommand.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName)
                .doesNotContain("note", "staffNote", "reasonCode");
        assertThat(command.toString())
                .contains(refundId.toString())
                .doesNotContain("pay_AbCdEf1234567890")
                .doesNotContain("requested_by_customer")
                .doesNotContain("20260323-0007");
        assertThat(command.idempotencyKey()).isEqualTo("quickdish:refund:" + refundId);
    }

    @Test
    void aGatewayCommandBelowTheProvidersMinimumCannotBeBuiltAtAll() {
        assertThatThrownBy(() -> new CreateRefundCommand(new TenantId(UUID.randomUUID()), PaymentEnvironment.TEST,
                UUID.randomUUID(), "pay_AbCdEf1234567890", "card", 99, "others", "20260323-0007"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
