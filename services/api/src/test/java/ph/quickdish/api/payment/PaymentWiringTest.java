package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.CreateHostedCheckoutCommand.Line;
import ph.quickdish.api.payment.PaymentProperties.PayMongo;
import ph.quickdish.api.payment.PaymentProperties.Reservation;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Which {@link PaymentGateway} exists in which run, and the settings that choose it. The fake must be impossible to
 * load in production: it needs the test or local-e2e profile, an explicit opt-in property, and no production profile.
 */
class PaymentWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(FakePaymentGateway.class, PayMongoGateway.class)
            .withBean(PaymentCredentialService.class, () -> mock(PaymentCredentialService.class))
            .withBean(PaymentProperties.class, () -> new PaymentProperties(PaymentEnvironment.TEST,
                    new PayMongo("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10)),
                    Reservation.defaults()));

    @Test
    void productionRunsTheRealGatewayByDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(PayMongoGateway.class);
            assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "test", "local-e2e", "prod", "production", "test,prod", "local-e2e,production",
            "local"})
    void theFakeNeverLoadsWithoutTheOptInPropertyWhateverTheProfile(String profiles) {
        runner.withInitializer(context -> activate(context, profiles)).run(context -> {
            assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
            assertThat(context).hasSingleBean(PayMongoGateway.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prod", "production", "local", "staging", "default"})
    void theFakeDoesNotLoadOutsideTheTestAndLocalE2eProfilesEvenWhenAskedFor(String profiles) {
        runner.withPropertyValues("quickdish.payment.gateway=fake")
                .withInitializer(context -> activate(context, profiles))
                .run(context -> {
                    assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
                    assertThat(context).doesNotHaveBean(PayMongoGateway.class);
                    assertThat(context).doesNotHaveBean(PaymentGateway.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"test,prod", "local-e2e,prod", "test,production", "local-e2e,production"})
    void aProductionProfileAlwaysWinsOverTheTestProfiles(String profiles) {
        runner.withPropertyValues("quickdish.payment.gateway=fake")
                .withInitializer(context -> activate(context, profiles))
                .run(context -> assertThat(context).doesNotHaveBean(FakePaymentGateway.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local-e2e"})
    void theFakeLoadsInsteadOfThePayMongoGatewayWhenAskedForUnderATestProfile(String profile) {
        runner.withPropertyValues("quickdish.payment.gateway=fake")
                .withInitializer(context -> activate(context, profile))
                .run(context -> {
                    assertThat(context).hasSingleBean(FakePaymentGateway.class);
                    assertThat(context).doesNotHaveBean(PayMongoGateway.class);
                    assertThat(context.getBean(PaymentGateway.class).provider()).isEqualTo("FAKE");
                });
    }

    @Test
    void theFakeGivesTheSameValidatedSessionForTheSameOrderAndADifferentOneForAnother() {
        FakePaymentGateway fake = new FakePaymentGateway();
        UUID order = UUID.randomUUID();

        HostedCheckoutSession first = fake.createHostedCheckout(command(order));
        HostedCheckoutSession again = fake.createHostedCheckout(command(order));
        HostedCheckoutSession other = fake.createHostedCheckout(command(UUID.randomUUID()));

        assertThat(again).isEqualTo(first);
        assertThat(other.providerSessionId()).isNotEqualTo(first.providerSessionId());
        assertThat(first.providerSessionId()).startsWith("cs_fake_");
        assertThat(HostedCheckoutSession.isApprovedCheckoutUrl(first.checkoutUrl())).isTrue();
    }

    // ------------------------------------------------------------------------------------------ settings

    @Test
    void theEnvironmentIsRequiredSoADeploymentCannotRunInTheWrongModeByOmission() {
        assertThatThrownBy(() -> new PaymentProperties(null, new PayMongo("https://api.paymongo.com",
                Duration.ofSeconds(3), Duration.ofSeconds(10)), Reservation.defaults()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("quickdish.payment.environment");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.paymongo.com", "https://api.paymongo.com/", "http://localhost:8089",
            "http://127.0.0.1:8089", "http://[::1]:8089"})
    void theProviderOriginMustBeHttpsOrLoopback(String base) {
        assertThat(new PayMongo(base, Duration.ofSeconds(3), Duration.ofSeconds(10)).baseUrl())
                .doesNotEndWith("/").startsWith(base.substring(0, 9));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "api.paymongo.com", "http://api.paymongo.com", "ftp://api.paymongo.com",
            "https://user:pass@api.paymongo.com", "https://api.paymongo.com/v1", "https://api.paymongo.com?x=1",
            "https://api.paymongo.com#f", "https://", "https://bad host", "javascript:alert(1)"})
    void anUnsafeProviderOriginStopsTheStartupWithoutEchoingTheValue(String base) {
        assertThatThrownBy(() -> new PayMongo(base, Duration.ofSeconds(3), Duration.ofSeconds(10)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("quickdish.payment.paymongo.base-url")
                .message().doesNotContain("pass");
    }

    @Test
    void theReservationMustOutlastTheProviderCall() {
        PayMongo slow = new PayMongo("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10));

        assertThatThrownBy(() -> new PaymentProperties(PaymentEnvironment.TEST, slow,
                new Reservation(Duration.ofSeconds(13), Duration.ofMillis(100), Duration.ofSeconds(5))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("lease");
        assertThat(new PaymentProperties(PaymentEnvironment.TEST, slow,
                new Reservation(Duration.ofSeconds(14), Duration.ofMillis(100), Duration.ofSeconds(5)))
                .reservation().lease()).isEqualTo(Duration.ofSeconds(14));
    }

    @Test
    void timeoutsAndReservationDurationsMustBePositive() {
        assertThatThrownBy(() -> new PayMongo("https://api.paymongo.com", Duration.ZERO, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PayMongo("https://api.paymongo.com", Duration.ofSeconds(1), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reservation(Duration.ZERO, Duration.ofMillis(10), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Reservation.defaults().lease()).isGreaterThan(
                new PayMongo("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10))
                        .connectTimeout().plus(Duration.ofSeconds(10)));
    }

    private static CreateHostedCheckoutCommand command(UUID orderId) {
        return new CreateHostedCheckoutCommand(new TenantId(UUID.randomUUID()), PaymentEnvironment.TEST, orderId,
                UUID.randomUUID(), "20260323-0001", 100, java.util.List.of(new Line("Tea", null, 100, 1)),
                "https://order.quickdish.test/s", "https://order.quickdish.test/c");
    }

    private static void activate(org.springframework.context.ConfigurableApplicationContext context, String profiles) {
        if (!profiles.isEmpty()) {
            context.getEnvironment().setActiveProfiles(profiles.split(","));
        }
    }
}
