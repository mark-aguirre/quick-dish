import { vi } from "vitest";

/** Cookies a Server Component sees through `cookies()` in a test. */
export const requestCookies = new Map<string, string>();

export function setRequestCookies(header: string): void {
  requestCookies.clear();
  for (const pair of header.split(/;\s*/).filter(Boolean)) {
    const index = pair.indexOf("=");
    requestCookies.set(pair.slice(0, index), pair.slice(index + 1));
  }
}

export const navigation = {
  pathname: "/menu",
  replace: vi.fn(),
  refresh: vi.fn(),
  push: vi.fn(),
};

/**
 * One router object for the whole module, as Next.js hands out: a component that lists the router in a
 * dependency array must not see a new identity on every render, or its effects re-run forever.
 */
const router = { replace: navigation.replace, refresh: navigation.refresh, push: navigation.push };

export class RedirectSignal extends Error {
  constructor(readonly location: string) {
    super(`NEXT_REDIRECT ${location}`);
  }
}

export class ForbiddenSignal extends Error {
  constructor() {
    super("NEXT_FORBIDDEN");
  }
}

export class NotFoundSignal extends Error {
  constructor() {
    super("NEXT_NOT_FOUND");
  }
}

/** Replacement for the `next/navigation` module: redirects and 403/404 interrupts become catchable signals. */
export function navigationModule() {
  return {
    redirect: (location: string) => {
      throw new RedirectSignal(location);
    },
    forbidden: () => {
      throw new ForbiddenSignal();
    },
    notFound: () => {
      throw new NotFoundSignal();
    },
    usePathname: () => navigation.pathname,
    useRouter: () => router,
  };
}

/** Replacement for the `next/headers` module backed by `requestCookies`. */
export function headersModule() {
  return {
    cookies: async () => ({
      get: (name: string) => (requestCookies.has(name) ? { name, value: requestCookies.get(name) as string } : undefined),
    }),
  };
}
