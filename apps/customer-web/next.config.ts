import type { NextConfig } from "next";

// `pnpm --filter @quickdish/ui test:boundary` sets this flag to build an extra route that renders
// @quickdish/ui from a Server Component. The flag keeps that route and its build output out of
// normal builds.
const uiBoundaryFixture = process.env.QD_UI_BOUNDARY_FIXTURE === "1";

const nextConfig: NextConfig = {
  reactStrictMode: true,
  transpilePackages: ["@quickdish/ui"],
  ...(uiBoundaryFixture
    ? {
        distDir: ".next-boundary",
        pageExtensions: ["tsx", "ts", "jsx", "js", "fixture.tsx"],
      }
    : {}),
};

export default nextConfig;