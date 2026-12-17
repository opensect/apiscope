import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import path from 'path'
import { fileURLToPath } from 'url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))

const devProxy = {
  // Forward API calls to the running Spring Boot app during development
  '/apiscope/api': {
    target: 'http://localhost:8080',
    changeOrigin: true,
  },
  // Forward sample-app endpoint calls (tryItApi, warmupApi) to Spring Boot
  '/api': {
    target: 'http://localhost:8080',
    changeOrigin: true,
  },
}

export default defineConfig({
  plugins: [react(), tailwindcss()],

  // Relative asset URLs: the UI is served from /apiscope/ (possibly under
  // a servlet context path, e.g. /ctx/apiscope/), so ./assets/* must stay
  // relative instead of assuming the server root.
  base: './',

  build: {
    // Output directly into the starter's static folder so mvn package bundles it
    outDir: path.resolve(
      __dirname,
      '../apiscope-spring-boot-starter/src/main/resources/static/apiscope'
    ),
    emptyOutDir: true,
  },

  server: {
    port: 5173,
    proxy: devProxy,
  },

  // `npm run preview` serves the production build; give it the same API
  // proxy as the dev server so previewing against a local backend works.
  preview: {
    port: 4173,
    proxy: devProxy,
  },
})
