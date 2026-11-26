import { expect, test } from "@playwright/test";
import { fixture } from "./fixtures";

const apiUrl = process.env.E2E_API_URL ?? "http://127.0.0.1:18080";

test("tenant-owned catalog objects and kitchen streams cannot cross tenants", async ({ request }) => {
  const { tenantA, tenantB } = fixture();
  const foreignProduct = await request.get(`${apiUrl}/api/staff/v1/products/${tenantB.productId}`, {
    headers: { Authorization: `Bearer ${tenantA.token}` },
  });
  expect(foreignProduct.status()).toBe(404);
  const board = await request.get(`${apiUrl}/api/staff/v1/kitchen/orders`, {
    headers: { Authorization: `Bearer ${tenantA.token}` },
  });
  expect(board.status()).toBe(200);
  expect(await board.text()).not.toContain(tenantB.restaurantId);
});

test("guessed scene and order ids disclose nothing", async ({ request }) => {
  const scene = await request.get(`${apiUrl}/api/public/v1/tables/${"A".repeat(32)}/menu`);
  expect(scene.status()).toBe(404);
  const order = await request.get(`${apiUrl}/api/public/v1/orders/00000000-0000-4000-8000-000000000999`, {
    headers: { "X-Order-Token": "A".repeat(43) },
  });
  expect(order.status()).toBe(404);
});
