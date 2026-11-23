import { defineConfig, globalIgnores } from "eslint/config";
import typeScriptEslint from "typescript-eslint";

export default defineConfig([
  ...typeScriptEslint.configs.recommended,
  globalIgnores([
    "**/.next/**",
    "**/coverage/**",
    "**/dist/**",
    "**/next-env.d.ts",
  ]),
]);
