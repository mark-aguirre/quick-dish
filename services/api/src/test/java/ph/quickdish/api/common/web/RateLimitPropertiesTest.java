package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import ph.quickdish.api.common.web.RateLimitProperties.Rule;

class RateLimitPropertiesTest {

    private static final Duration MINUTE = Duration.ofMinutes(1);

    /** Binds the properties the way the application context does, so @DefaultValue and nesting are exercised. */
    private static RateLimitProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
                .bindOrCreate("quickdish.rate-limit", RateLimitProperties.class);
    }

    private static RateLimitProperties with(Rule rule) {
        return new RateLimitProperties(true, 10_000, rule, rule, rule, rule, rule);
    }

    @Test
    void anEmptyConfigurationYieldsTheDocumentedDefaults() {
        RateLimitProperties properties = bind(Map.of());

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.maxKeysPerCategory()).isEqualTo(10_000);
        assertThat(properties.publicRead()).isEqualTo(new Rule(600, MINUTE));
        assertThat(properties.publicWrite()).isEqualTo(new Rule(300, MINUTE));
        assertThat(properties.auth()).isEqualTo(new Rule(20, MINUTE));
        assertThat(properties.staff()).isEqualTo(new Rule(300, MINUTE));
        assertThat(properties.other()).isEqualTo(new Rule(60, MINUTE));
    }

    @Test
    void anOverriddenCategoryIsBoundAndTheOthersKeepTheirOwnDefaults() {
        RateLimitProperties properties = bind(Map.of(
                "quickdish.rate-limit.enabled", "false",
                "quickdish.rate-limit.max-keys-per-category", "500",
                "quickdish.rate-limit.auth.limit", "2"));

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.maxKeysPerCategory()).isEqualTo(500);
        assertThat(properties.auth()).as("an override reaches the rule, not just the context")
                .isEqualTo(new Rule(2, MINUTE));
        assertThat(properties.publicRead()).isEqualTo(new Rule(600, MINUTE));
        assertThat(properties.staff()).isEqualTo(new Rule(300, MINUTE));
    }

    @Test
    void aCategoryBlockThatNamesOnlyTheWindowKeepsThatCategorysOwnLimit() {
        // Naming any key in a block makes the binder construct the rule, so an unnamed limit must not fall back to
        // a shared default: that would silently tighten public-read from 600 to it while the boot still succeeded.
        RateLimitProperties properties = bind(Map.of("quickdish.rate-limit.public-read.window", "30s"));

        assertThat(properties.publicRead()).isEqualTo(new Rule(600, Duration.ofSeconds(30)));
        assertThat(properties.publicWrite()).as("an untouched category keeps its own default")
                .isEqualTo(new Rule(300, MINUTE));
    }

    @Test
    void aCategoryBlockThatNamesOnlyTheLimitKeepsTheMinuteWindow() {
        RateLimitProperties properties = bind(Map.of("quickdish.rate-limit.staff.limit", "120"));

        assertThat(properties.staff()).isEqualTo(new Rule(120, MINUTE));
    }

    @Test
    void aMissingCategoryBlockFallsBackToThatCategorysOwnDefault() {
        RateLimitProperties properties = new RateLimitProperties(true, 10_000, null, null, null, null, null);

        assertThat(properties.publicRead().limit()).isEqualTo(600);
        assertThat(properties.publicWrite().limit()).isEqualTo(300);
        assertThat(properties.auth().limit()).isEqualTo(20);
        assertThat(properties.staff().limit()).isEqualTo(300);
        assertThat(properties.other().limit()).isEqualTo(60);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 1_000_001})
    void rejectsALimitOutsideTheAllowedRangeNamingTheCategoryProperty(int limit) {
        assertThatThrownBy(() -> with(new Rule(limit, MINUTE)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("quickdish.rate-limit.public-read.limit must be 1-1000000");
    }

    @Test
    void rejectsAWindowShorterThanASecondOrLongerThanAnHour() {
        for (Duration window : new Duration[] {Duration.ofMillis(999), Duration.ZERO, Duration.ofSeconds(-1),
                Duration.ofHours(1).plusSeconds(1), Duration.ofDays(1)}) {
            assertThatThrownBy(() -> with(new Rule(60, window)))
                    .as("window %s", window)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("quickdish.rate-limit.public-read.window must be between 1 second and 1 hour");
        }
        assertThatThrownBy(() -> with(new Rule(60, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("quickdish.rate-limit.public-read.window must be between 1 second and 1 hour");
    }

    @Test
    void acceptsTheWindowBoundaries() {
        assertThatCode(() -> with(new Rule(1, Duration.ofSeconds(1)))).doesNotThrowAnyException();
        assertThatCode(() -> with(new Rule(1_000_000, Duration.ofHours(1)))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 99, -1, 1_000_001})
    void rejectsAKeyTableBoundOutsideTheAllowedRange(int maxKeys) {
        assertThatThrownBy(() -> new RateLimitProperties(true, maxKeys, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("quickdish.rate-limit.max-keys-per-category must be 100-1000000");
    }

    @Test
    void namesTheOffendingCategoryAndNotAnother() {
        Rule valid = new Rule(60, MINUTE);

        assertThatThrownBy(() -> new RateLimitProperties(true, 10_000, valid, valid, valid, new Rule(0, MINUTE), valid))
                .hasMessage("quickdish.rate-limit.staff.limit must be 1-1000000");
        assertThatThrownBy(() -> new RateLimitProperties(true, 10_000, valid, valid, new Rule(60, Duration.ofDays(2)),
                valid, valid))
                .hasMessage("quickdish.rate-limit.auth.window must be between 1 second and 1 hour");
    }
}
