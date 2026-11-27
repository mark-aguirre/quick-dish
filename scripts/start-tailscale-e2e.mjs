#!/usr/bin/env node

import { spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";

const scriptPath = fileURLToPath(import.meta.url);
const repositoryRoot = path.resolve(path.dirname(scriptPath), "..");
const DEFAULT_CUSTOMER_PORT = 13000;
const DEFAULT_STAFF_PORT = 13001;
const DEFAULT_STAFF_HTTPS_PORT = 8444;
const TAILSCALE_DNS_NAME = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.){2,}ts\.net$/i;

export function normalizeTailscaleDnsName(value) {
  if (typeof value !== "string") throw new Error("Tailscale did not report a ts.net DNS name.");
  const hostname = value.trim().replace(/\.$/, "").toLowerCase();
  if (!TAILSCALE_DNS_NAME.test(hostname)) {
    throw new Error(`Tailscale DNS name must be a device hostname under ts.net; received '${value}'.`);
  }
  return hostname;
}

export function buildTailscaleConfiguration(
  dnsName,
  customerPort = DEFAULT_CUSTOMER_PORT,
  staffPort = DEFAULT_STAFF_PORT,
  staffHttpsPort = DEFAULT_STAFF_HTTPS_PORT,
) {
  for (const [name, port] of [["--customer-port", customerPort], ["staff backend port", staffPort], ["staff HTTPS port", staffHttpsPort]]) {
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      throw new Error(`${name} must be an integer from 1 through 65535; received '${port}'.`);
    }
  }
  const customerHost = normalizeTailscaleDnsName(dnsName);
  return {
    customerHost,
    customerPort,
    customerUrl: `https://${customerHost}`,
    loopbackTarget: `http://127.0.0.1:${customerPort}`,
    staffPort,
    staffHttpsPort,
    staffUrl: `https://${customerHost}:${staffHttpsPort}`,
    staffLoopbackTarget: `http://127.0.0.1:${staffPort}`,
  };
}

export function buildTailscaleCommands(configuration, build) {
  const commands = [];
  if (build) {
    commands.push({ command: "docker", args: ["compose", "--profile", "e2e", "build"] });
  }
  commands.push({ command: "docker", args: ["compose", "--profile", "e2e", "up", "-d", "--wait"] });
  commands.push({
    command: "tailscale",
    args: ["serve", "--bg", "--yes", "--https=443", configuration.loopbackTarget],
  });
  commands.push({
    command: "tailscale",
    args: ["serve", "--bg", "--yes", `--https=${configuration.staffHttpsPort}`, configuration.staffLoopbackTarget],
  });
  return commands;
}

function printHelp() {
  console.log(`Start QuickDish for a phone through trusted HTTPS on the private tailnet.

Usage:
  node scripts/start-tailscale-e2e.mjs [--customer-port <port>] [--no-build]

Options:
  --customer-port <port>  Loopback-only customer container port (default: ${DEFAULT_CUSTOMER_PORT}).
  --no-build              Reuse the existing Compose images.
  --help                  Show this help.

Tailscale Serve exposes the customer app on HTTPS 443 and the staff console on HTTPS ${DEFAULT_STAFF_HTTPS_PORT}
only to devices authorized on this tailnet. The API, PostgreSQL, and object storage remain private.
To remove the shares later, run:
  tailscale serve --https=443 off
  tailscale serve --https=${DEFAULT_STAFF_HTTPS_PORT} off`);
}

function parseArguments(args) {
  const options = { customerPort: DEFAULT_CUSTOMER_PORT, build: true, help: false };
  for (let index = 0; index < args.length; index += 1) {
    const argument = args[index];
    if (argument === "--help" || argument === "-h") {
      options.help = true;
    } else if (argument === "--no-build") {
      options.build = false;
    } else if (argument === "--customer-port") {
      const rawPort = args[++index];
      if (rawPort === undefined) throw new Error("--customer-port requires a value.");
      options.customerPort = Number(rawPort);
    } else if (argument.startsWith("--customer-port=")) {
      options.customerPort = Number(argument.slice("--customer-port=".length));
    } else {
      throw new Error(`Unknown option '${argument}'. Run with --help for usage.`);
    }
  }
  return options;
}

function captureJson(command, args) {
  const result = spawnSync(command, args, {
    cwd: repositoryRoot,
    encoding: "utf8",
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    throw new Error(`${command} ${args.join(" ")} failed: ${(result.stderr || result.stdout).trim()}`);
  }
  try {
    return JSON.parse(result.stdout);
  } catch {
    throw new Error(`${command} ${args.join(" ")} did not return valid JSON.`);
  }
}

function readTailscaleDnsName() {
  const status = captureJson("tailscale", ["status", "--json"]);
  if (status.BackendState !== "Running") {
    throw new Error(`Tailscale must be connected; current state is '${status.BackendState ?? "unknown"}'.`);
  }
  return normalizeTailscaleDnsName(status.Self?.DNSName);
}

function runCommand(command, args, environment) {
  const result = spawnSync(command, args, {
    cwd: repositoryRoot,
    env: environment,
    stdio: "inherit",
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    throw new Error(`${command} ${args.join(" ")} exited with status ${result.status}.`);
  }
}

function printReady(configuration) {
  console.log(`
QuickDish is available privately through Tailscale.

Customer URL: ${configuration.customerUrl}
Staff URL:    ${configuration.staffUrl}
Customer backend: ${configuration.loopbackTarget} (loopback only)
Staff backend:    ${configuration.staffLoopbackTarget} (loopback only)

Open either URL on a connected device. No development CA installation is required.
When testing is finished, remove the tailnet shares with:
  tailscale serve --https=443 off
  tailscale serve --https=${configuration.staffHttpsPort} off`);
}

async function main() {
  const options = parseArguments(process.argv.slice(2));
  if (options.help) {
    printHelp();
    return;
  }

  const configuration = buildTailscaleConfiguration(readTailscaleDnsName(), options.customerPort);
  const environment = {
    ...process.env,
    E2E_CUSTOMER_BASE_URL: configuration.customerUrl,
    CUSTOMER_E2E_PORT: String(configuration.customerPort),
    STAFF_E2E_PORT: String(configuration.staffPort),
  };

  console.log(`Starting QuickDish for ${configuration.customerUrl} ...`);
  for (const { command, args } of buildTailscaleCommands(configuration, options.build)) {
    runCommand(command, args, environment);
  }
  printReady(configuration);
}

const invokedPath = process.argv[1] ? path.resolve(process.argv[1]) : "";
if (invokedPath === scriptPath) {
  main().catch((error) => {
    console.error(`Tailscale E2E setup failed: ${error instanceof Error ? error.message : String(error)}`);
    process.exitCode = 1;
  });
}
