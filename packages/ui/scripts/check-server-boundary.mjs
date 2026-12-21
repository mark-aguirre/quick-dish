// Builds each Next app with the Server Component fixture route enabled and checks the prerendered HTML.
// A Button imported from @quickdish/ui must render from a Server Component without the
// "Event handlers cannot be passed to Client Component props" error.
import { spawnSync } from "node:child_process";
import { existsSync, readFileSync, rmSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "../../..");
const apps = ["customer-web", "staff-web"];
const failures = [];

for (const app of apps) {
  const appDir = join(root, "apps", app);
  const nextBin = createRequire(join(appDir, "package.json")).resolve("next/dist/bin/next");
  const distDir = join(appDir, ".next-boundary");
  rmSync(distDir, { recursive: true, force: true });

  console.log(`[ui-boundary] building ${app}`);
  const build = spawnSync(process.execPath, [nextBin, "build"], {
    cwd: appDir,
    env: { ...process.env, QD_UI_BOUNDARY_FIXTURE: "1" },
    stdio: "inherit",
  });
  if (build.status !== 0) {
    failures.push(`${app}: next build exited with ${build.status ?? build.signal}`);
    continue;
  }

  const htmlPath = join(distDir, "server", "app", "ui-boundary.html");
  const html = existsSync(htmlPath) ? readFileSync(htmlPath, "utf8") : "";
  if (!/<button[^>]*class="[^"]*qd-button[^"]*"[^>]*>(?:<[^>]+>)*Boundary check/.test(html)) {
    failures.push(`${app}: ${htmlPath} does not contain the server-rendered Button`);
  }
  rmSync(distDir, { recursive: true, force: true });
}

if (failures.length > 0) {
  console.error(failures.map((failure) => `[ui-boundary] ${failure}`).join("\n"));
  process.exit(1);
}
console.log("[ui-boundary] Button renders from Server Components in both apps.");