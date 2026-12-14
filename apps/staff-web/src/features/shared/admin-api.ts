import { z } from "zod";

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

export async function adminVoid(path: string, init: RequestInit): Promise<void> {
  const response = await fetch(path, { ...init, cache: "no-store" });
  if (!response.ok) throw await refusal(response);
}
