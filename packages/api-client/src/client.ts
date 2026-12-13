import { ApiClientError, ApiHttpError, SAFE_REQUEST_ID, parseProblem } from "./errors";
import { isClientAddress } from "./forwarded";
import type { paths } from "./generated/schema";
import { isAllowedOperation } from "./operations";
import type { ClientPath, HttpMethod } from "./operations";

const REQUEST_ID_HEADER = "X-Request-ID";
const FORWARDED_FOR_HEADER = "X-Forwarded-For";
const JSON_CONTENT_TYPE = /^application\/(?:[\w.+-]+\+)?json\b/i;
const PROBLEM_CONTENT_TYPE = /^application\/problem\+json\b/i;
const SAFE_TOKEN = /^[\x21-\x7E]+$/;
const HEADER_NAME = /^[A-Za-z0-9-]+$/;
const UNSAFE_HEADER_VALUE = /[\u0000-\u001f\u007f]/;
const UNSAFE_PATH_VALUE = /[\u0000-\u001f\u007f]/;
const PATH_PLACEHOLDER = /\{([A-Za-z][A-Za-z0-9]*)\}/g;
const SUCCESS_WITHOUT_BODY = new Set([204, 205, 304]);
const RESERVED_HEADERS = new Set([
  "authorization",
  "proxy-authorization",
  "cookie",
  "host",
  "connection",
  "content-length",
  "content-type",
  "transfer-encoding",
  "x-request-id",
  "x-forwarded-for",
]);

/** Returns the current bearer token, or nothing when the request should be sent anonymously. */
export type AccessTokenProvider = () => string | null | undefined | Promise<string | null | undefined>;

export interface ApiClientConfig {
  /** Absolute http(s) origin of the QuickDish API, optionally with a path prefix. No credentials, query or fragment. */
  baseUrl: string;
  /** Called once per request. The token is never stored by the client. */
  getAccessToken?: AccessTokenProvider;
  /** Defaults to the global `fetch`. */
  fetchImpl?: typeof fetch;
}

type Operation<P extends keyof paths, M extends HttpMethod> = NonNullable<paths[P][M]>;
type PathsWith<M extends HttpMethod> = { [P in ClientPath]: [NonNullable<paths[P][M]>] extends [never] ? never : P }[ClientPath];
type OperationFor<P, M extends HttpMethod> = P extends keyof paths ? Operation<P, M> : never;

type Section<Op, K extends "path" | "query" | "header"> = Op extends { parameters: { [Key in K]?: infer S } } ? NonNullable<S> : never;
type IsRequired<Op, K extends "path" | "query" | "header"> = Op extends { parameters: { [Key in K]: object } } ? true : false;

type PathPart<Op> = [Section<Op, "path">] extends [never] ? { pathParams?: undefined } : { pathParams: Section<Op, "path"> };
type QueryPart<Op> = [Section<Op, "query">] extends [never]
  ? { query?: undefined }
  : IsRequired<Op, "query"> extends true
    ? { query: Section<Op, "query"> }
    : { query?: Section<Op, "query"> };
type HeaderPart<Op> = [Section<Op, "header">] extends [never]
  ? { headers?: undefined }
  : IsRequired<Op, "header"> extends true
    ? { headers: Section<Op, "header"> }
    : { headers?: Section<Op, "header"> };
type BodyPart<Op> = Op extends { requestBody: { content: { "application/json": infer B } } }
  ? { body: B }
  : Op extends { requestBody?: { content: { "application/json": infer B } } }
    ? [NonNullable<Op["requestBody"]>] extends [never]
      ? { body?: undefined }
      : { body?: B }
    : { body?: undefined };
type MultipartPart<Op> = Op extends { requestBody: { content: { "multipart/form-data": unknown } } } ? { formData: FormData } : { formData?: undefined };

/** Options for one operation. Required parameters and bodies are enforced by the operation's contract types. */
export type RequestOptions<Op> = PathPart<Op> &
  QueryPart<Op> &
  HeaderPart<Op> &
  BodyPart<Op> &
  MultipartPart<Op> & {
    /** A well-formed id is forwarded as `X-Request-ID`; anything else is replaced by a generated one. */
    requestId?: string;
    /**
     * The address of the client this request is made for, sent as the only `X-Forwarded-For` element so the
     * API can identify that client. A single IPv4 or IPv6 literal is forwarded; anything else is omitted.
     */
    clientIp?: string;
    signal?: AbortSignal;
  };

export type RawRequestOptions<Op> = RequestOptions<Op> & { accept?: string };

type OptionsArgs<O> = Partial<O> extends O ? [options?: O] : [options: O];

type SuccessStatus<R> = { [S in keyof R]: S extends 200 | 201 | 202 | 203 | 204 | 205 | 206 | 304 ? S : never }[keyof R];
type JsonBody<R, S extends keyof R> = R[S] extends { content: { "application/json": infer B } } ? B : undefined;
type ResponseData<Op> = Op extends { responses: infer R } ? { [S in SuccessStatus<R>]: JsonBody<R, S> }[SuccessStatus<R>] : never;

export interface ApiResult<T> {
  status: number;
  /** Parsed JSON body; `undefined` for `204` and `304`. */
  data: T;
  /** The id that identifies this request in API logs. */
  requestId: string;
  headers: Headers;
}

export interface ApiRawResult {
  status: number;
  /** The unread response, for binary or streaming operations. The caller owns the body. */
  response: Response;
  requestId: string;
  headers: Headers;
}

export interface ApiClient {
  request<M extends HttpMethod, P extends PathsWith<M>>(
    method: M,
    path: P,
    ...args: OptionsArgs<RequestOptions<OperationFor<P, M>>>
  ): Promise<ApiResult<ResponseData<OperationFor<P, M>>>>;
  requestRaw<M extends HttpMethod, P extends PathsWith<M>>(
    method: M,
    path: P,
    ...args: OptionsArgs<RawRequestOptions<OperationFor<P, M>>>
  ): Promise<ApiRawResult>;
}

/** What the implementation below is written against: one shape for every operation. */
interface LooseClient {
  request(method: HttpMethod, path: string, options?: LooseOptions): Promise<ApiResult<unknown>>;
  requestRaw(method: HttpMethod, path: string, options?: LooseOptions): Promise<ApiRawResult>;
}

interface LooseOptions {
  pathParams?: Record<string, string | number>;
  query?: Record<string, unknown>;
  headers?: Record<string, string | undefined>;
  body?: unknown;
  formData?: FormData;
  requestId?: string;
  clientIp?: string;
  signal?: AbortSignal;
  accept?: string;
}

/**
 * Creates a client for the QuickDish API. It is safe on the server and in the browser, calls only
 * operations of the checked-in contract, and never takes an absolute URL from its callers.
 */
export function createApiClient(config: ApiClientConfig): ApiClient {
  const base = parseBaseUrl(config.baseUrl);
  const basePath = base.pathname.replace(/\/+$/, "");
  const fetchImpl: typeof fetch = config.fetchImpl ?? ((input, init) => globalThis.fetch(input, init));
  const getAccessToken = config.getAccessToken;

  async function send(method: HttpMethod, path: string, options: LooseOptions, accept: string) {
    if (!isAllowedOperation(method, path)) {
      throw new ApiClientError("operation_not_allowed", "The operation is not part of the QuickDish API contract.");
    }
    const requestId = chooseRequestId(options.requestId);
    const target = buildUrl(base, basePath, path, options);
    const token = await readToken(getAccessToken, requestId);

    const headers = new Headers({ Accept: accept, [REQUEST_ID_HEADER]: requestId });
    applyDeclaredHeaders(headers, options.headers, requestId);
    // Set last, and only from a validated literal, so the header the API trusts holds exactly one address
    // and no caller-supplied prefix. `x-forwarded-for` is reserved, so the typed headers cannot reach it.
    if (options.clientIp !== undefined && isClientAddress(options.clientIp)) headers.set(FORWARDED_FOR_HEADER, options.clientIp);
    if (token) headers.set("Authorization", `Bearer ${token}`);

    let body: BodyInit | undefined;
    if (options.formData) {
      body = options.formData;
    } else if (options.body !== undefined) {
      body = JSON.stringify(options.body);
      headers.set("Content-Type", "application/json");
    }

    let response: Response;
    try {
      response = await fetchImpl(target, {
        method: method.toUpperCase(),
        headers,
        body,
        signal: options.signal,
        redirect: "error",
        credentials: "omit",
      });
    } catch (error) {
      if (isAbort(error)) throw error;
      throw new ApiClientError("network", "The QuickDish API could not be reached.", requestId);
    }

    const answeredId = pickRequestId(response.headers.get(REQUEST_ID_HEADER), requestId);
    if (response.ok || response.status === 304) return { response, requestId: answeredId };
    throw await toHttpError(response, answeredId, token ? [token] : []);
  }

  // The two methods are implemented against the loose shapes `send` actually uses, then presented as the
  // precise `ApiClient`. Resolving the per-operation option and response types inside the implementation
  // would make the compiler enumerate every path and method of the contract at once, which it refuses to do
  // once the contract is this large. Callers still get the exact types: the interface is unchanged, and
  // `isAllowedOperation` checks the method and path again at run time.
  const client: LooseClient = {
    async request(method, path, options = {}) {
      const { response, requestId } = await send(method, path, options, "application/json, application/problem+json");
      return {
        status: response.status,
        data: await readJson(response, requestId),
        requestId,
        headers: response.headers,
      };
    },
    async requestRaw(method, path, options = {}) {
      const { response, requestId } = await send(method, path, options, options.accept ?? "*/*");
      return { status: response.status, response, requestId, headers: response.headers };
    },
  };
  return client as unknown as ApiClient;
}

function parseBaseUrl(raw: string): URL {
  const invalid = () => new ApiClientError("invalid_base_url", "The API base URL must be an absolute http(s) URL without credentials, query or fragment.");
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    throw invalid();
  }
  if ((url.protocol !== "https:" && url.protocol !== "http:") || url.username || url.password || url.search || url.hash) throw invalid();
  return url;
}

function chooseRequestId(supplied: string | undefined): string {
  return supplied !== undefined && SAFE_REQUEST_ID.test(supplied) ? supplied : generateRequestId();
}

function pickRequestId(candidate: string | null, fallback: string): string {
  return candidate !== null && SAFE_REQUEST_ID.test(candidate) ? candidate : fallback;
}

function generateRequestId(): string {
  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16));
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

function buildUrl(base: URL, basePath: string, template: string, options: LooseOptions): string {
  const expanded = template.replace(PATH_PLACEHOLDER, (_match, name: string) => encodePathParam(name, options.pathParams?.[name]));
  const query = serializeQuery(options.query);
  const target = new URL(`${base.origin}${basePath}${expanded}${query}`);
  if (target.origin !== base.origin) {
    throw new ApiClientError("operation_not_allowed", "The request target is outside the configured API origin.");
  }
  return target.toString();
}

function encodePathParam(name: string, value: string | number | undefined): string {
  const text = typeof value === "number" ? String(value) : value;
  if (typeof text !== "string" || text.trim() === "" || text === "." || text === ".." || UNSAFE_PATH_VALUE.test(text)) {
    throw new ApiClientError("invalid_path_param", `The path parameter "${name}" is missing or not a safe path segment.`);
  }
  return encodeURIComponent(text);
}

function serializeQuery(query: Record<string, unknown> | undefined): string {
  if (!query) return "";
  const params = new URLSearchParams();
  for (const [name, value] of Object.entries(query)) {
    for (const item of Array.isArray(value) ? value : [value]) {
      if (item === undefined || item === null) continue;
      if (typeof item !== "string" && typeof item !== "number" && typeof item !== "boolean") {
        throw new ApiClientError("invalid_query", `The query parameter "${name}" must be a string, number or boolean.`);
      }
      params.append(name, String(item));
    }
  }
  const text = params.toString();
  return text ? `?${text}` : "";
}

function applyDeclaredHeaders(target: Headers, declared: Record<string, string | undefined> | undefined, requestId: string): void {
  if (!declared) return;
  for (const [name, value] of Object.entries(declared)) {
    if (RESERVED_HEADERS.has(name.toLowerCase()) || !HEADER_NAME.test(name)) {
      throw new ApiClientError("invalid_header", "The header is reserved or not a valid header name.", requestId);
    }
    if (value === undefined) continue;
    if (UNSAFE_HEADER_VALUE.test(value)) {
      throw new ApiClientError("invalid_header", `The value of header "${name}" contains control characters.`, requestId);
    }
    target.set(name, value);
  }
}

async function readToken(provider: AccessTokenProvider | undefined, requestId: string): Promise<string | undefined> {
  if (!provider) return undefined;
  let token: string | null | undefined;
  try {
    token = await provider();
  } catch {
    throw new ApiClientError("token_unavailable", "The access token could not be read.", requestId);
  }
  if (!token) return undefined;
  if (!SAFE_TOKEN.test(token)) {
    throw new ApiClientError("invalid_token", "The access token is not a valid bearer token value.", requestId);
  }
  return token;
}

async function toHttpError(response: Response, requestId: string, secrets: readonly string[]): Promise<ApiHttpError> {
  let problem;
  if (PROBLEM_CONTENT_TYPE.test(response.headers.get("Content-Type") ?? "")) {
    try {
      problem = parseProblem(await response.text(), secrets);
    } catch {
      problem = undefined;
    }
  }
  const id = problem && SAFE_REQUEST_ID.test(problem.requestId) ? problem.requestId : requestId;
  return new ApiHttpError(response.status, problem, id, response.headers);
}

async function readJson(response: Response, requestId: string): Promise<unknown> {
  if (SUCCESS_WITHOUT_BODY.has(response.status)) return undefined;
  const text = await response.text();
  if (text === "") return undefined;
  if (!JSON_CONTENT_TYPE.test(response.headers.get("Content-Type") ?? "")) {
    throw new ApiClientError("unexpected_response", "The API answered with a body that is not JSON; use requestRaw for this operation.", requestId);
  }
  try {
    return JSON.parse(text) as unknown;
  } catch {
    throw new ApiClientError("unexpected_response", "The API answered with invalid JSON.", requestId);
  }
}

function isAbort(error: unknown): boolean {
  return typeof error === "object" && error !== null && "name" in error && (error.name === "AbortError" || error.name === "TimeoutError");
}
