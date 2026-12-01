import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { createInstance } from "i18next";
import en from "./src/i18n/locales/en.json";

export default defineConfig({
  base: "/_/",
  plugins: [react(), {
    name: "pocketbase-noscript",
    async transformIndexHtml(html) {
      // The document is English until the client-side language detector can run.
      const t = await createInstance().init({ lng: "en", resources: { en: { translation: en } } });
      return html.replace("<!-- pocketbase-javascript-required -->",
        t("common.javascript_required", "PocketBase UI requires JavaScript to work."));
    }
  }],
  build: {
    outDir: "../src/main/resources/pocketbase-admin",
    emptyOutDir: true,
    assetsDir: "assets"
  },
  test: {
    include: ["src/**/*.test.ts"],
    globals: true
  },
  server: {
    port: 5173,
    strictPort: false,
    proxy: {
      "/api": {
        target: "http://127.0.0.1:8090",
        changeOrigin: true
      }
    }
  }
});
