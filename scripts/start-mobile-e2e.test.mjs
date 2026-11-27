import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";

import {
  buildMobileCommands,
  buildMobileConfiguration,
  isPrivateIpv4,
  selectLanAddress,
  toNipIoDomain,
} from "./start-mobile-e2e.mjs";

const repositoryRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");

test("private IPv4 detection accepts only RFC 1918 addresses", () => {
  for (const address of ["10.0.0.8", "172.16.0.1", "172.31.255.254", "192.168.1.25"]) {
    assert.equal(isPrivateIpv4(address), true, address);
  }
  for (const address of ["127.0.0.1", "169.254.1.2", "172.32.0.1", "192.0.2.10", "8.8.8.8", "not-an-ip", "192.168.1.999"]) {
    assert.equal(isPrivateIpv4(address), false, address);
  }
});

test("nip.io domain embeds the selected LAN address", () => {
  assert.equal(toNipIoDomain("192.168.1.25"), "192-168-1-25.nip.io");
  assert.throws(() => toNipIoDomain("8.8.8.8"), /private IPv4/i);
});

test("automatic address selection prefers the physical Wi-Fi interface", () => {
  const candidates = [
    { name: "vEthernet (WSL)", address: "172.20.64.1" },
    { name: "Tailscale", address: "100.100.10.2" },
    { name: "Wi-Fi", address: "192.168.1.25" },
  ];
  assert.equal(selectLanAddress(undefined, candidates), "192.168.1.25");
});

test("an explicit address must be a private address assigned to this laptop", () => {
  const candidates = [
    { name: "Wi-Fi", address: "192.168.1.25" },
    { name: "Ethernet", address: "10.0.0.9" },
  ];
  assert.equal(selectLanAddress("10.0.0.9", candidates), "10.0.0.9");
  assert.throws(() => selectLanAddress("192.168.1.99", candidates), /not assigned/i);
  assert.throws(() => selectLanAddress("8.8.8.8", candidates), /private IPv4/i);
});

test("ambiguous physical interfaces require an explicit address", () => {
  const candidates = [
    { name: "Wi-Fi", address: "192.168.1.25" },
    { name: "Ethernet", address: "10.0.0.9" },
  ];
  assert.throws(() => selectLanAddress(undefined, candidates), /--address/i);
});

test("mobile configuration uses the LAN hostname for every public customer URL", () => {
  assert.deepEqual(buildMobileConfiguration("192.168.1.25", 9443), {
    address: "192.168.1.25",
    domain: "192-168-1-25.nip.io",
    port: 9443,
    customerHost: "order.192-168-1-25.nip.io",
    customerUrl: "https://order.192-168-1-25.nip.io:9443",
  });
});

test("LAN startup builds separately before Compose recreation", () => {
  assert.deepEqual(buildMobileCommands(true), [
    ["compose", "--profile", "e2e", "build"],
    ["compose", "--profile", "e2e", "up", "-d", "--wait"],
  ]);
  assert.deepEqual(buildMobileCommands(false), [
    ["compose", "--profile", "e2e", "up", "-d", "--wait"],
  ]);
});

test("the launcher explains its safe mobile setup without starting Docker", () => {
  const script = path.join(repositoryRoot, "scripts", "start-mobile-e2e.mjs");
  const result = spawnSync(process.execPath, [script, "--help"], { cwd: repositoryRoot, encoding: "utf8" });
  assert.equal(result.status, 0, result.stderr || result.stdout);
  assert.match(result.stdout, /--address/);
  assert.match(result.stdout, /Caddy CA/i);
  assert.match(result.stdout, /same (Wi-Fi|network)/i);
});

test("Compose resolves the mobile domain into customer and fake-checkout URLs", () => {
  const domain = "192-168-1-25.nip.io";
  const port = "9443";
  const baseUrl = `https://order.${domain}:${port}`;
  const result = spawnSync("docker", ["compose", "--profile", "e2e", "config", "--format", "json"], {
    cwd: repositoryRoot,
    encoding: "utf8",
    env: {
      ...process.env,
      E2E_DOMAIN: domain,
      E2E_HTTPS_PORT: port,
      E2E_CUSTOMER_BASE_URL: baseUrl,
      E2E_CADDY_BIND_ADDRESS: "192.168.1.25",
    },
  });
  assert.equal(result.status, 0, result.stderr || result.stdout);
  const config = JSON.parse(result.stdout);

  assert.equal(config.services["api-e2e"].environment.CUSTOMER_BASE_URL, baseUrl);
  assert.equal(config.services["api-e2e"].environment.QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL, `${baseUrl}/test-payments`);
  assert.equal(config.services["customer-e2e"].environment.QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL, `${baseUrl}/test-payments`);
  assert.equal(config.services["caddy-e2e"].environment.DOMAIN, domain);
  assert.equal(config.services["caddy-e2e"].ports[0].host_ip, "192.168.1.25");
});
