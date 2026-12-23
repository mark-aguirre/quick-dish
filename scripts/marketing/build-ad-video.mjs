// Builds a silent 9:16 (1080x1920) draft ad from the footage made by record-ad-footage.mjs.
//
//   node scripts/marketing/build-ad-video.mjs [footage-folder]
//
// Defaults to the newest folder in marketing-footage/. Needs ffmpeg on PATH.
// Output: <footage-folder>/quickdish-ad-draft.mp4. Add voiceover/music and the filmed hook in an editor.
import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";

const root = process.cwd();
const base = join(root, "marketing-footage");
const folder = process.argv[2]
  ? resolve(process.argv[2])
  : join(base, readdirSync(base).filter((n) => /^\d{4}-/.test(n) && existsSync(join(base, n, "diner"))
      && readdirSync(join(base, n, "diner")).length > 0 && existsSync(join(base, n, "staff")))
    .sort().at(-1));
const webm = (dir) => join(folder, dir, readdirSync(join(folder, dir)).find((f) => f.endsWith(".webm")));
const diner = webm("diner");
const staff = webm("staff");
const tmp = join(folder, "_build");
rmSync(tmp, { recursive: true, force: true });
mkdirSync(tmp, { recursive: true });

const GREEN = "0x0E4D3B";
const YELLOW = "0xF7C948";
const FONT = "C\\:/Windows/Fonts/arialbd.ttf";
const W = 1080;
const H = 1920;
const FPS = 30;

/** drawtext fragment. Text must not contain single quotes or colons. */
const text = (t, { y, size = 78, color = "white", enable } = {}) =>
  `drawtext=fontfile='${FONT}':text='${t}':fontsize=${size}:fontcolor=${color}:x=(w-text_w)/2:y=${y}`
  + `:borderw=4:bordercolor=black@0.55${enable ? `:enable='${enable}'` : ""}`;

function ffmpeg(args) {
  const r = spawnSync("ffmpeg", ["-y", "-hide_banner", "-loglevel", "error", ...args], { stdio: "inherit" });
  if (r.status !== 0) throw new Error(`ffmpeg failed: ${args.join(" ")}`);
}
const out = (n) => join(tmp, n);
const enc = ["-r", String(FPS), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "18", "-an"];

/** Plain colored card with text lines. */
function card(name, seconds, lines) {
  const vf = lines.map((l) => text(l.t, l)).join(",");
  ffmpeg(["-f", "lavfi", "-i", `color=c=${GREEN}:s=${W}x${H}:d=${seconds}`, "-vf", vf, ...enc, out(name)]);
}

card("1-hook.mp4", 3, [
  { t: "Nagkakamali ba ng order", y: 760, size: 80 },
  { t: "ang staff mo?", y: 870, size: 80, color: YELLOW },
]);
card("2-problem.mp4", 3, [
  { t: "Sulat-kamay. Mali-mali.", y: 790, size: 76 },
  { t: "Mabagal.", y: 900, size: 76, color: YELLOW },
]);

// Diner phone clip, 1.6x speed, three captions over a green background.
const dSpeed = 1.6;
const dLen = 27.72 / dSpeed;
ffmpeg([
  "-i", diner,
  "-filter_complex",
  `color=c=${GREEN}:s=${W}x${H}:r=${FPS}[bg];`
  + `[0:v]setpts=PTS/${dSpeed},fps=${FPS},scale=-2:1480[ph];`
  + `[bg][ph]overlay=(W-w)/2:380:shortest=1,`
  + [
    text("I-scan. Pumili. Order.", { y: 150, size: 74, enable: "between(t,0,5)" }),
    text("Kitchen, alam agad.", { y: 150, size: 74, enable: "between(t,5,11)" }),
    text("Bayad agad. Walang hassle.", { y: 150, size: 70, color: YELLOW, enable: `gte(t,11)` }),
  ].join(",") + "[v]",
  "-map", "[v]", "-t", dLen.toFixed(2), ...enc, out("3-diner.mp4"),
]);

// Staff desktop clip, 1.5x speed, centered.
const sSpeed = 1.5;
const sLen = 13.12 / sSpeed;
ffmpeg([
  "-i", staff,
  "-filter_complex",
  `color=c=${GREEN}:s=${W}x${H}:r=${FPS}[bg];`
  + `[0:v]setpts=PTS/${sSpeed},fps=${FPS},scale=${W}:-2[sc];`
  + `[bg][sc]overlay=0:(H-h)/2:shortest=1,`
  + [
    text("2 taps lang sa kitchen.", { y: 520, size: 74, enable: "between(t,0,4.5)" }),
    text("Alam mo ang benta mo.", { y: 520, size: 74, color: YELLOW, enable: "gte(t,4.5)" }),
  ].join(",") + "[v]",
  "-map", "[v]", "-t", sLen.toFixed(2), ...enc, out("4-staff.mp4"),
]);

card("5-end.mp4", 4, [
  { t: "QuickDish", y: 640, size: 120, color: YELLOW },
  { t: "Subukan ang demo.", y: 840, size: 84 },
  { t: "Libre.", y: 950, size: 84, color: YELLOW },
]);

const list = ["1-hook", "2-problem", "3-diner", "4-staff", "5-end"].map((n) => `file '${out(n + ".mp4").replace(/\\/g, "/")}'`);
writeFileSync(out("list.txt"), list.join("\n"));
const result = join(folder, "quickdish-ad-draft.mp4");
ffmpeg(["-f", "concat", "-safe", "0", "-i", out("list.txt"), "-c", "copy", result]);
rmSync(tmp, { recursive: true, force: true });
console.log(`Draft ad: ${result}`);
