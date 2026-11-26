import { readFileSync } from "node:fs";
import { join } from "node:path";

export interface E2eFixture {
  tenantA: TenantFixture;
  tenantB: TenantFixture;
}

export interface TenantFixture {
  slug: string;
  email: string;
  password: string;
  token: string;
  restaurantId: string;
  categoryId: string;
  productId: string;
  tableId: string;
  scene: string;
}

export function fixture(): E2eFixture {
  return JSON.parse(readFileSync(join(process.cwd(), "e2e", ".state", "fixture.json"), "utf8")) as E2eFixture;
}

export const customerUrl = process.env.E2E_CUSTOMER_URL ?? "https://order.localtest.me:8443";
export const staffUrl = process.env.E2E_STAFF_URL ?? "https://app.localtest.me:8443";
