import "@testing-library/jest-dom/vitest";

// jsdom ships no `matchMedia`, so a component that asks the browser about the pointer or the display mode throws
// where a real one answers. The default answer is "no match", which is a desktop browser window: the components
// that care about a touch screen or an installed app stub their own queries on top of this.
if (typeof window !== "undefined" && typeof window.matchMedia !== "function") {
  window.matchMedia = ((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    addListener: () => undefined,
    removeListener: () => undefined,
    dispatchEvent: () => false,
  })) as typeof window.matchMedia;
}
