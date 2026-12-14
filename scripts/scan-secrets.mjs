import { execFileSync } from "node:child_process";
import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";

const generatedRoots = [
  "apps/customer-web/.next",
  "apps/staff-web/.next",
];
const binaryExtensions = new Set([
  ".gif",
  ".ico",
  ".jpeg",
  ".jpg",
  ".node",
  ".pdf",
  ".png",
  ".ttf",
  ".webp",
  ".woff",
  ".woff2",
  ".zip",
]);
const patterns = [
  [/sk_(?:test|live)_[A-Za-z0-9]{16,}/g, "PayMongo secret key"],
  [/whsec_[A-Za-z0-9]{16,}/g, "PayMongo webhook secret"],
  [/-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/g, "private key"],
];
const allowedFakeFixtures = new Set([
  fixture("e2e/restaurant-settings.spec.ts", secretKey("test", "E2eSettingsSecretKey0001")),
  fixture("services/api/src/test/java/ph/quickdish/api/common/crypto/AesGcmCredentialCipherTest.java", secretKey("test", "ExampleSecretValue1234567890")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/AbstractActiveEnvironmentWebhookIT.java", secretKey("live", "CasaLiveSecretKey000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/AbstractActiveEnvironmentWebhookIT.java", secretKey("test", "CasaTestSecretKey0000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PaymentCheckoutIT.java", secretKey("test", "CasaAzulSecretKey000000002")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PaymentCheckoutIT.java", secretKey("test", "CasaVerdeSecretKey00000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PaymentCheckoutIT.java", webhookSecret("WebhookSecretMarker9")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoGatewayTest.java", secretKey("live", "CCCCCCCCCCCCCCCCCCCCCCCC")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoGatewayTest.java", secretKey("test", "AAAAAAAAAAAAAAAAAAAAAAAAAAAA")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoGatewayTest.java", secretKey("test", "BBBBBBBBBBBBBBBBBBBBBBBBBBBB")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoWebhookIT.java", secretKey("live", "CasaLiveSecretKey000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoWebhookIT.java", secretKey("test", "AzulTestSecretKey0000002")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoWebhookIT.java", secretKey("test", "CasaTestSecretKey0000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/PayMongoWebhookSchedulingIT.java", secretKey("test", "SchedulingKey000000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/ProviderIdsTest.java", secretKey("live", "0123456789abcdef")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/ProviderRefundTest.java", secretKey("test", "AAAAAAAAAAAAAAAAAAAAAAAAAAAA")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/RefundFailureClassificationTest.java", secretKey("test", "AAAAAAAAAAAAAAAAAAAAAAAAAAAA")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/RefundWebhookIT.java", secretKey("test", "AzulRefundKey00000000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/payment/RefundWebhookIT.java", secretKey("test", "CasaRefundKey00000000001")),
  fixture("services/api/src/test/java/ph/quickdish/api/tenant/RestaurantProvisioningIT.java", secretKey("live", "LiveSecretKey0123456789")),
  fixture("services/api/src/test/java/ph/quickdish/api/tenant/RestaurantProvisioningIT.java", secretKey("live", "WrongEnvironmentKey0123")),
  fixture("services/api/src/test/java/ph/quickdish/api/tenant/RestaurantProvisioningIT.java", secretKey("test", "AbCdEf0123456789SecretKey")),
  fixture("services/api/src/test/java/ph/quickdish/api/tenant/RestaurantProvisioningIT.java", secretKey("test", "RotatedSecretKey0123456")),
  fixture("services/api/src/test/java/ph/quickdish/api/tenant/RestaurantSettingsIT.java", secretKey("test", "CasaVerdeSecretKey00000001")),
]);

function secretKey(environment, value) {
  return `sk_${environment}_${value}`;
}

function webhookSecret(value) {
  return `whsec_${value}`;
}

function normalize(file) {
  return file.split(path.sep).join("/");
}

function fixture(file, value) {
  return `${file}\0${value}`;
}

function generatedFiles(root) {
  const files = [];
  let entries;
  try {
    entries = readdirSync(root, { withFileTypes: true });
  } catch {
    return files;
  }
  for (const entry of entries) {
    const file = path.join(root, entry.name);
    if (entry.isDirectory()) files.push(...generatedFiles(file));
    else if (entry.isFile()) files.push(normalize(file));
  }
  return files;
}

const trackedFiles = execFileSync("git", ["ls-files", "-z"], {
  encoding: "utf8",
}).split("\0").filter(Boolean).map(normalize);
const files = new Set(trackedFiles);
for (const root of generatedRoots) {
  for (const file of generatedFiles(root)) files.add(file);
}

const findings = [];
let scannedFiles = 0;
for (const file of files) {
  if (binaryExtensions.has(path.extname(file).toLowerCase())) continue;
  let bytes;
  try {
    bytes = readFileSync(file);
  } catch {
    continue;
  }
  if (bytes.includes(0)) continue;
  scannedFiles += 1;
  const text = bytes.toString("utf8");
  for (const [pattern, name] of patterns) {
    for (const match of text.matchAll(pattern)) {
      if (!allowedFakeFixtures.has(fixture(file, match[0]))) {
        findings.push(`${file}: ${name}`);
      }
    }
  }
}

if (findings.length) {
  console.error(findings.join("\n"));
  process.exit(1);
}
console.log(`Secret scan passed (${scannedFiles} files scanned).`);
