import { mkdirSync } from "node:fs";
import { chromium, type FullConfig } from "@playwright/test";
import { creds, STATE_FILE } from "./helpers";

export default async function globalSetup(config: FullConfig): Promise<void> {
  const baseURL = config.projects[0].use.baseURL as string;
  mkdirSync("e2e-live/.state", { recursive: true });
  const browser = await chromium.launch();
  const page = await browser.newPage({ baseURL });
  await page.goto("/login");
  await page.getByLabel("Restaurant code").fill(creds().code);
  await page.getByLabel("Email").fill(creds().email);
  await page.getByLabel("Password").fill(creds().password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await page.waitForURL((u) => !u.pathname.startsWith("/login"));
  await page.context().storageState({ path: STATE_FILE });
  await browser.close();
}
