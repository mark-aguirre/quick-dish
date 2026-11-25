import type { components } from "./generated/schema";

/** RFC 9457 problem document as defined by the QuickDish contract. */
export type ProblemDetails = components["schemas"]["Problem"];

/** Pattern the API accepts for `X-Request-ID` values; anything else is replaced. */
export const SAFE_REQUEST_ID = /^[A-Za-z0-9._-]{1,64}$/;

const REDACTED = "[redacted]";
const MIN_REDACTABLE_SECRET_LENGTH = 8;

export type ApiClientErrorCode =
  | "invalid_base_url"
  | "operation_not_allowed"
  | "invalid_path_param"
  | "invalid_query"
  | "invalid_header"
  | "invalid_token"
  | "token_unavailable"
  | "network"
  | "unexpected_response";

/**
 * A request that never produced a usable API answer: bad usage, a refused URL, a transport failure
 * or a malformed response. Messages never contain credentials, URLs with credentials or response bodies.
 */
export class ApiClientError extends Error {
  readonly code: ApiClientErrorCode;
  readonly requestId: string | undefined;

  constructor(code: ApiClientErrorCode, message: string, requestId?: string) {
    super(message);
    this.name = "ApiClientError";
    this.code = code;
    this.requestId = requestId;
  }
}

/** A non-success HTTP answer. `problem` is present only when the body was a valid problem document. */
export class ApiHttpError extends Error {
  readonly status: number;
  readonly problem: ProblemDetails | undefined;
  readonly requestId: string;
  readonly headers: Headers;

  constructor(status: number, problem: ProblemDetails | undefined, requestId: string, headers: Headers) {
    super(problem ? problem.title : `QuickDish API answered HTTP ${status}`);
    this.name = "ApiHttpError";
    this.status = status;
    this.problem = problem;
    this.requestId = requestId;
    this.headers = headers;
  }
}

/** Removes Authorization values, bearer tokens, JWTs and the caller's own token from untrusted text. */
export function redactSecrets(text: string, secrets: readonly string[] = []): string {
  let result = text.replace(/\b(proxy-)?authorization\s*[:=]\s*(?:bearer|basic|token)?\s*[^\s,;]+/gi, `Authorization: ${REDACTED}`);
  for (const secret of secrets) {
    if (secret.length >= MIN_REDACTABLE_SECRET_LENGTH) result = result.split(secret).join(REDACTED);
  }
  return result
    .replace(/\bbearer\s+[A-Za-z0-9._~+/=-]+/gi, `Bearer ${REDACTED}`)
    .replace(/\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*/g, REDACTED);
}

/** Parses a problem document, returning undefined unless it matches the contract's required shape. */
export function parseProblem(raw: string, secrets: readonly string[]): ProblemDetails | undefined {
  let value: unknown;
  try {
    value = JSON.parse(raw);
  } catch {
    return undefined;
  }
  if (!isRecord(value)) return undefined;
  const { type, title, status, detail, instance, requestId, errors } = value;
  if (typeof type !== "string" || typeof title !== "string" || typeof requestId !== "string") return undefined;
  if (typeof status !== "number" || !Number.isInteger(status)) return undefined;
  if (detail !== undefined && typeof detail !== "string") return undefined;
  if (instance !== undefined && typeof instance !== "string") return undefined;

  const clean = (text: string) => redactSecrets(text, secrets);
  const problem: ProblemDetails = { type: clean(type), title: clean(title), status, requestId };
  if (detail !== undefined) problem.detail = clean(detail);
  if (instance !== undefined) problem.instance = clean(instance);
  if (errors !== undefined) {
    if (!Array.isArray(errors)) return undefined;
    const fieldErrors: NonNullable<ProblemDetails["errors"]> = [];
    for (const entry of errors) {
      if (!isRecord(entry) || typeof entry.field !== "string" || typeof entry.message !== "string") return undefined;
      fieldErrors.push({ field: entry.field, message: clean(entry.message) });
    }
    problem.errors = fieldErrors;
  }
  return problem;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
