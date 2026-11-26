import assert from "node:assert/strict";
import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import test from "node:test";

const scanner = path.resolve(import.meta.dirname, "scan-secrets.mjs");

function write(root, relativePath, content) {
  const target = path.join(root, relativePath);
  mkdirSync(path.dirname(target), { recursive: true });
  writeFileSync(target, content, "utf8");
}

function withRepository(files, ignoredFiles, run) {
  const root = mkdtempSync(path.join(tmpdir(), "quickdish-secret-scan-"));
  try {
    execFileSync("git", ["init", "--quiet"], { cwd: root });
    write(root, ".gitignore", "**/.next\n");
    for (const [file, content] of Object.entries(files)) write(root, file, content);
    execFileSync("git", ["add", "."], { cwd: root });
    for (const [file, content] of Object.entries(ignoredFiles)) write(root, file, content);
    run(root);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

function scan(root) {
  return spawnSync(process.execPath, [scanner], {
    cwd: root,
    encoding: "utf8",
  });
}

test("rejects a secret-shaped value in tracked test source", () => {
  const secret = "sk_live_" + "A".repeat(24);
  withRepository(
    { "services/api/src/test/example.test.js": `const key = "${secret}";\n` },
    {},
    (root) => {
      const result = scan(root);
      assert.equal(result.status, 1);
      assert.match(result.stderr, /example\.test\.js: PayMongo secret key/);
    },
  );
});

test("rejects a secret-shaped value in generated Next artifacts", () => {
  const secret = "whsec_" + "B".repeat(24);
  withRepository(
    { "README.md": "fixture repository\n" },
    { "apps/customer-web/.next/static/chunks/app.js": `const key = "${secret}";\n` },
    (root) => {
      const result = scan(root);
      assert.equal(result.status, 1);
      assert.match(result.stderr, /\.next\/static\/chunks\/app\.js: PayMongo webhook secret/);
    },
  );
});

test("allows only an exact known fake fixture and reports scanned files", () => {
  const fakeSecret = "sk_test_" + "ExampleSecretValue1234567890";
  withRepository(
    {
      "services/api/src/test/java/ph/quickdish/api/common/crypto/AesGcmCredentialCipherTest.java":
        `private static final String SECRET = "${fakeSecret}";\n`,
    },
    {},
    (root) => {
      const result = scan(root);
      assert.equal(result.status, 0, result.stderr);
      assert.match(result.stdout, /Secret scan passed \(2 files scanned\)\./);
    },
  );
});
