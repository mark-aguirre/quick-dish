import assert from "node:assert/strict";
import { access, readFile } from "node:fs/promises";
import path from "node:path";
import process from "node:process";

const root = path.resolve(import.meta.dirname, "..");
const workspaceFile = path.join(root, "pnpm-workspace.yaml");
const expectedProjects = [
  "apps/customer-web",
  "apps/staff-web",
  "packages/api-client",
  "packages/ui",
];

const workspace = await readFile(workspaceFile, "utf8");
const configuredProjects = workspace
  .split(/\r?\n/u)
  .map((line) => line.match(/^\s*-\s*["']?([^"'#]+?)["']?\s*$/u)?.[1]?.trim())
  .filter(Boolean);

for (const project of expectedProjects) {
  assert.ok(
    configuredProjects.includes(project),
    `${project} must be listed in pnpm-workspace.yaml`,
  );
  await access(path.join(root, project, "package.json"));
}

console.log(`Workspace verified: ${expectedProjects.length} projects configured.`);
