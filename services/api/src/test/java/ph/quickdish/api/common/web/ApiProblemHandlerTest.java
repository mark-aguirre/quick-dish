package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.tenant.TenantContext;

class ApiProblemHandlerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new ApiProblemHandler())
                .build();
    }

    @Test
    void unexpectedFailureReturnsOpaqueRfc9457ProblemWithoutInternals() throws Exception {
        MvcResult result = mvc.perform(get("/probe/boom?secret=abc").header("X-Request-ID", "req-123"))
                .andExpect(status().isInternalServerError())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(header().string("X-Request-ID", "req-123"))
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:internal-error"))
                .andExpect(jsonPath("$.title").value("Internal Server Error"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."))
                .andExpect(jsonPath("$.instance").value("/probe/boom"))
                .andExpect(jsonPath("$.requestId").value("req-123"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain("jdbc:postgresql", "StackTrace", "stackTrace", "RuntimeException",
                "ph.quickdish", "secret=abc");
    }

    @Test
    void missingTenantContextIsAnOpaqueServerErrorThatNeverNamesATenant() throws Exception {
        String body = mvc.perform(get("/probe/no-context"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("tenant");
    }

    @Test
    void generatesRequestIdWhenAbsentOrUnsafe() throws Exception {
        mvc.perform(get("/probe/boom"))
                .andExpect(jsonPath("$.requestId").value(matchesPattern("[0-9a-f-]{36}")));
        MvcResult unsafe = mvc.perform(get("/probe/boom").header("X-Request-ID", "bad id\twith<script>"))
                .andReturn();
        String generated = unsafe.getResponse().getHeader("X-Request-ID");
        assertThat(generated).matches("[0-9a-f-]{36}");
        assertThat(UUID.fromString(generated)).isNotNull();
    }

    @Test
    void frameworkClientErrorsAreProblemDetailsWithTypeAndRequestId() throws Exception {
        mvc.perform(post("/probe/body").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:bad-request"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.instance").value("/probe/body"))
                .andExpect(jsonPath("$.requestId").exists());

        mvc.perform(get("/probe/body"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:method-not-allowed"));
    }

    @Test
    void responseStatusExceptionKeepsItsStatusButNotItsInternalReason() throws Exception {
        String body = mvc.perform(get("/probe/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:not-found"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("row 42");
    }

    @Test
    void aDeliberateFailureWithAProblemCodeRendersThatCodeAsTheType() throws Exception {
        mvc.perform(get("/probe/paused"))
                .andExpect(status().isLocked())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:ordering-paused"))
                .andExpect(jsonPath("$.status").value(423))
                .andExpect(jsonPath("$.detail").value("We're catching up on orders."))
                .andExpect(jsonPath("$.requestId").exists());
    }

    @Test
    void aDeliberateFailureWithoutACodeStillRendersTheSlugOfItsStatus() throws Exception {
        mvc.perform(get("/probe/locked"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:locked"))
                .andExpect(jsonPath("$.detail").value("Ordering is unavailable for this chair."));
    }

    @Test
    void aProblemCodeMustBeAStableLowercaseSlug() {
        for (String code : java.util.List.of("", "Ordering-Paused", "ordering paused", "ordering--paused",
                "-ordering", "ordering_paused")) {
            assertThat(code).isNotNull();
            org.assertj.core.api.Assertions
                    .assertThatThrownBy(() -> new ApiProblemException(HttpStatus.LOCKED, "nope", code))
                    .as(code)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new ApiProblemException(HttpStatus.LOCKED, "ok", "ordering-paused").problemCode())
                .isEqualTo("ordering-paused");
        assertThat(new ApiProblemException(HttpStatus.LOCKED, "ok").problemCode()).isNull();
    }

    @RestController
    static class ProbeController {
        @GetMapping("/probe/paused")
        String paused() {
            throw new ApiProblemException(HttpStatus.LOCKED, "We're catching up on orders.", "ordering-paused");
        }

        @GetMapping("/probe/locked")
        String locked() {
            throw new ApiProblemException(HttpStatus.LOCKED, "Ordering is unavailable for this chair.");
        }

        @GetMapping("/probe/boom")
        String boom() {
            throw new RuntimeException("jdbc:postgresql://db/quickdish failed", new IllegalStateException("x"));
        }

        @GetMapping("/probe/no-context")
        String noTenant() {
            return TenantContext.requireTenantId().toString();
        }

        @PostMapping("/probe/body")
        String body(@RequestBody java.util.Map<String, String> payload) {
            return "ok";
        }

        @GetMapping("/probe/missing")
        String missing() {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "row 42 of staff_users");
        }
    }
}
