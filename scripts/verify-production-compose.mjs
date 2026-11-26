import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import path from "node:path";
import process from "node:process";

const root = path.resolve(import.meta.dirname, "..");
const operatorKey = "compose-check-operator-key-at-least-32-characters";
const environment = { ...process.env, QUICKDISH_OPERATOR_KEY: operatorKey };
delete environment.E2E_HTTPS_PORT;
delete environment.HTTPS_PORT;
delete environment.PRODUCTION_HTTPS_PORT;

function renderCompose(profile) {
  const output = execFileSync(
    "docker",
    [
      "compose",
      "--env-file",
      ".env.example",
      "--profile",
      profile,
      "config",
      "--format",
      "json",
    ],
    { cwd: root, encoding: "utf8", env: environment },
  );
  return JSON.parse(output);
}

function publishedHttpsPort(service) {
  return service.ports.find(
    (port) => port.target === 443 && port.protocol === "tcp",
  )?.published;
}

const production = renderCompose("production");
assert.equal(
  publishedHttpsPort(production.services.caddy),
  "443",
  "production Caddy must publish standard HTTPS on host port 443 by default",
);
assert.equal(
  production.services.api.environment.QUICKDISH_OPERATOR_KEY,
  operatorKey,
  "production API must receive an explicitly configured operator key",
);

const e2e = renderCompose("e2e");
assert.equal(
  publishedHttpsPort(e2e.services["caddy-e2e"]),
  "8443",
  "E2E Caddy must keep its separate host port 8443 default",
);

console.log("Production Compose HTTPS and private operator configuration verified.");
