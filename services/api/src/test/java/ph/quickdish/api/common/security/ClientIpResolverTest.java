package ph.quickdish.api.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {
    private static MockHttpServletRequest request(String remote, String... forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        for (String value : forwardedFor) {
            request.addHeader("X-Forwarded-For", value);
        }
        return request;
    }

    @Test
    void usesTheSocketAddressAndIgnoresForwardedHeadersWhenNoProxyIsTrusted() {
        ClientIpResolver resolver = new ClientIpResolver("");

        assertThat(resolver.resolve(request("203.0.113.9", "198.51.100.1"))).isEqualTo("203.0.113.9");
    }

    @Test
    void ignoresForwardedHeadersFromAnUntrustedPeer() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("203.0.113.9", "198.51.100.1"))).isEqualTo("203.0.113.9");
    }

    @Test
    void takesTheRightmostUntrustedAddressWhenThePeerIsATrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8, 192.168.1.5");

        // A client-supplied "6.6.6.6" is on the left; the proxies appended what they actually saw.
        assertThat(resolver.resolve(request("10.1.2.3", "6.6.6.6, 198.51.100.7, 10.9.9.9")))
                .isEqualTo("198.51.100.7");
        assertThat(resolver.resolve(request("192.168.1.5", "6.6.6.6", "198.51.100.7")))
                .isEqualTo("198.51.100.7");
    }

    @Test
    void usesTheLeftmostAddressWhenEveryHopIsATrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.1.2.3", "10.4.4.4, 10.5.5.5"))).isEqualTo("10.4.4.4");
    }

    @Test
    void fallsBackToTheNearestHopWhenAForwardedEntryIsNotAnIpLiteral() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");

        assertThat(resolver.resolve(request("10.1.2.3", "attacker.example.com"))).isEqualTo("10.1.2.3");
        assertThat(resolver.resolve(request("10.1.2.3", "198.51.100.7, not-an-ip, 10.2.2.2")))
                .isEqualTo("10.2.2.2");
        assertThat(resolver.resolve(request("10.1.2.3"))).isEqualTo("10.1.2.3");
    }

    @Test
    void supportsIpv6AndCanonicalizesTheResult() {
        ClientIpResolver resolver = new ClientIpResolver("fd00::/8");

        assertThat(resolver.resolve(request("fd00::1", "2001:DB8:0:0:0:0:0:7")))
                .isEqualTo("2001:db8:0:0:0:0:0:7");
    }

    @Test
    void rejectsInvalidTrustedProxyConfigurationAtStartup() {
        for (String bad : new String[] {"example.com", "10.0.0.0/33", "10.0.0.256", "10.0.0.0/x", "::g"}) {
            assertThatThrownBy(() -> new ClientIpResolver(bad)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("QUICKDISH_TRUSTED_PROXY_CIDRS");
        }
    }
}
