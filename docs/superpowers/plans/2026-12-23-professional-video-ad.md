# Professional QuickDish Video Ad Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Produce a polished 30-second, vertical QuickDish ad from the latest real-menu footage and food photos.

**Architecture:** Replace the existing technical draft assembly with a separate professional-cut builder. The builder selects the latest valid footage folder, creates short FFmpeg scenes with readable crops, branded transitions, food-photo motion, captions, and a final CTA, then concatenates them into one MP4. The source recordings remain unchanged.

**Tech Stack:** Node.js ESM, FFmpeg/ffprobe, PNG food photos, WebM Playwright recordings, H.264 MP4.

**Spec:** `docs/superpowers/specs/2026-12-23-professional-video-ad-design.md`

## Global Constraints

- Export one primary 30-second 1080x1920 MP4.
- Use the real food photos from `scripts/demo-assets/menu/`.
- Do not show the fake payment page as a real wallet experience.
- Keep copy concise and in Taglish where specified by the ad design.
- Do not modify QuickDish product UI or production/demo data.
- Keep generated footage under `marketing-footage/`, which is ignored by Git.

## Review Focus

- Missing or incomplete footage folder: the builder must fail with a clear error rather than silently selecting partial footage. Test by invoking the builder with a folder missing one source.
- FFmpeg unavailable: the builder must report that FFmpeg is required. Test with an invalid executable override or a documented preflight command.
- Text escaping: captions containing punctuation must render without breaking the filter graph. Test the fixed ad captions through a full build.
- Phone readability: important UI crops must occupy the intended portrait area and remain visible in representative frame captures. Test frames at 360x640.
- Output integrity: the final file must have H.264 video, 1080x1920 dimensions, approximately 30 seconds duration, and no fake-wallet claim. Test with ffprobe and text/scene inspection.

---

### Task 1: Build the professional vertical ad assembly

**Files:**
- Create: `scripts/marketing/build-professional-ad.mjs`
- Modify: `.gitignore` only if the script creates any new generated-output folder outside `marketing-footage/`
- Test: `scripts/marketing/build-professional-ad.mjs` via its preflight and output checks

**Interfaces:**
- Consumes: an optional footage-folder argument; otherwise the newest complete folder under `marketing-footage/`; source files `diner/*.webm`, `staff/*.webm`, and PNG files under `scripts/demo-assets/menu/`.
- Produces: `<footage-folder>/quickdish-professional-ad.mp4` and temporary scene files removed after assembly.

- [ ] **Step 1: Add source validation and newest-folder selection**

Implement `findFootageFolder(input?: string): string` and `requireSourceFiles(folder: string): { diner: string; staff: string; foodImages: string[] }`. Require one diner WebM, one staff WebM, and at least four named food PNGs. Throw actionable errors naming the missing path.

- [ ] **Step 2: Add scene builders for the 30-second structure**

Implement the scenes from the spec with these target durations: food-led hook 3 seconds, customer flow 9 seconds, kitchen flow 6 seconds, reporting proof 5 seconds, and branded CTA 7 seconds. Use `1080x1920`, `30 fps`, `libx264`, `yuv420p`. Keep the source phone UI large in the customer scene and crop the staff recording to the active kitchen/report content instead of showing the whole desktop at unreadable size.

- [ ] **Step 3: Add branded captions and transitions**

Use the QuickDish palette: dark forest green background, cream content panels, butter-yellow emphasis, and white text. Render only the approved messages: “Still taking orders by hand?”, “Scan. Choose. Order.”, “Less waiting. Fewer mistakes.”, “Your kitchen sees every order.”, “Two taps to keep service moving.”, “Know what your customers order.”, and “Try the free demo.” Use crossfades or short directional movement between scenes; avoid generic full-screen text slides.

- [ ] **Step 4: Add the food-photo hook**

Create a three-photo opening montage using Chicken Adobo, Beef Tapa, and Lumpiang Shanghai. Apply a slow zoom/pan and a subtle dark overlay so the opening copy stays readable. Do not use vector illustrations or a generic colored card as the first visual.

- [ ] **Step 5: Assemble and clean temporary files**

Concatenate the scenes without re-encoding when compatible, write `quickdish-professional-ad.mp4`, and remove only the builder’s temporary directory. Preserve source recordings and screenshots. Print the exact output path and duration.

- [ ] **Step 6: Run the build and verify the media contract**

Run:

```powershell
node scripts/marketing/build-professional-ad.mjs marketing-footage/2026-12-23T12-09-47-279Z
```

Expected: exit code 0 and a new MP4 under that footage folder.

Then run:

```powershell
ffprobe -v error -show_entries stream=codec_name,width,height:format=duration -of default=noprint_wrappers=1 marketing-footage/2026-12-23T12-09-47-279Z/quickdish-professional-ad.mp4
```

Expected: H.264 video, width 1080, height 1920, and duration between 29 and 31 seconds.

- [ ] **Step 7: Capture representative frames and inspect them**

Extract frames at 1, 5, 13, 20, and 27 seconds with FFmpeg at 360x640. Confirm the first frame shows real food photography, the middle frames show readable product UI and captions, and the final frame shows the QuickDish CTA. Delete only the extracted review frames after inspection.

- [ ] **Step 8: Report the remaining audio limitation accurately**

The builder must print that the output is a visual master and that voiceover/music remain optional unless a licensed audio track is supplied. Do not claim the output contains professional audio when it does not.

- [ ] **Step 9: Commit the implementation**

```powershell
git add scripts/marketing/build-professional-ad.mjs docs/superpowers/specs/2026-12-23-professional-video-ad-design.md docs/superpowers/plans/2026-12-23-professional-video-ad.md
git commit -m "feat(marketing): build professional QuickDish video ad"
```

Do not stage generated footage because `marketing-footage/` is ignored.
