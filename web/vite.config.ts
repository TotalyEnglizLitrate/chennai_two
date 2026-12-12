import { defineConfig } from "vite";

// The real backend isn't CORS-enabled for browser clients (it was only ever
// called from the native RN app, which isn't subject to an origin policy).
// Route /api/* through Vite's dev-server proxy instead of calling
// api.moving.tech directly from the page, so this works in local dev.
export default defineConfig({
  server: {
    proxy: {
      "/api": {
        target: "https://api.moving.tech",
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api/, ""),
      },
      // The static transit-data snapshot (full route master list, found via
      // /assetManifest) is hosted on this CDN, also with no CORS headers.
      "/transit-assets": {
        target: "https://ny.assets.juspay.in",
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/transit-assets/, ""),
      },
    },
  },
});
