import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";

import {
  buildTailscaleConfiguration,
  buildTailscaleCommands,
  normalizeTailscaleDnsName,
} from "./start-tailscale-e2e.mjs";

const repositoryRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");

test("Tailscale DNS names are normalized and restricted to ts.net", () => {
  assert.equal(normalizeTailscaleDnsName("quickdish-device.example-tailnet.ts.net."), "quickdish-device.example-tailnet.ts.net");
  assert.throws(() => normalizeTailscaleDnsName("quickdish-device.example-tailnet.ts.net.evil.example"), /ts\.net/i);
  assert.throws(() => normalizeTailscaleDnsName("example.com"), /ts\.net/i);
});

test("Tailscale configuration uses trusted HTTPS and loopback-only backend ports", () => {
  assert.deepEqual(buildTailscaleConfiguration("quickdish-device.example-tailnet.ts.net.", 13000), {
    customerHost: "quickdish-device.example-tailnet.ts.net",
    customerPort: 13000,
    customerUrl: "https://quickdish-device.example-tailnet.ts.net",
    loopbackTarget: "http://127.0.0.1:13000",
    staffPort: 13001,
    staffHttpsPort: 8444,
    staffUrl: "https://quickdish-device.example-tailnet.ts.net:8444",
    staffLoopbackTarget: "http://127.0.0.1:13001",
  });
  assert.throws(() => buildTailscaleConfiguration("quickdish-device.example-tailnet.ts.net", 70000), /1 through 65535/);
});

test("Tailscale startup builds separately before Compose recreation", () => {
  const configuration = buildTailscaleConfiguration("quickdish-device.example-tailnet.ts.net", 13000);
  assert.deepEqual(buildTailscaleCommands(configuration, true), [
    { command: "docker", args: ["compose", "--profile", "e2e", "build"] },
    { command: "docker", args: ["compose", "--profile", "e2e", "up", "-d", "--wait"] },
    { command: "tailscale", args: ["serve", "--bg", "--yes", "--https=443", "http://127.0.0.1:13000"] },
    { command: "tailscale", args: ["serve", "--bg", "--yes", "--https=8444", "http://127.0.0.1:13001"] },
  ]);
  assert.deepEqual(buildTailscaleCommands(configuration, false), [
    { command: "docker", args: ["compose", "--profile", "e2e", "up", "-d", "--wait"] },
    { command: "tailscale", args: ["serve", "--bg", "--yes", "--https=443", "http://127.0.0.1:13000"] },
    { command: "tailscale", args: ["serve", "--bg", "--yes", "--https=8444", "http://127.0.0.1:13001"] },
  ]);
});

test("the Tailscale launcher documents private exposure and cleanup", () => {
  const script = path.join(repositoryRoot, "scripts", "start-tailscale-e2e.mjs");
  const result = spawnSync(process.execPath, [script, "--help"], { cwd: repositoryRoot, encoding: "utf8" });
  assert.equal(result.status, 0, result.stderr || result.stdout);
  assert.match(result.stdout, /private tailnet/i);
  assert.match(result.stdout, /--no-build/);
  assert.match(result.stdout, /serve --https=443 off/i);
  assert.match(result.stdout, /serve --https=8444 off/i);
  assert.match(result.stdout, /staff/i);
});

test("Compose sends all customer-facing E2E URLs through Tailscale Serve", () => {
  const customerUrl = "https://quickdish-device.example-tailnet.ts.net";
  const result = spawnSync("docker", ["compose", "--profile", "e2e", "config", "--format", "json"], {
    cwd: repositoryRoot,
    encoding: "utf8",
    env: { ...process.env, E2E_CUSTOMER_BASE_URL: customerUrl, CUSTOMER_E2E_PORT: "13000", STAFF_E2E_PORT: "13001" },
  });
  assert.equal(result.status, 0, result.stderr || result.stdout);
  const config = JSON.parse(result.stdout);

  assert.equal(config.services["api-e2e"].environment.CUSTOMER_BASE_URL, customerUrl);
  assert.equal(config.services["api-e2e"].environment.QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL, `${customerUrl}/test-payments`);
  assert.equal(config.services["customer-e2e"].environment.QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL, `${customerUrl}/test-payments`);
  assert.equal(config.services["customer-e2e"].ports[0].host_ip, "127.0.0.1");
  assert.equal(config.services["customer-e2e"].ports[0].published, "13000");
  assert.equal(config.services["customer-e2e"].ports[0].target, 3000);
  assert.equal(config.services["staff-e2e"].ports[0].host_ip, "127.0.0.1");
  assert.equal(config.services["staff-e2e"].ports[0].published, "13001");
  assert.equal(config.services["staff-e2e"].ports[0].target, 3000);
  for (const service of ["api-e2e", "postgres-e2e", "storage-e2e", "caddy-e2e"]) {
    assert.equal(config.services[service].ports[0].host_ip, "127.0.0.1", service);
  }
});
