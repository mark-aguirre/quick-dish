package ph.quickdish.api.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OperatorKeyFilterTest {

    private static final String KEY = "operator-key-for-tests-0123456789abcdef";

    private final OperatorKeyFilter filter = new OperatorKeyFilter(KEY);

    private MockHttpServletRequest request(String method, String uri, String operatorKey) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        if (operatorKey != null) {
            request.addHeader("X-Operator-Key", operatorKey);
        }
        return request;
    }

    private MockFilterChain run(MockHttpServletRequest request, MockHttpServletResponse response)
            throws ServletException, IOException {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return chain;
    }

    @Test
    void passesNonInternalRequestsWithoutAKey() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        MockFilterChain chain = run(request("GET", "/actuator/health", null), response);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void rejectsInternalRequestWithoutTheKeyAsUnauthorizedProblem() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        MockFilterChain chain = run(request("POST", "/api/internal/v1/restaurants", null), response);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("OperatorKey");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getContentAsString())
                .contains("\"type\":\"urn:quickdish:problem:unauthorized\"")
                .contains("\"status\":401")
                .contains("\"requestId\"");
    }

    @Test
    void rejectsAWrongKeyAndNeverEchoesIt() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        MockFilterChain chain = run(
                request("PUT", "/api/internal/v1/restaurants/x/paymongo-credentials", "wrong-key-value"), response);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).doesNotContain("wrong-key-value").doesNotContain(KEY);
    }

    @Test
    void rejectsAKeyThatOnlySharesAPrefixOrIsLonger() throws Exception {
        for (String attempt : new String[] {KEY.substring(0, KEY.length() - 1), KEY + "x", KEY.toUpperCase(), ""}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = run(request("POST", "/api/internal/v1/restaurants", attempt), response);
            assertThat(chain.getRequest()).as(attempt).isNull();
            assertThat(response.getStatus()).as(attempt).isEqualTo(401);
        }
    }

    @Test
    void rejectsRepeatedKeyHeaders() throws Exception {
        MockHttpServletRequest request = request("POST", "/api/internal/v1/restaurants", KEY);
        request.addHeader("X-Operator-Key", KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();

        MockFilterChain chain = run(request, response);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void passesInternalRequestWithTheConfiguredKey() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        MockFilterChain chain = run(request("POST", "/api/internal/v1/restaurants", KEY), response);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
    }

    @Test
    void protectsInternalPathsWrittenWithSemicolonsOrDuplicateSlashes() throws Exception {
        for (String uri : new String[] {
                "/api;x=1/internal/v1/restaurants",
                "/api/internal;jsessionid=1/v1/restaurants",
                "//api//internal/v1/restaurants",
                "/api/internal",
                "/api/internal/"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = run(request("POST", uri, null), response);
            assertThat(chain.getRequest()).as(uri).isNull();
            assertThat(response.getStatus()).as(uri).isEqualTo(401);
        }
    }

    @Test
    void doesNotTreatSimilarPublicPathsAsInternal() throws Exception {
        for (String uri : new String[] {"/api/internals", "/api/staff/v1/orders", "/api/public/internal/x"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = run(request("GET", uri, null), response);
            assertThat(chain.getRequest()).as(uri).isNotNull();
        }
    }

    @Test
    void refusesToStartWithABlankOrWeakKey() {
        assertThatThrownBy(() -> new OperatorKeyFilter(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OperatorKeyFilter("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OperatorKeyFilter("short-key")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("short-key");
    }

    @Test
    void isOnlyRegisteredWhenAnOperatorKeyIsConfigured() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(OperatorKeyFilter.class);

        runner.run(context -> assertThat(context).doesNotHaveBean(OperatorKeyFilter.class));
        runner.withPropertyValues("quickdish.operator.key=")
                .run(context -> assertThat(context).doesNotHaveBean(OperatorKeyFilter.class));
        runner.withPropertyValues("quickdish.operator.key=   ")
                .run(context -> assertThat(context).doesNotHaveBean(OperatorKeyFilter.class));
        runner.withPropertyValues("quickdish.operator.key=" + KEY)
                .run(context -> assertThat(context).hasSingleBean(OperatorKeyFilter.class));
    }
}
