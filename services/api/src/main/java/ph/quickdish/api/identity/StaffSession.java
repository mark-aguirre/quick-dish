package ph.quickdish.api.identity;

/**
 * A freshly issued staff session, for the server-side BFF only: the browser must never receive these
 * tokens. Both tokens are credentials, so {@link #toString()} never prints them.
 */
public record StaffSession(String accessToken, String refreshToken, long expiresInSeconds, StaffProfile profile) {
    @Override
    public String toString() {
        return "StaffSession[profile=%s, tokens=<redacted>]".formatted(profile);
    }
}
