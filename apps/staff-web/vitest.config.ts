import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    environment: "jsdom",
    setupFiles: ["./vitest.setup.ts"],
    // One jsdom environment per worker is expensive, so the default of one worker per core starves the
    // workers of CPU on a many-core machine and times out whichever `findBy` call happens to be waiting.
    // A third of the cores runs the whole suite in the same wall time, deterministically, and scales down
    // to the smaller runners CI uses.
    maxWorkers: "33%",
  },
});
