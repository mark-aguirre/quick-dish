import { readFileSync } from "node:fs";
import { join } from "node:path";

export interface E2eFixture {
  tenantA: TenantFixture;
  tenantB: TenantFixture;
}

/** One signed-in member of a tenant: the credentials a browser signs in with. */
export interface StaffFixture {
  email: string;
  password: string;
}

export interface TenantFixture {
  slug: string;
  /** The administrator. `email` and `password` stay the tenant's own, so every existing spec is unaffected. */
  email: string;
  password: string;
  /** A member holding CASHIER alone, for the counter cases. */
  cashier: StaffFixture;
  /** A member holding MANAGER alone, who approves what a cashier may not do. */
  manager: StaffFixture;
  token: string;
  restaurantId: string;
  categoryId: string;
  productId: string;
  tableId: string;
  scene: string;
  chairs: Array<{ id: string; label: string; scene: string }>;
}

export function fixture(): E2eFixture {
  return JSON.parse(readFileSync(join(process.cwd(), "e2e", ".state", "fixture.json"), "utf8")) as E2eFixture;
}

export function secretCanaries(): string[] {
  return [
    process.env.QUICKDISH_OPERATOR_KEY ?? "e2e-operator-key-at-least-32-characters",
    process.env.QUICKDISH_CREDENTIAL_MASTER_KEY ?? "1:MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
    process.env.QUICKDISH_JWT_SECRET ?? "YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXpBQkNERUY=",
    process.env.QUICKDISH_STORAGE_SECRET_KEY ?? "quickdish_local_password",
    process.env.QUICKDISH_STAFF_SESSION_SECRET ?? "R0hJSktMTU5PUFFSU1RVVldYWVphYmNkZWZnaGlqa2xtbg==",
    process.env.QUICKDISH_E2E_SERVER_SECRET ?? "e2e-server-secret-at-least-24-characters",
  ];
}

export const apiUrl = process.env.E2E_API_URL ?? "http://127.0.0.1:18080";
export const customerUrl = process.env.E2E_CUSTOMER_URL ?? "https://order.localtest.me:8443";
export const staffUrl = process.env.E2E_STAFF_URL ?? "https://app.localtest.me:8443";
export const e2eSecret = process.env.QUICKDISH_E2E_SERVER_SECRET ?? "e2e-server-secret-at-least-24-characters";
