#!/usr/bin/env node

import { spawnSync } from "node:child_process";
import { X509Certificate } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, rmSync } from "node:fs";
import { networkInterfaces } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const scriptPath = fileURLToPath(import.meta.url);
const repositoryRoot = path.resolve(path.dirname(scriptPath), "..");
const DEFAULT_HTTPS_PORT = 8443;
const VIRTUAL_INTERFACE = /(docker|hyper-v|loopback|podman|tailscale|utun|vethernet|virtualbox|vmware|wsl)/i;
const PHYSICAL_INTERFACE = /(^|[^a-z])(en\d+|eth\d*|ethernet|wi-?fi|wireless|wlan)([^a-z]|$)/i;

function parseIpv4(address) {
  if (typeof address !== "string") return null;
  const parts = address.split(".");
  if (parts.length !== 4) return null;
  const octets = [];
  for (const part of parts) {
    if (!/^(0|[1-9]\d{0,2})$/.test(part)) return null;
    const octet = Number(part);
    if (octet > 255) return null;
    octets.push(octet);
  }
  return octets;
}

export function isPrivateIpv4(address) {
  const octets = parseIpv4(address);
  if (octets === null) return false;
  const [first, second] = octets;
  return first === 10 || (first === 172 && second >= 16 && second <= 31) || (first === 192 && second === 168);
}

export function toNipIoDomain(address) {
  if (!isPrivateIpv4(address)) {
    throw new Error(`Mobile E2E requires a private IPv4 address; received '${address}'.`);
  }
  return `${address.replaceAll(".", "-")}.nip.io`;
}

export function listLanCandidates(interfaces = networkInterfaces()) {
  const candidates = [];
  const seen = new Set();
  for (const [name, entries] of Object.entries(interfaces)) {
    for (const entry of entries ?? []) {
      const isIpv4 = entry.family === "IPv4" || entry.family === 4;
      if (!isIpv4 || entry.internal || !isPrivateIpv4(entry.address) || seen.has(entry.address)) continue;
      candidates.push({ name, address: entry.address });
      seen.add(entry.address);
    }
  }
  return candidates;
}

export function selectLanAddress(requestedAddress, candidates) {
  const available = candidates.filter(({ address }) => isPrivateIpv4(address));
  if (requestedAddress !== undefined) {
    if (!isPrivateIpv4(requestedAddress)) {
      throw new Error(`--address must be a private IPv4 address; received '${requestedAddress}'.`);
    }
    if (!available.some(({ address }) => address === requestedAddress)) {
      throw new Error(`Address ${requestedAddress} is not assigned to this laptop.`);
    }
    return requestedAddress;
  }

  const physical = available.filter(({ name }) => !VIRTUAL_INTERFACE.test(name) && PHYSICAL_INTERFACE.test(name));
  if (physical.length === 1) return physical[0].address;

  const nonVirtual = available.filter(({ name }) => !VIRTUAL_INTERFACE.test(name));
  if (physical.length === 0 && nonVirtual.length === 1) return nonVirtual[0].address;

  if (available.length === 0) {
    throw new Error("No private LAN IPv4 address was found. Connect the laptop to the same Wi-Fi as the phone and retry.");
  }
  const choices = (physical.length > 0 ? physical : nonVirtual.length > 0 ? nonVirtual : available)
    .map(({ name, address }) => `${name}: ${address}`)
    .join(", ");
  throw new Error(`More than one LAN address is available (${choices}). Retry with --address <IPv4>.`);
}

export function buildMobileConfiguration(address, port = DEFAULT_HTTPS_PORT) {
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`--port must be an integer from 1 through 65535; received '${port}'.`);
  }
  const domain = toNipIoDomain(address);
  const customerHost = `order.${domain}`;
  return {
    address,
    domain,
    port,
    customerHost,
    customerUrl: `https://${customerHost}:${port}`,
  };
}

export function buildMobileCommands(build) {
  const commands = [];
  if (build) commands.push(["compose", "--profile", "e2e", "build"]);
  commands.push(["compose", "--profile", "e2e", "up", "-d", "--wait"]);
  return commands;
}

function printHelp() {
  console.log(`Start QuickDish's HTTPS E2E environment for a phone on the same Wi-Fi or local network.

Usage:
  node scripts/start-mobile-e2e.mjs [--address <private-ip>] [--port <port>] [--no-build]

Options:
  --address <private-ip>  Laptop Wi-Fi/Ethernet IPv4 address. Auto-detected when unambiguous.
  --port <port>           HTTPS host port (default: ${DEFAULT_HTTPS_PORT}).
  --no-build              Reuse the existing Compose images.
  --help                  Show this help.

The launcher keeps API and data services private, publishes only Caddy, and exports the
Caddy CA certificate that the phone must trust for this local HTTPS environment.`);
}

function parseArguments(args) {
  const options = { address: undefined, port: DEFAULT_HTTPS_PORT, build: true, help: false };
  for (let index = 0; index < args.length; index += 1) {
    const argument = args[index];
    if (argument === "--help" || argument === "-h") {
      options.help = true;
    } else if (argument === "--no-build") {
      options.build = false;
    } else if (argument === "--address") {
      options.address = args[++index];
      if (options.address === undefined) throw new Error("--address requires a value.");
    } else if (argument.startsWith("--address=")) {
      options.address = argument.slice("--address=".length);
    } else if (argument === "--port") {
      const rawPort = args[++index];
      if (rawPort === undefined) throw new Error("--port requires a value.");
      options.port = Number(rawPort);
    } else if (argument.startsWith("--port=")) {
      options.port = Number(argument.slice("--port=".length));
    } else {
      throw new Error(`Unknown option '${argument}'. Run with --help for usage.`);
    }
  }
  return options;
}

function runDocker(arguments_, environment) {
  const result = spawnSync("docker", arguments_, {
    cwd: repositoryRoot,
    env: environment,
    stdio: "inherit",
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    throw new Error(`docker ${arguments_.join(" ")} exited with status ${result.status}.`);
  }
}

function exportCaddyRoot(environment) {
  const relativeDirectory = path.join(".data", "mobile-e2e");
  const relativeCertificate = path.join(relativeDirectory, "caddy-root.crt");
  const absoluteCertificate = path.join(repositoryRoot, relativeCertificate);
  mkdirSync(path.dirname(absoluteCertificate), { recursive: true });
  rmSync(absoluteCertificate, { force: true });
  runDocker(
    ["compose", "--profile", "e2e", "cp", "caddy-e2e:/data/caddy/pki/authorities/local/root.crt", relativeCertificate],
    environment,
  );
  if (!existsSync(absoluteCertificate)) {
    throw new Error("Caddy started, but its local CA certificate could not be exported.");
  }
  return absoluteCertificate;
}

function printReady(configuration, certificatePath) {
  const certificate = new X509Certificate(readFileSync(certificatePath));
  console.log(`
QuickDish mobile E2E is ready.

Customer URL: ${configuration.customerUrl}
Caddy CA:     ${certificatePath}
CA SHA-256:   ${certificate.fingerprint256}

Next:
1. Transfer caddy-root.crt to the phone.
2. Install it as a trusted CA certificate. On iPhone, also enable full trust under
   Settings > General > About > Certificate Trust Settings.
3. Keep the phone on the same Wi-Fi as this laptop, then open the Customer URL.
4. Remove the CA from the phone when testing is finished.

If the phone cannot connect, allow inbound TCP ${configuration.port} for Private networks
in Windows Firewall. Do not expose this local-e2e environment to the public internet.`);
}

async function main() {
  const options = parseArguments(process.argv.slice(2));
  if (options.help) {
    printHelp();
    return;
  }

  const address = selectLanAddress(options.address, listLanCandidates());
  const configuration = buildMobileConfiguration(address, options.port);
  const environment = {
    ...process.env,
    E2E_DOMAIN: configuration.domain,
    E2E_HTTPS_PORT: String(configuration.port),
    E2E_CUSTOMER_BASE_URL: configuration.customerUrl,
    E2E_CADDY_BIND_ADDRESS: configuration.address,
  };
  console.log(`Starting QuickDish for ${configuration.customerUrl} ...`);
  for (const command of buildMobileCommands(options.build)) {
    runDocker(command, environment);
  }
  const certificatePath = exportCaddyRoot(environment);
  printReady(configuration, certificatePath);
}

const invokedPath = process.argv[1] ? path.resolve(process.argv[1]) : "";
if (invokedPath === scriptPath) {
  main().catch((error) => {
    console.error(`Mobile E2E setup failed: ${error instanceof Error ? error.message : String(error)}`);
    process.exitCode = 1;
  });
}
