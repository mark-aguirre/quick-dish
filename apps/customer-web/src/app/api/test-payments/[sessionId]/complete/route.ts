export const dynamic = "force-dynamic";

interface RouteContext {
  params: Promise<{ sessionId: string }>;
}

const SESSION = /^cs_fake_[A-Za-z0-9_]{8,100}$/;
const ORDER_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { sessionId } = await context.params;
  if (!isLocalE2e() || !SESSION.test(sessionId)) return new Response(null, { status: 404 });
  const apiBase = serverUrl(process.env.QUICKDISH_API_BASE_URL);
  const secret = process.env.QUICKDISH_E2E_SERVER_SECRET;
  if (!apiBase || !secret || secret.length < 24) return new Response(null, { status: 503 });
  let upstream: Response;
  try {
    upstream = await fetch(`${apiBase}/api/test/v1/payments/${sessionId}/complete`, {
      method: "POST",
      headers: { "X-E2E-Secret": secret },
      cache: "no-store",
      signal: request.signal,
    });
  } catch {
    return new Response(null, { status: 502 });
  }
  if (!upstream.ok) return new Response(null, { status: 502 });
  const payload = (await upstream.json()) as { orderPublicId?: unknown };
  if (typeof payload.orderPublicId !== "string" || !ORDER_ID.test(payload.orderPublicId)) {
    return new Response(null, { status: 502 });
  }
  return Response.redirect(new URL(`/order/${payload.orderPublicId.toLowerCase()}/return`, externalOrigin(request)), 303);
}

function externalOrigin(request: Request): URL {
  const host = request.headers.get("x-forwarded-host") ?? request.headers.get("host");
  const protocol = request.headers.get("x-forwarded-proto");
  if (host && (protocol === "https" || protocol === "http")) {
    try {
      return new URL(`${protocol}://${host}`);
    } catch {
      // Fall back to the server URL below.
    }
  }
  return new URL(request.url);
}

function isLocalE2e(): boolean {
  const profiles = (process.env.QUICKDISH_PROFILE ?? "").toLowerCase().split(/[ ,]+/).filter(Boolean);
  return profiles.includes("local-e2e") && !profiles.includes("prod") && !profiles.includes("production");
}

function serverUrl(value: string | undefined): string | null {
  try {
    const url = new URL(value ?? "");
    return (url.protocol === "http:" || url.protocol === "https:") && !url.username && !url.password
      ? url.origin
      : null;
  } catch {
    return null;
  }
}
