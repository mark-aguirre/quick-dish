import type { NextConfig } from "next";

// `pnpm --filter @quickdish/ui test:boundary` sets this flag to build an extra route that renders
// @quickdish/ui from a Server Component. The flag keeps that route and its build output out of
// normal builds.
const uiBoundaryFixture = process.env.QD_UI_BOUNDARY_FIXTURE === "1";

// Dish photos are served by the API at a same-scene path. The browser loads them from this origin and Next
// forwards exactly that path shape (32-character scene, UUID image id) to the configured API, nothing else.
const apiBaseUrl = (process.env.QUICKDISH_API_BASE_URL ?? "http://localhost:8080").replace(/\/+$/, "");
const nextConfig: NextConfig = {
  reactStrictMode: true,
  async rewrites() {
    return [
      {
        source: "/api/public/v1/tables/:scene([A-Za-z0-9_-]{32})/product-images/:imageId([0-9a-f-]{36})",
        destination: `${apiBaseUrl}/api/public/v1/tables/:scene/product-images/:imageId`,
      },
    ];
  },
  transpilePackages: ["@quickdish/ui"],
  ...(uiBoundaryFixture
    ? {
        distDir: ".next-boundary",
        pageExtensions: ["tsx", "ts", "jsx", "js", "fixture.tsx"],
      }
    : {}),
};

export default nextConfig;