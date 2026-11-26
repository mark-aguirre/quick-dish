import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";

const image = process.env.QUICKDISH_CADDY_IMAGE ?? "quickdish-caddy";
const expectedUser = "10001:10001";

const configuredUser = execFileSync(
  "docker",
  ["image", "inspect", image, "--format", "{{.Config.User}}"],
  { encoding: "utf8" },
).trim();
assert.equal(
  configuredUser,
  expectedUser,
  "Caddy image must declare the unprivileged runtime user",
);

const runtimeUser = execFileSync(
  "docker",
  ["run", "--rm", "--entrypoint", "id", image, "-u"],
  { encoding: "utf8" },
).trim();
assert.equal(runtimeUser, "10001", "Caddy container must run without root privileges");

console.log("Caddy image and runtime user verified as 10001:10001.");
