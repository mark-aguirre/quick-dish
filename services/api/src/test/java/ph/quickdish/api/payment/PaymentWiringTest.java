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
import ph.quickdish.api.payment.PaymentProperties.Fake;
import ph.quickdish.api.payment.PaymentProperties.PayMongo;
import ph.quickdish.api.payment.PaymentProperties.Reservation;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Which {@link PaymentGateway} exists in which run, and the settings that choose it. The fake must be impossible to
 * load in production: it needs the test or local-e2e profile, an explicit opt-in property, and no production profile.
 */
class PaymentWiringTest {

    private static final String FAKE_BASE = "http://localhost:4173/fake-checkout";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(FakePaymentGateway.class, PayMongoGateway.class, FakeRefundLedger.class)
            .withBean(PaymentCredentialService.class, () -> mock(PaymentCredentialService.class))
            .withBean(PaymentProperties.class, () -> new PaymentProperties(PaymentEnvironment.TEST,
                    PayMongo.of("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10)),
                    Reservation.defaults(), Fake.of(FAKE_BASE)));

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
    void theFakeGivesTheSameLocalSessionForTheSameOrderAndADifferentOneForAnother() {
        FakePaymentGateway fake = new FakePaymentGateway(properties(Fake.of(FAKE_BASE)), new FakeRefundLedger());
        UUID order = UUID.randomUUID();

        HostedCheckoutSession first = fake.createHostedCheckout(command(order));
        HostedCheckoutSession again = fake.createHostedCheckout(command(order));
        HostedCheckoutSession other = fake.createHostedCheckout(command(UUID.randomUUID()));

        assertThat(again).isEqualTo(first);
        assertThat(other.providerSessionId()).isNotEqualTo(first.providerSessionId());
        assertThat(first.providerSessionId()).startsWith("cs_fake_");
        assertThat(first.provider()).isEqualTo("FAKE");
        assertThat(first.checkoutUrl()).isEqualTo(FAKE_BASE + "/" + first.providerSessionId());
        assertThat(other.checkoutUrl()).isEqualTo(FAKE_BASE + "/" + other.providerSessionId());
        assertThat(HostedCheckoutSession.isApprovedCheckoutUrl(first.checkoutUrl()))
                .as("a local fake URL is not a PayMongo URL").isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:4173/fake-checkout", "http://localhost:4173/fake-checkout/",
            "http://127.0.0.1:4173", "http://[::1]:4173/pay", "https://localhost/pay",
            "https://checkout.local.example/pay"})
    void theFakeUsesTheConfiguredBaseAndAppendsTheSessionId(String base) {
        HostedCheckoutSession session = new FakePaymentGateway(properties(Fake.of(base)), new FakeRefundLedger())
                .createHostedCheckout(command(UUID.randomUUID()));

        assertThat(session.checkoutUrl()).isEqualTo(base.replaceAll("/+$", "") + "/" + session.providerSessionId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local-e2e"})
    void theFakeRefusesToStartWithoutACheckoutBase(String profile) {
        new ApplicationContextRunner()
                .withUserConfiguration(FakePaymentGateway.class, FakeRefundLedger.class)
                .withBean(PaymentProperties.class, () -> properties(Fake.none()))
                .withPropertyValues("quickdish.payment.gateway=fake")
                .withInitializer(context -> activate(context, profile))
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("quickdish.payment.fake.checkout-base-url is required"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "production", "test,prod", "local-e2e,production"})
    void aFakeBaseDoesNotBringTheFakeBackInProductionAndNoGatewayMeansNoStartup(String profiles) {
        runner.withPropertyValues("quickdish.payment.gateway=fake")
                .withInitializer(context -> activate(context, profiles))
                .run(context -> {
                    assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
                    assertThat(context).doesNotHaveBean(PayMongoGateway.class);
                    assertThat(context).doesNotHaveBean(PaymentGateway.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:4173/p", "HTTP://LOCALHOST:4173", "http://127.0.0.1", "http://[::1]:1/x",
            "https://pay.example.com/checkout", "https://10.0.0.5:8443/x"})
    void aFakeCheckoutBaseMustBeHttpsOrHttpOnLoopback(String base) {
        assertThat(Fake.of(base).checkoutBaseUrl()).isNotNull().doesNotEndWith("/");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.com/pay", "http://10.0.0.5/pay", "http://localhost.evil.example/pay",
            "http://127.0.0.1.evil.example", "ftp://localhost/pay", "javascript:alert(1)", "localhost:4173",
            "//localhost/pay", "https://user:pass@pay.example.com", "http://user@localhost:4173",
            "http://localhost:4173/pay?x=1", "http://localhost:4173/pay#f", "https://", "http://localhost/ pay",
            "http://localhost/p\u00e4y"})
    void anUnsafeFakeCheckoutBaseStopsTheStartupWithoutEchoingTheValue(String base) {
        assertThatThrownBy(() -> Fake.of(base)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.payment.fake.checkout-base-url")
                .message().doesNotContain("pass").doesNotContain(base);
    }

    @Test
    void anAbsentFakeCheckoutBaseIsAllowedUntilTheFakeGatewayIsAskedFor() {
        assertThat(Fake.of(null).checkoutBaseUrl()).isNull();
        assertThat(Fake.of("  ").checkoutBaseUrl()).isNull();
        assertThat(properties(Fake.none()).fake().checkoutBaseUrl()).isNull();
    }

    @Test
    void theFakeCannotMakeARealPayMongoSessionAcceptALocalOrOtherUrl() {
        String local = FAKE_BASE + "/cs_AbCdEf1234567890";

        assertThat(new HostedCheckoutSession("cs_AbCdEf1234567890", local, null, "FAKE").checkoutUrl()).isEqualTo(local);
        assertThatThrownBy(() -> new HostedCheckoutSession("cs_AbCdEf1234567890", local, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostedCheckoutSession("cs_AbCdEf1234567890", local, null, "PAYMONGO"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostedCheckoutSession("cs_AbCdEf1234567890", local, null, "OTHER"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostedCheckoutSession("cs_AbCdEf1234567890", local, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.com/cs_AbCdEf1234567890", "http://localhost.evil.example/x",
            "http://user@localhost/x", "javascript:alert(1)", "//localhost/x", "http://localhost/ x", "ftp://localhost/x"})
    void aFakeSessionStillRefusesNonLoopbackHttpAndOtherSchemes(String url) {
        assertThatThrownBy(() -> new HostedCheckoutSession("cs_AbCdEf1234567890", url, null, "FAKE"))
                .isInstanceOf(IllegalArgumentException.class).message().doesNotContain(url);
    }

    // ------------------------------------------------------------------------------------------ settings

    @Test
    void theEnvironmentIsRequiredSoADeploymentCannotRunInTheWrongModeByOmission() {
        assertThatThrownBy(() -> new PaymentProperties(null, PayMongo.of("https://api.paymongo.com",
                Duration.ofSeconds(3), Duration.ofSeconds(10)), Reservation.defaults(), Fake.none()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("quickdish.payment.environment");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.paymongo.com", "https://api.paymongo.com/", "http://localhost:8089",
            "http://127.0.0.1:8089", "http://[::1]:8089"})
    void theProviderOriginMustBeHttpsOrLoopback(String base) {
        assertThat(PayMongo.of(base, Duration.ofSeconds(3), Duration.ofSeconds(10)).baseUrl())
                .doesNotEndWith("/").startsWith(base.substring(0, 9));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "api.paymongo.com", "http://api.paymongo.com", "ftp://api.paymongo.com",
            "https://user:pass@api.paymongo.com", "https://api.paymongo.com/v1", "https://api.paymongo.com?x=1",
            "https://api.paymongo.com#f", "https://", "https://bad host", "javascript:alert(1)"})
    void anUnsafeProviderOriginStopsTheStartupWithoutEchoingTheValue(String base) {
        assertThatThrownBy(() -> PayMongo.of(base, Duration.ofSeconds(3), Duration.ofSeconds(10)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("quickdish.payment.paymongo.base-url")
                .message().doesNotContain("pass");
    }

    @Test
    void theReservationMustOutlastTheProviderCall() {
        PayMongo slow = PayMongo.of("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10));

        assertThatThrownBy(() -> new PaymentProperties(PaymentEnvironment.TEST, slow,
                new Reservation(Duration.ofSeconds(13), Duration.ofMillis(100), Duration.ofSeconds(5)), Fake.none()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("lease");
        assertThat(new PaymentProperties(PaymentEnvironment.TEST, slow,
                new Reservation(Duration.ofSeconds(14), Duration.ofMillis(100), Duration.ofSeconds(5)), Fake.none())
                .reservation().lease()).isEqualTo(Duration.ofSeconds(14));
    }

    @Test
    void timeoutsAndReservationDurationsMustBePositive() {
        assertThatThrownBy(() -> PayMongo.of("https://api.paymongo.com", Duration.ZERO, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PayMongo.of("https://api.paymongo.com", Duration.ofSeconds(1), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reservation(Duration.ZERO, Duration.ofMillis(10), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Reservation.defaults().lease()).isGreaterThan(
                PayMongo.of("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10))
                        .connectTimeout().plus(Duration.ofSeconds(10)));
    }

    private static PaymentProperties properties(Fake fake) {
        return new PaymentProperties(PaymentEnvironment.TEST,
                PayMongo.of("https://api.paymongo.com", Duration.ofSeconds(3), Duration.ofSeconds(10)),
                Reservation.defaults(), fake);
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
