import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import sassDts from "vite-plugin-sass-dts";

// Dev server config - uses same base as lib build
export default defineConfig({
  plugins: [react(), sassDts()],
  define: {
    "import.meta.env.PRODUCTION_MODE": JSON.stringify(
      process.env.PRODUCTION_MODE,
    ),
  },
  server: {
    host: true,
    port: 4200,
    hmr: {
      clientPort: 4200,
    },
  },
});
