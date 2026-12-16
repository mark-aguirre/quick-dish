import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import process from "node:process";

const root = path.resolve(import.meta.dirname, "..");
const operatorKey = "compose-check-operator-key-at-least-32-characters";
const environment = { ...process.env, QUICKDISH_OPERATOR_KEY: operatorKey };
delete environment.E2E_HTTPS_PORT;
delete environment.HTTPS_PORT;
delete environment.PRODUCTION_HTTPS_PORT;
delete environment.QUICKDISH_PAYMENT_ENVIRONMENT;
delete environment.QUICKDISH_MAIL_SENDER;

function renderCompose(profile, envFile = ".env.example") {
  const output = execFileSync(
    "docker",
    [
      "compose",
      "--env-file",
      envFile,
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

const temporaryDirectory = mkdtempSync(path.join(tmpdir(), "quickdish-compose-"));
const emptyEnvironmentFile = path.join(temporaryDirectory, ".env");
writeFileSync(emptyEnvironmentFile, "", "utf8");
try {
  const productionWithoutPaymentMode = renderCompose(
    "production",
    emptyEnvironmentFile,
  );
  assert.equal(
    productionWithoutPaymentMode.services.api.environment
      .QUICKDISH_PAYMENT_ENVIRONMENT,
    "",
    "production API must preserve an omitted payment environment so startup fails closed",
  );
  assert.equal(
    productionWithoutPaymentMode.services.api.environment.QUICKDISH_MAIL_SENDER,
    "",
    "production API must preserve an omitted mail sender so startup fails closed instead of silently dropping invitations",
  );
  assert.equal(
    productionWithoutPaymentMode.services.api.environment
      .QUICKDISH_MAIL_RESEND_API_KEY,
    "",
    "the Resend API key must come from the environment or the secret store, never from a default baked into Compose",
  );
} finally {
  rmSync(temporaryDirectory, { recursive: true, force: true });
}

const e2e = renderCompose("e2e");
assert.equal(
  e2e.services["api-e2e"].environment.QUICKDISH_PAYMENT_ENVIRONMENT,
  "TEST",
  "E2E API must select TEST explicitly without supplying a production default",
);
assert.equal(
  e2e.services["api-e2e"].environment.QUICKDISH_MAIL_SENDER,
  "capture",
  "E2E API must capture mail in memory so the suite can read a real invitation link",
);
assert.equal(
  publishedHttpsPort(e2e.services["caddy-e2e"]),
  "8443",
  "E2E Caddy must keep its separate host port 8443 default",
);

console.log("Production Compose HTTPS and private operator configuration verified.");
