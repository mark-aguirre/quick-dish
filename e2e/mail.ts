import { expect, type APIRequestContext } from "@playwright/test";
import { apiUrl, e2eSecret, fixture } from "./fixtures";

/** One message the capture sender kept, as `GET /api/test/v1/mail` reports it. */
export interface CapturedMail {
  kind: "STAFF_INVITE" | "STAFF_PASSWORD_RESET";
  to: string;
  subject: string;
  textBody: string;
  /** The credential link the body carries, already extracted by the test endpoint. */
  link: string | null;
}

/**
 * What the mail endpoint needs: a staff session, because every route outside the declared public set is
 * authenticated, and the E2E server secret on top of it. Two credentials, as the fixtures endpoint also asks for.
 */
export function mailHeaders(): Record<string, string> {
  return { Authorization: `Bearer ${fixture().tenantA.token}`, "X-E2E-Secret": e2eSecret };
}

/** Every captured message for one address, newest first. */
export async function mailFor(request: APIRequestContext, to: string): Promise<CapturedMail[]> {
  const response = await request.get(`${apiUrl}/api/test/v1/mail`, { params: { to }, headers: mailHeaders() });
  expect(response.status(), await response.text()).toBe(200);
  return await response.json() as CapturedMail[];
}

/**
 * The newest message of a kind for one address, waited for: mail is delivered after the commit and off the
 * request thread, so it arrives a moment after the API has answered.
 */
export async function waitForMail(
  request: APIRequestContext,
  to: string,
  kind: CapturedMail["kind"],
  after = 0,
): Promise<CapturedMail> {
  let found: CapturedMail | undefined;
  await expect(async () => {
    const messages = await mailFor(request, to);
    expect(messages.filter((message) => message.kind === kind).length).toBeGreaterThan(after);
    found = messages.find((message) => message.kind === kind);
    expect(found?.link, "the mail carries a credential link").toBeTruthy();
  }).toPass({ timeout: 15_000 });
  return found!;
}

/** The newest link of a kind for one address, as a URL the browser can open. */
export async function linkFromMail(
  request: APIRequestContext,
  to: string,
  kind: CapturedMail["kind"],
  after = 0,
): Promise<string> {
  return (await waitForMail(request, to, kind, after)).link!;
}

/** The token inside a credential link, for the cases that assert it never appears anywhere else. */
export function tokenIn(link: string): string {
  const token = new URL(link).searchParams.get("token");
  expect(token, "the link carries a token").toBeTruthy();
  return token!;
}
