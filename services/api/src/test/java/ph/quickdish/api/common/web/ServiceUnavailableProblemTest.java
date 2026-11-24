package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** A deliberate 503 keeps its client-written detail and Retry-After; an unexpected 5xx stays opaque. */
class ServiceUnavailableProblemTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Probe()).setControllerAdvice(new ApiProblemHandler()).build();
    }

    @Test
    void aDeliberateServiceUnavailableCarriesItsMessageAndRetryAfter() throws Exception {
        mvc.perform(get("/probe/busy").header("X-Request-ID", "req-503"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(header().string("Retry-After", "7"))
                .andExpect(header().string("X-Request-ID", "req-503"))
                .andExpect(jsonPath("$.type").value("urn:quickdish:problem:service-unavailable"))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.detail").value("Payment is temporarily unavailable. Try again in a moment."))
                .andExpect(jsonPath("$.requestId").value("req-503"));
    }

    @Test
    void theRetryAfterIsAtLeastOneSecond() {
        assertThat(new ServiceUnavailableException("later", 0).responseHeaders().getFirst("Retry-After"))
                .isEqualTo("1");
    }

    @Test
    void anUnexpectedFailureIsStillAnOpaque500() throws Exception {
        mvc.perform(get("/probe/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."));
    }

    @RestController
    static class Probe {

        @GetMapping("/probe/busy")
        String busy() {
            throw new ServiceUnavailableException("Payment is temporarily unavailable. Try again in a moment.", 7);
        }

        @GetMapping("/probe/boom")
        String boom() {
            throw new IllegalStateException("secret internals");
        }
    }
}
