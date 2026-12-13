import { readFileSync } from "node:fs";
import { defineConfig } from "vite";

const { version } = JSON.parse(readFileSync(new URL("./package.json", import.meta.url), "utf8"));

// The real backend isn't CORS-enabled for browser clients (it was only ever
// called from the native RN app, which isn't subject to an origin policy).
// Route /api/* through Vite's dev-server proxy instead of calling
// api.moving.tech directly from the page, so this works in local dev.
export default defineConfig({
  define: { __APP_VERSION__: JSON.stringify(version) },
  // maplibre-gl spawns a web worker from its own file; the dev optimizer's pre-bundle drops that worker file.
  optimizeDeps: { exclude: ["maplibre-gl"] },
  server: {
    proxy: {
      "/api": {
        target: "https://api.moving.tech",
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api/, ""),
      },
      // Transit-data snapshot CDN, also without CORS headers.
      "/transit-assets": {
        target: "https://ny.assets.juspay.in",
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/transit-assets/, ""),
      },
    },
  },
});
