const IPV4 = /^(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$/;

/**
 * True when the value is exactly one IPv4 or IPv6 literal, with no port, zone, brackets or list. Anything
 * else is not an address this client may claim on a request.
 */
export function isClientAddress(value: string): boolean {
  if (IPV4.test(value)) return true;
  return isIpv6(value);
}

/**
 * The single client address an `X-Forwarded-For` header names, or `undefined`.
 *
 * Only a header that holds exactly one valid address is used. A proxy chain, an empty header or anything
 * malformed yields `undefined`, so an unexpected hop degrades to forwarding no address at all rather than to
 * trusting a value a client could have chosen. The trusted proxy is expected to replace this header with the
 * real peer; see `header_up X-Forwarded-For` in infra/caddy/Caddyfile.
 */
export function clientAddressFromForwardedFor(value: string | null): string | undefined {
  if (value === null) return undefined;
  const candidate = value.trim();
  if (candidate === "" || candidate.includes(",")) return undefined;
  return isClientAddress(candidate) ? candidate : undefined;
}

/** An IPv6 literal, including the `::` short form and the IPv4-mapped tail, without a zone or brackets. */
function isIpv6(value: string): boolean {
  if (!/^[0-9A-Fa-f:.]+$/.test(value) || !value.includes(":")) return false;
  const doubleColons = value.split("::").length - 1;
  if (doubleColons > 1) return false;

  const [head = "", tail = ""] = doubleColons === 1 ? value.split("::") : [value, undefined as unknown as string];
  const headGroups = head === "" ? [] : head.split(":");
  const tailGroups = doubleColons === 1 ? (tail === "" ? [] : tail.split(":")) : [];
  const groups = doubleColons === 1 ? [...headGroups, ...tailGroups] : headGroups;

  let expected = 8;
  const last = groups.at(-1);
  if (last !== undefined && last.includes(".")) {
    if (!IPV4.test(last)) return false;
    groups.pop();
    expected = 6;
  }
  if (groups.some((group) => !/^[0-9A-Fa-f]{1,4}$/.test(group))) return false;
  return doubleColons === 1 ? groups.length < expected : groups.length === expected;
}
