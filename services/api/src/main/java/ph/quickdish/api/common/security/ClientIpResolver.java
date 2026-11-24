package ph.quickdish.api.common.security;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Works out the client address used for abuse controls. The socket peer is the default. The
 * {@code X-Forwarded-For} header is honoured only when the peer is inside the configured trusted
 * proxy CIDRs ({@code QUICKDISH_TRUSTED_PROXY_CIDRS}); then the chain is read from the right and the
 * first address that is not a trusted proxy is the client. Entries the client could have forged on
 * the left of that address are never used. A forwarded entry that is not an IP literal stops the walk
 * at the last hop that was verified. No hostname is ever resolved.
 */
@Component
public class ClientIpResolver {
    private static final String ENV_NAME = "QUICKDISH_TRUSTED_PROXY_CIDRS";
    private static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final int MAX_HOPS = 32;
    private static final String OCTET = "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
    private static final Pattern IPV4 = Pattern.compile(OCTET + "(\\." + OCTET + "){3}");
    private static final Pattern IPV6_CHARS = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private final List<Cidr> trustedProxies;

    public ClientIpResolver(@Value("${quickdish.security.trusted-proxy-cidrs:}") String trustedProxyCidrs) {
        List<Cidr> parsed = new ArrayList<>();
        if (trustedProxyCidrs != null && !trustedProxyCidrs.isBlank()) {
            for (String entry : trustedProxyCidrs.split(",")) {
                parsed.add(Cidr.parse(entry.strip()));
            }
        }
        this.trustedProxies = List.copyOf(parsed);
    }

    /** The client address as a canonical IP literal (or the raw socket address if it is not one). */
    public String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        InetAddress peer = parseLiteral(remote);
        if (peer == null) {
            return remote == null ? "unknown" : remote;
        }
        String candidate = peer.getHostAddress();
        if (trustedProxies.isEmpty() || !isTrusted(peer)) {
            return candidate;
        }
        List<String> hops = new ArrayList<>();
        for (String header : Collections.list(request.getHeaders(FORWARDED_FOR))) {
            hops.addAll(Arrays.stream(header.split(",")).map(String::strip).toList());
        }
        int lowest = Math.max(0, hops.size() - MAX_HOPS);
        for (int i = hops.size() - 1; i >= lowest; i--) {
            InetAddress hop = parseLiteral(hops.get(i));
            if (hop == null) {
                return candidate;
            }
            candidate = hop.getHostAddress();
            if (!isTrusted(hop)) {
                return candidate;
            }
        }
        return candidate;
    }

    private boolean isTrusted(InetAddress address) {
        return trustedProxies.stream().anyMatch(cidr -> cidr.contains(address));
    }

    /** Parses an IPv4 or IPv6 literal; returns null for anything else, without any DNS lookup. */
    private static InetAddress parseLiteral(String text) {
        if (text == null) {
            return null;
        }
        boolean v4 = IPV4.matcher(text).matches();
        boolean v6 = text.indexOf(':') >= 0 && IPV6_CHARS.matcher(text).matches();
        if (!v4 && !v6) {
            return null;
        }
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private record Cidr(byte[] network, int prefixLength) {
        static Cidr parse(String entry) {
            String problem = ENV_NAME + " must be a comma-separated list of IP addresses or CIDR ranges";
            String[] parts = entry.split("/", -1);
            InetAddress address = parts.length <= 2 ? parseLiteral(parts[0]) : null;
            if (address == null) {
                throw new IllegalArgumentException(problem);
            }
            byte[] bytes = address.getAddress();
            int prefix = bytes.length * 8;
            if (parts.length == 2) {
                try {
                    prefix = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(problem);
                }
                if (prefix < 0 || prefix > bytes.length * 8 || !parts[1].matches("\\d{1,3}")) {
                    throw new IllegalArgumentException(problem);
                }
            }
            return new Cidr(bytes, prefix);
        }

        boolean contains(InetAddress address) {
            byte[] candidate = address.getAddress();
            if (candidate.length != network.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (candidate[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) {
                return true;
            }
            int mask = 0xFF << (8 - remainingBits) & 0xFF;
            return (candidate[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }
}
