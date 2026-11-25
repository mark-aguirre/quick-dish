import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const BOM = [0xef, 0xbb, 0xbf];

describe("package file encoding", () => {
  it.each(["../package.json", "../vitest.config.ts"])("%s has no UTF-8 byte order mark", (relativePath) => {
    const head = [...readFileSync(new URL(relativePath, import.meta.url)).subarray(0, 3)];
    expect(head).not.toEqual(BOM);
  });
});
