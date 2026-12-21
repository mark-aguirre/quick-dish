// Fails when the checked-in generated schema differs from what the OpenAPI contract produces.
// It generates into a temporary directory and never touches the checked-in file.
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const packageDir = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const contract = resolve(packageDir, "../../contracts/openapi/quickdish.yaml");
const checkedIn = resolve(packageDir, "src/generated/schema.d.ts");
const generatorPackage = createRequire(join(packageDir, "package.json")).resolve("openapi-typescript/package.json");
const generatorBin = join(dirname(generatorPackage), "bin/cli.js");

const normalize = (text) => text.replaceAll("\r\n", "\n");
const scratch = mkdtempSync(join(tmpdir(), "quickdish-api-"));
let status = 0;

try {
  const generated = join(scratch, "schema.d.ts");
  const run = spawnSync(process.execPath, [generatorBin, contract, "-o", generated], { encoding: "utf8" });
  if (run.status !== 0) {
    console.error(run.stderr || run.stdout);
    console.error("check:api could not generate the schema from the OpenAPI contract.");
    status = 1;
  } else if (normalize(readFileSync(generated, "utf8")) !== normalize(readFileSync(checkedIn, "utf8"))) {
    console.error("packages/api-client/src/generated/schema.d.ts is out of date with contracts/openapi/quickdish.yaml.");
    console.error("Run `pnpm generate:api` and commit the result.");
    status = 1;
  } else {
    console.log("Generated API schema matches contracts/openapi/quickdish.yaml.");
  }
} finally {
  rmSync(scratch, { recursive: true, force: true });
}

process.exit(status);
