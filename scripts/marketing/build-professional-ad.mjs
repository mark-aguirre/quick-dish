// Build the polished 30-second QuickDish vertical ad.
//
//   node scripts/marketing/build-professional-ad.mjs [footage-folder]
//
// The result is a visual master. It intentionally does not invent a real wallet
// payment or add unlicensed audio. Add licensed voiceover/music in the editor.
import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";

const ROOT = process.cwd();
const OUTPUT_NAME = "quickdish-professional-ad.mp4";
const WIDTH = 1080;
const HEIGHT = 1920;
const FPS = 30;
const GREEN = "0x07594A";
const DARK = "0x03483D";
const CREAM = "0xFFFDF5";
const YELLOW = "0xFFD966";
const FONT = "C\\:/Windows/Fonts/arialbd.ttf";

export function buildScenePlan() {
  return [
    { name: "hook", duration: 3 },
    { name: "customer", duration: 9 },
    { name: "kitchen", duration: 6 },
    { name: "reports", duration: 5 },
    { name: "cta", duration: 7 },
  ];
}

export function escapeDrawtextText(value) {
  return String(value)
    .replaceAll("\\", "\\\\")
    .replaceAll(":", "\\:")
    .replaceAll("'", "\\'");
}

export function selectSourceFiles(folder) {
  const footageFolder = resolve(folder);
  if (!existsSync(footageFolder)) throw new Error(`Footage folder not found: ${footageFolder}`);
  const dinerDir = join(footageFolder, "diner");
  const staffDir = join(footageFolder, "staff");
  const diner = firstMatching(dinerDir, (name) => name.endsWith(".webm"));
  const staff = firstMatching(staffDir, (name) => name.endsWith(".webm"));
  if (!diner) throw new Error(`Diner WebM not found in: ${dinerDir}`);
  if (!staff) throw new Error(`Staff WebM not found in: ${staffDir}`);

  const photosDir = join(ROOT, "scripts", "demo-assets", "menu");
  const photoNames = ["chicken-adobo.png", "beef-tapa.png", "lumpiang-shanghai.png", "garlic-rice.png"];
  const foodImages = photoNames.map((name) => join(photosDir, name)).filter(existsSync);
  if (foodImages.length < 4) {
    throw new Error(`At least four food photos are required in: ${photosDir}`);
  }
  return {
    folder: footageFolder,
    diner,
    staff,
    reports: join(footageFolder, "08-reports.png"),
    foodImages,
  };
}

function firstMatching(directory, predicate) {
  if (!existsSync(directory)) return null;
  const file = readdirSync(directory).find(predicate);
  return file ? join(directory, file) : null;
}

function newestCompleteFolder() {
  const base = join(ROOT, "marketing-footage");
  const folders = readdirSync(base, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() && /^\d{4}-/.test(entry.name))
    .map((entry) => join(base, entry.name))
    .sort()
    .reverse();
  for (const folder of folders) {
    try { return selectSourceFiles(folder).folder; } catch { /* try the next recording */ }
  }
  throw new Error(`No complete footage folder found under: ${base}`);
}

function runFfmpeg(args) {
  const result = spawnSync("ffmpeg", ["-y", "-hide_banner", "-loglevel", "error", ...args], {
    encoding: "utf8",
  });
  if (result.error?.code === "ENOENT") {
    throw new Error("FFmpeg is required. Install it and make sure ffmpeg is on PATH.");
  }
  if (result.status !== 0) throw new Error(`FFmpeg failed: ${result.stderr || "unknown error"}`);
}

function drawText(value, { x = "(w-text_w)/2", y, size = 72, color = CREAM, align = "center" } = {}) {
  const safe = escapeDrawtextText(value);
  const position = align === "left" ? x : "(w-text_w)/2";
  return `drawtext=fontfile='${FONT}':text='${safe}':fontsize=${size}:fontcolor=${color}:x=${position}:y=${y}:borderw=3:bordercolor=0x03483D@0.6`;
}

function caption(value, y = 128, size = 70) {
  return [
    `drawbox=x=54:y=${y - 28}:w=972:h=126:color=${DARK}@0.92:t=fill`,
    drawText(value, { y, size }),
  ].join(",");
}

function encode(output) {
  return ["-r", String(FPS), "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p", "-an", output];
}

function stillScene(image, output, duration, filters) {
  runFfmpeg([
    "-loop", "1", "-i", image,
    "-t", String(duration),
    "-vf", filters,
    ...encode(output),
  ]);
}

function buildHook(sources, output) {
  const [first, second, third] = sources.foodImages;
  const pieces = [first, second, third].map((image, index) => {
    const piece = output.replace("hook.mp4", `hook-${index}.mp4`);
    const text = index === 0 ? caption("Still taking orders by hand?", 136, 66) : "";
    stillScene(image, piece, 1, [
      `scale=${WIDTH}:${HEIGHT}:force_original_aspect_ratio=increase`,
      `crop=${WIDTH}:${HEIGHT}`,
      "eq=saturation=1.08:contrast=1.04",
      text,
    ].filter(Boolean).join(","));
    return piece;
  });
  const list = pieces.map((piece) => `file '${piece.replaceAll("\\", "/")}'`).join("\n");
  const listPath = output.replace("hook.mp4", "hook-list.txt");
  writeFileSync(listPath, list);
  runFfmpeg(["-f", "concat", "-safe", "0", "-i", listPath, "-c", "copy", output]);
  pieces.forEach((piece) => rmSync(piece, { force: true }));
  rmSync(listPath, { force: true });
}

export function buildCustomerFilterGraph() {
  const overlay = "[bg][fg]overlay=(W-w)/2:300:shortest=1";
  return [
    "split=2[blur][phone]",
    `[blur]scale=${WIDTH}:${HEIGHT}:force_original_aspect_ratio=increase,crop=${WIDTH}:${HEIGHT},boxblur=18:2,eq=brightness=-0.22:saturation=0.7[bg]`,
    "[phone]setpts=PTS/1.35,scale=-2:1500[fg]",
    `${overlay},${caption("Scan. Choose. Order.", 112, 64)}`,
  ].join(";");
}

function buildCustomer(sources, output) {
  runFfmpeg(["-i", sources.diner, "-filter_complex", buildCustomerFilterGraph(), "-t", "9", ...encode(output)]);
}

export function buildKitchenInputArgs(source) {
  return ["-ss", "3.5", "-i", source];
}

function buildKitchen(sources, output) {
  const filters = [
    `scale=${WIDTH}:-2`,
    "crop=1080:608:0:40",
    "pad=1080:1920:0:656:color=0x07594A",
    caption("Your kitchen sees every order.", 230, 62),
    drawText("Two taps to keep service moving.", { y: 1400, size: 62, color: YELLOW }),
  ];
  runFfmpeg([...buildKitchenInputArgs(sources.staff), "-filter_complex", filters.join(","), "-t", "6", ...encode(output)]);
}

function buildReports(sources, output) {
  const image = existsSync(sources.reports) ? sources.reports : sources.staff;
  const filters = [
    `scale=${WIDTH}:-2`,
    "pad=1080:1920:0:(oh-ih)/2:color=0xFFFDF5",
    caption("Know what your customers order.", 150, 60),
  ];
  stillScene(image, output, 5, filters.join(","));
}

function buildCta(output) {
  const filters = [
    `drawbox=x=76:y=648:w=928:h=4:color=${YELLOW}:t=fill`,
    `drawbox=x=76:y=1270:w=928:h=4:color=${YELLOW}:t=fill`,
    drawText("QuickDish", { y: 760, size: 128, color: YELLOW }),
    drawText("Make ordering easier.", { y: 980, size: 66, color: CREAM }),
    `drawbox=x=190:y=1130:w=700:h=150:color=${YELLOW}:t=fill`,
    drawText("Try the free demo", { y: 1170, size: 62, color: DARK }),
    drawText("quickdishhub.app", { y: 1450, size: 48, color: CREAM }),
  ];
  runFfmpeg(["-f", "lavfi", "-i", `color=c=${GREEN}:s=${WIDTH}x${HEIGHT}:d=7`, "-vf", filters.join(","), ...encode(output)]);
}

export function buildAd(folder = newestCompleteFolder()) {
  const sources = selectSourceFiles(folder);
  const tmp = join(sources.folder, "_professional-build");
  rmSync(tmp, { recursive: true, force: true });
  mkdirSync(tmp, { recursive: true });
  try {
    const outputs = {
      hook: join(tmp, "01-hook.mp4"),
      customer: join(tmp, "02-customer.mp4"),
      kitchen: join(tmp, "03-kitchen.mp4"),
      reports: join(tmp, "04-reports.mp4"),
      cta: join(tmp, "05-cta.mp4"),
    };
    buildHook(sources, outputs.hook);
    buildCustomer(sources, outputs.customer);
    buildKitchen(sources, outputs.kitchen);
    buildReports(sources, outputs.reports);
    buildCta(outputs.cta);
    const listPath = join(tmp, "concat.txt");
    writeFileSync(listPath, Object.values(outputs).map((file) => `file '${file.replaceAll("\\", "/")}'`).join("\n"));
    const output = join(sources.folder, OUTPUT_NAME);
    runFfmpeg(["-f", "concat", "-safe", "0", "-i", listPath, "-c", "copy", output]);
    return output;
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const folder = process.argv[2] ? resolve(process.argv[2]) : newestCompleteFolder();
  const output = buildAd(folder);
  console.log(`Professional visual master: ${output}`);
  console.log("Audio note: no voiceover or music was added; add licensed audio in the editor.");
}
