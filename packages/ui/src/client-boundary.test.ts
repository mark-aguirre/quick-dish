import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

// Vitest runs each package from its own directory.
const source = (file: string) => readFileSync(join(process.cwd(), "src", file), "utf8");
const DIRECTIVE_FIRST = /^(?:\s*\/\/[^\n]*\n|\s*\/\*[\s\S]*?\*\/)*\s*["']use client["'];?/;

describe("client boundary", () => {
  it("marks Button as a Client Component because it always attaches an onClick handler", () => {
    expect(source("Button.tsx")).toMatch(DIRECTIVE_FIRST);
  });

  it.each(["Field.tsx", "Money.tsx", "StatusBadge.tsx", "cx.ts", "index.ts"])(
    "keeps %s free of a client boundary so it renders on the server",
    (file) => {
      expect(source(file)).not.toMatch(/["']use client["']/);
    },
  );
});
