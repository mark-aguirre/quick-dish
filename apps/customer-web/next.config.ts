import type { NextConfig } from "next";

// `pnpm --filter @quickdish/ui test:boundary` sets this flag to build an extra route that renders
// @quickdish/ui from a Server Component. The flag keeps that route and its build output out of
// normal builds.
const uiBoundaryFixture = process.env.QD_UI_BOUNDARY_FIXTURE === "1";

// The API origin is deliberately not read here: dish photos are served by a route handler that reads
// QUICKDISH_API_BASE_URL at request time, so no origin is baked into the build.
const nextConfig: NextConfig = {
  reactStrictMode: true,
  transpilePackages: ["@quickdish/ui"],
  output: "standalone",
  ...(uiBoundaryFixture
    ? {
        distDir: ".next-boundary",
        pageExtensions: ["tsx", "ts", "jsx", "js", "fixture.tsx"],
      }
    : {}),
};

export default nextConfig;