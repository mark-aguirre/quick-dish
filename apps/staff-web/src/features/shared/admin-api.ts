import { z } from "zod";
import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";

export { DEMO_READ_ONLY_MESSAGE };

/** One failing field as the BFF reports it. The message names the field, never the rejected value. */
export interface AdminFieldError {
  field: string;
  message: string;
}

/**
 * A refused admin request. `code` is the stable problem slug the BFF forwards (the problem `type` without its
 * `urn:quickdish:problem:` prefix), so a screen maps a code to its own sentence instead of showing backend prose.
 */
export class AdminApiError extends Error {
  constructor(
    readonly status: number,
    readonly code?: string,
    readonly fieldErrors?: readonly AdminFieldError[],
  ) {
    super("Admin request failed");
  }
}

/**
 * True when a request was refused because this is the read-only demo session. Every screen that writes maps
 * this to {@link DEMO_READ_ONLY_MESSAGE}, so a write that slips past a disabled control — a stale page, a
 * keyboard submit — explains itself instead of showing "Your account can't do this."
 */
export function isDemoReadOnly(error: unknown): boolean {
  return error instanceof AdminApiError && error.code === DEMO_READ_ONLY_CODE;
}

const PROBLEM_TYPE_PREFIX = "urn:quickdish:problem:";
const problemSchema = z.object({
  type: z.string().optional(),
  errors: z.array(z.object({ field: z.string(), message: z.string() })).optional(),
});

async function refusal(response: Response): Promise<AdminApiError> {
  try {
    const problem = problemSchema.safeParse(await response.json());
    if (!problem.success) return new AdminApiError(response.status);
    const { type, errors } = problem.data;
    const code = type?.startsWith(PROBLEM_TYPE_PREFIX) ? type.slice(PROBLEM_TYPE_PREFIX.length) : undefined;
    return new AdminApiError(response.status, code, errors);
  } catch {
    return new AdminApiError(response.status);
  }
}

/**
 * The same request as {@link adminRequest} with the HTTP status kept. A refund answers 200, 201 and 202 with
 * the same document and three different meanings (the refund already existed, the provider decided, no decision
 * has been heard yet), so the screen branches on the status as well as on the body.
 */
export async function adminRequestWithStatus<T>(path: string, schema: z.ZodType<T>, init: RequestInit = {}): Promise<{ status: number; data: T }> {
  const response = await fetch(path, { ...init, cache: "no-store", headers: init.body instanceof FormData ? init.headers : { "Content-Type": "application/json", ...init.headers } });
  if (!response.ok) throw await refusal(response);
  const data: unknown = await response.json();
  const parsed = schema.safeParse(data);
  if (!parsed.success) throw new AdminApiError(502);
  return { status: response.status, data: parsed.data };
}

export async function adminRequest<T>(path: string, schema: z.ZodType<T>, init: RequestInit = {}): Promise<T> {
  return (await adminRequestWithStatus(path, schema, init)).data;
}

/**
 * The same request as {@link adminRequest} for an operation whose answer may legitimately be nothing at all:
 * `GET /shifts/current` answers 204 when no drawer is open, which is a fact about the counter rather than a
 * failure, and a 204 carries no body to parse.
 */
export async function adminRequestOrNone<T>(path: string, schema: z.ZodType<T>, init: RequestInit = {}): Promise<T | undefined> {
  const response = await fetch(path, { ...init, cache: "no-store", headers: { "Content-Type": "application/json", ...init.headers } });
  if (!response.ok) throw await refusal(response);
  if (response.status === 204) return undefined;
  const parsed = schema.safeParse((await response.json()) as unknown);
  if (!parsed.success) throw new AdminApiError(502);
  return parsed.data;
}

export async function adminVoid(path: string, init: RequestInit): Promise<void> {
  const response = await fetch(path, { ...init, cache: "no-store" });
  if (!response.ok) throw await refusal(response);
}
