import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { buildCustomerFilterGraph, buildKitchenInputArgs, buildScenePlan, escapeDrawtextText, selectSourceFiles } from "./build-professional-ad.mjs";

test("buildScenePlan totals thirty seconds with the approved sequence", () => {
  const plan = buildScenePlan();
  assert.deepEqual(plan.map((scene) => scene.name), ["hook", "customer", "kitchen", "reports", "cta"]);
  assert.equal(plan.reduce((total, scene) => total + scene.duration, 0), 30);
});

test("escapeDrawtextText protects FFmpeg text filters", () => {
  assert.equal(escapeDrawtextText("Scan: choose 'Order'"), "Scan\\: choose \\\'Order\\'");
});

test("selectSourceFiles rejects an incomplete footage folder", () => {
  assert.throws(
    () => selectSourceFiles("C:/missing-footage-folder"),
    /Footage folder not found/,
  );
});

test("CLI rejects a missing folder instead of exiting successfully without output", () => {
  const result = spawnSync(process.execPath, ["scripts/marketing/build-professional-ad.mjs", "C:/missing-footage-folder"], {
    encoding: "utf8",
  });
  assert.notEqual(result.status, 0);
  assert.match(`${result.stdout}\n${result.stderr}`, /Footage folder not found/);
});

test("customer filter graph connects captions to the phone overlay", () => {
  const graph = buildCustomerFilterGraph();
  assert.match(graph, /\[bg\]\[fg\]overlay[^;]*,drawbox/);
  assert.doesNotMatch(graph, /;drawbox/);
});

test("kitchen scene starts after the staff sign-in screen", () => {
  assert.deepEqual(buildKitchenInputArgs("staff.webm"), ["-ss", "3.5", "-i", "staff.webm"]);
});
