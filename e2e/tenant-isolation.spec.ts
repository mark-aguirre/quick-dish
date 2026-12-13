import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { apiUrl, e2eSecret, fixture } from "./fixtures";

const PNG = readFileSync(join(process.cwd(), "apps", "customer-web", "public", "icons", "icon-192.png"));

test("tenant-owned catalog objects, images, and kitchen snapshots cannot cross tenants", async ({ request }) => {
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

  const upload = await request.post(`${apiUrl}/api/staff/v1/product-images`, {
    headers: { Authorization: `Bearer ${tenantB.token}` },
    multipart: { file: { name: "tenant-b.png", mimeType: "image/png", buffer: PNG } },
  });
  expect(upload.status()).toBe(201);
  const image = await upload.json() as { id: string };
  const ownedImage = await request.get(
    `${apiUrl}/api/public/v1/tables/${tenantB.scene}/product-images/${image.id}`,
  );
  expect(ownedImage.status()).toBe(200);
  const foreignImage = await request.get(
    `${apiUrl}/api/public/v1/tables/${tenantA.scene}/product-images/${image.id}`,
  );
  expect(foreignImage.status()).toBe(404);
});

test("a live kitchen stream never receives a foreign tenant order", async ({ request }) => {
  const { tenantA, tenantB } = fixture();
  const controller = new AbortController();
  const stream = await fetch(`${apiUrl}/api/staff/v1/kitchen/events`, {
    headers: { Authorization: `Bearer ${tenantA.token}` },
    signal: controller.signal,
  });
  expect(stream.status).toBe(200);
  const reader = stream.body!.getReader();
  const decoder = new TextDecoder();
  const initial = await readFor(reader, decoder, 2_000, "snapshot-required");
  expect(initial).toContain("snapshot-required");

  const menuResponse = await request.get(`${apiUrl}/api/public/v1/tables/${tenantB.scene}/menu`);
  expect(menuResponse.status()).toBe(200);
  const menu = await menuResponse.json() as {
    categories: Array<{ products: Array<{ id: string; modifierGroups: Array<{ options: Array<{ id: string }> }> }> }>;
  };
  const product = menu.categories.flatMap((category) => category.products)
    .find((item) => item.id === tenantB.productId)!;
  const optionId = product.modifierGroups[0]!.options[0]!.id;
  const checkout = await request.post(`${apiUrl}/api/public/v1/tables/${tenantB.scene}/checkout`, {
    data: {
      clientRequestId: randomUUID(),
      items: [{ productId: tenantB.productId, quantity: 1, modifierOptionIds: [optionId] }],
    },
  });
  expect([200, 201]).toContain(checkout.status());
  const started = await checkout.json() as { checkoutUrl: string; orderPublicId: string };
  const sessionId = new URL(started.checkoutUrl).pathname.split("/").at(-1)!;
  const completed = await request.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, {
    headers: { "X-E2E-Secret": e2eSecret },
  });
  expect(completed.status()).toBe(200);

  const received = await readFor(reader, decoder, 1_500);
  controller.abort();
  expect(received).not.toContain("event: order");
  expect(received).not.toContain(started.orderPublicId);
});

test("one restaurant's administrator cannot read or change another restaurant's team", async ({ request }) => {
  const { tenantA, tenantB } = fixture();
  const adminA = { Authorization: `Bearer ${tenantA.token}` };
  const adminB = { Authorization: `Bearer ${tenantB.token}` };

  const ownTeam = await request.get(`${apiUrl}/api/staff/v1/staff`, { headers: adminB });
  expect(ownTeam.status()).toBe(200);
  expect(await ownTeam.text()).not.toContain(tenantA.email);
  expect(await ownTeam.text()).not.toContain(tenantB.restaurantId);
  const memberOfB = ((await ownTeam.json()) as { items: Array<{ id: string }> }).items[0]!;

  const routes: Array<[string, string, unknown]> = [
    ["get", `/api/staff/v1/staff/${memberOfB.id}`, undefined],
    ["post", `/api/staff/v1/staff/${memberOfB.id}/invitation`, undefined],
    ["put", `/api/staff/v1/staff/${memberOfB.id}/roles`, { roles: ["KITCHEN"] }],
    ["post", `/api/staff/v1/staff/${memberOfB.id}/deactivate`, undefined],
    ["post", `/api/staff/v1/staff/${memberOfB.id}/reactivate`, undefined],
    ["post", `/api/staff/v1/staff/${memberOfB.id}/password-reset`, undefined],
  ];
  for (const [method, route, data] of routes) {
    const foreign = await request.fetch(`${apiUrl}${route}`, { method, headers: adminA, data });
    expect(foreign.status(), route).toBe(404);
    expect(await foreign.text(), route).not.toContain(tenantB.restaurantId);

    const anonymous = await request.fetch(`${apiUrl}${route}`, { method, data });
    expect(anonymous.status(), route).toBe(401);
  }
  expect((await request.get(`${apiUrl}/api/staff/v1/staff`)).status()).toBe(401);

  // Nothing tenant A tried touched tenant B's member.
  const unchanged = await request.get(`${apiUrl}/api/staff/v1/staff/${memberOfB.id}`, { headers: adminB });
  expect(unchanged.status()).toBe(200);
  expect(((await unchanged.json()) as { status: string }).status).toBe("ACTIVE");

  // An invitation names the restaurant the token came from, never one a body asks for.
  const invited = await request.post(`${apiUrl}/api/staff/v1/staff`, {
    headers: adminA,
    data: { email: `isolation-${Date.now().toString(36)}@quickdish.test`, displayName: "Isolation", roles: ["KITCHEN"] },
  });
  expect(invited.status(), await invited.text()).toBe(201);
  const created = await invited.json() as { id: string };
  expect((await request.get(`${apiUrl}/api/staff/v1/staff/${created.id}`, { headers: adminB })).status())
    .toBe(404);
  expect(await request.get(`${apiUrl}/api/staff/v1/staff`, { headers: adminB })
    .then((response) => response.text())).not.toContain(created.id);
});

test("guessed scene and order ids disclose nothing", async ({ request }) => {
  const scene = await request.get(`${apiUrl}/api/public/v1/tables/${"A".repeat(32)}/menu`);
  expect(scene.status()).toBe(404);
  const order = await request.get(`${apiUrl}/api/public/v1/orders/00000000-0000-4000-8000-000000000999`, {
    headers: { "X-Order-Token": "A".repeat(43) },
  });
  expect(order.status()).toBe(404);
});

async function readFor(
  reader: ReadableStreamDefaultReader<Uint8Array>,
  decoder: TextDecoder,
  timeout: number,
  until?: string,
): Promise<string> {
  const deadline = Date.now() + timeout;
  let text = "";
  while (Date.now() < deadline && (!until || !text.includes(until))) {
    const remaining = deadline - Date.now();
    const result = await Promise.race([
      reader.read().catch(() => ({ done: true, value: undefined })),
      new Promise<undefined>((resolve) => setTimeout(() => resolve(undefined), remaining)),
    ]);
    if (!result || result.done) break;
    text += decoder.decode(result.value, { stream: true });
  }
  return text;
}
