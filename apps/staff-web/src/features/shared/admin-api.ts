import { z } from "zod";

export class AdminApiError extends Error {
  constructor(readonly status: number) { super("Admin request failed"); }
}

export async function adminRequest<T>(path: string, schema: z.ZodType<T>, init: RequestInit = {}): Promise<T> {
  const response = await fetch(path, { ...init, cache: "no-store", headers: init.body instanceof FormData ? init.headers : { "Content-Type": "application/json", ...init.headers } });
  if (!response.ok) throw new AdminApiError(response.status);
  const data: unknown = await response.json();
  const parsed = schema.safeParse(data);
  if (!parsed.success) throw new AdminApiError(502);
  return parsed.data;
}

export async function adminVoid(path: string, init: RequestInit): Promise<void> {
  const response = await fetch(path, { ...init, cache: "no-store" });
  if (!response.ok) throw new AdminApiError(response.status);
}
