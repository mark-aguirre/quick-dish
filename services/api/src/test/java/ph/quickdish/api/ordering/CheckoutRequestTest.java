package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimType;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The checkout request body: the idempotency key is a UUID in one canonical spelling, so a short or guessable key can
 * never be claimed, and nothing but the documented fields is accepted. The mapper enables the same unknown-property
 * check as the application configuration ({@code spring.jackson.deserialization.fail-on-unknown-properties}).
 */
class CheckoutRequestTest {
    private static final JsonMapper JSON =
            JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
    private static final UUID KEY = UUID.fromString("0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90");
    private static final UUID PRODUCT = UUID.fromString("5d1f0c9a-7b34-4e2a-8c61-3f9a0d2e4b18");
    private static final TableResolution TABLE =
            new TableResolution(new TenantId(UUID.randomUUID()), UUID.randomUUID(), "Table 7", "Casa Verde", "casa-verde");

    private static CheckoutRequest read(String keyJson) {
        return JSON.readValue("{\"clientRequestId\":%s,\"items\":[{\"productId\":\"%s\",\"quantity\":2}]}"
                .formatted(keyJson, PRODUCT), CheckoutRequest.class);
    }

    @Test
    void aCanonicalLowercaseUuidIsAccepted() {
        assertThat(read("\"" + KEY + "\"").clientRequestId()).isEqualTo(KEY);
    }

    @Test
    void everyOtherSpellingOfAKeyIsRefused() {
        String hex = KEY.toString().replace("-", "");
        for (String bad : List.of(
                "\"short-key\"", "\"req-0000001\"", "\"abcdefgh\"", "\"\"", "\" \"",
                "\"" + KEY.toString().toUpperCase() + "\"",
                "\"" + hex + "\"",
                "\"1-1-1-1-1\"",
                "\"{" + KEY + "}\"",
                "\"urn:uuid:" + KEY + "\"",
                "\" " + KEY + "\"",
                "\"" + KEY + " \"",
                "\"" + KEY + "\\n\"",
                "\"" + KEY.toString().replace('0', 'g') + "\"",
                "\"AAAAAAAAAAAAAAAAAAAAAA==\"",
                "\"" + "a".repeat(64) + "\"",
                "123", "true", "[]", "{}", "[\"" + KEY + "\"]")) {
            assertThatThrownBy(() -> read(bad)).as("key %s", bad).isInstanceOf(DatabindException.class);
        }
    }

    @Test
    void anAbsentOrNullKeyIsReadAsNullAndRefusedWhenTheOrderIsStarted() {
        CheckoutRequest absent = JSON.readValue("{\"items\":[{\"productId\":\"%s\",\"quantity\":1}]}"
                .formatted(PRODUCT), CheckoutRequest.class);
        assertThat(absent.clientRequestId()).isNull();
        assertThat(read("null").clientRequestId()).isNull();
        // The service refuses a null key with 400 before anything is claimed (see CheckoutIT).
        assertThat(absent.toCommand(TABLE).clientRequestId()).isNull();
    }

    @Test
    void unknownFieldsSuchAsAPriceOrATableAreRefused() {
        for (String extra : List.of("\"totalCentavos\":1", "\"tableId\":\"" + UUID.randomUUID() + "\"",
                "\"restaurantId\":\"" + UUID.randomUUID() + "\"")) {
            assertThatThrownBy(() -> JSON.readValue("{\"clientRequestId\":\"%s\",\"items\":[],%s}".formatted(KEY, extra),
                    CheckoutRequest.class)).as(extra).isInstanceOf(DatabindException.class);
        }
        assertThatThrownBy(() -> JSON.readValue(("{\"clientRequestId\":\"%s\",\"items\":[{\"productId\":\"%s\","
                + "\"quantity\":1,\"priceCentavos\":1}]}").formatted(KEY, PRODUCT), CheckoutRequest.class))
                .isInstanceOf(DatabindException.class);
    }

    @Test
    void aStatutoryClaimIsNormalizedAndAddedToTheCommand() {
        CheckoutRequest request = JSON.readValue(("""
                {"clientRequestId":"%s","items":[{"productId":"%s","quantity":1}],
                 "statutoryClaim":{"type":"SENIOR_CITIZEN","customerName":"  Juan Dela Cruz  ",
                 "idType":" NCSC ","idReference":" NCSC-12345678 "}}
                """).formatted(KEY, PRODUCT), CheckoutRequest.class);

        StartCheckoutCommand command = request.toCommand(TABLE);
        assertThat(command.statutoryClaim()).isNotNull();
        assertThat(command.statutoryClaim().type().name()).isEqualTo("SENIOR_CITIZEN");
        assertThat(command.statutoryClaim().customerName()).isEqualTo("Juan Dela Cruz");
        assertThat(command.statutoryClaim().idType()).isEqualTo("NCSC");
        assertThat(command.statutoryClaim().idReference()).isEqualTo("NCSC-12345678");
    }

    @Test
    void invalidOrClientCalculatedClaimContentIsRefused() {
        String prefix = "{\"clientRequestId\":\"%s\",\"items\":[{\"productId\":\"%s\",\"quantity\":1}],"
                .formatted(KEY, PRODUCT);
        for (String claim : List.of(
                "{\"type\":\"SENIOR_AND_PWD\",\"customerName\":\"Juan\",\"idType\":\"NCSC\",\"idReference\":\"1234\"}",
                "{\"type\":\"PWD\",\"customerName\":\" \",\"idType\":\"PWD\",\"idReference\":\"1234\"}",
                "{\"type\":\"PWD\",\"customerName\":\"Juan\",\"idType\":\"PWD\",\"idReference\":\"" + "x".repeat(101) + "\"}",
                "{\"type\":\"PWD\",\"customerName\":\"Juan\",\"idType\":\"PWD\",\"idReference\":\"1234\",\"discountCentavos\":1}")) {
            try {
                CheckoutRequest parsed = JSON.readValue(prefix + "\"statutoryClaim\":" + claim + "}",
                        CheckoutRequest.class);
                parsed.toCommand(TABLE);
                throw new AssertionError("Accepted invalid claim: " + claim);
            } catch (DatabindException | ApiProblemException expected) {
                // Expected: malformed JSON shape or domain validation.
            }
        }
        assertThatThrownBy(() -> new CheckoutRequest.StatutoryClaimRequest(
                StatutoryClaimType.PWD, "Juan" + (char) 0 + "Cruz", "PWD", "1234"))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void theRequestBecomesACommandWithTheKeyAsAUuid() {
        StartCheckoutCommand command = read("\"" + KEY + "\"").toCommand(TABLE);
        assertThat(command.clientRequestId()).isEqualTo(KEY);
        assertThat(command.table()).isEqualTo(TABLE);
        assertThat(command.items().lines()).singleElement().satisfies(line -> {
            assertThat(line.productId()).isEqualTo(PRODUCT);
            assertThat(line.quantity()).isEqualTo(2);
        });
    }

    @Test
    void anIncompleteRequestIsABadRequest() {
        CheckoutRequest noItems = new CheckoutRequest(KEY, null);
        CheckoutRequest noQuantity = new CheckoutRequest(KEY,
                List.of(new CheckoutRequest.ItemRequest(PRODUCT, null, null, null)));
        for (CheckoutRequest request : List.of(noItems, noQuantity)) {
            assertThatThrownBy(() -> request.toCommand(TABLE)).isInstanceOfSatisfying(ApiProblemException.class,
                    problem -> assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }
}
