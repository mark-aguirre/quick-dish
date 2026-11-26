import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";

const files = execFileSync("git", ["ls-files"], { encoding: "utf8" }).trim().split(/\r?\n/).filter(Boolean);
const patterns = [
  [/sk_(?:test|live)_[A-Za-z0-9]{16,}/g, "PayMongo secret key"],
  [/whsec_[A-Za-z0-9]{16,}/g, "PayMongo webhook secret"],
  [/-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/g, "private key"],
];
const findings = [];
for (const file of files) {
  if (/(?:^|\/)(?:src\/test|test|tests)(?:\/|$)|\.test\.|\.fixture\./i.test(file)) continue;
  if (/\.(?:ttf|png|jpg|jpeg|webp|ico|lock)$/i.test(file)) continue;
  let text;
  try { text = readFileSync(file, "utf8"); } catch { continue; }
  for (const [pattern, name] of patterns) {
    pattern.lastIndex = 0;
    if (pattern.test(text)) findings.push(`${file}: ${name}`);
  }
}
if (findings.length) {
  console.error(findings.join("\n"));
  process.exit(1);
}
console.log(`Secret scan passed (${files.length} tracked files).`);
