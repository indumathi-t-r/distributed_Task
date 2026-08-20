import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// defineConfig() gives you autocomplete and type-checking for the config object.
//
// The `server.proxy` block solves the CORS problem during development.
//
// PROBLEM WITHOUT PROXY:
//   Your React app runs on http://localhost:5173
//   Your Spring Boot API runs on http://localhost:8080
//   Browsers block cross-origin requests by default (CORS policy).
//   You'd get: "Access to XMLHttpRequest has been blocked by CORS policy"
//
// SOLUTION — the Vite dev server acts as a middleman:
//   React code calls:        GET /api/tasks
//   Vite dev server sees:    /api/* → forward to http://localhost:8080
//   Spring Boot receives:    GET http://localhost:8080/api/tasks
//   Response flows back:     Spring Boot → Vite → React browser
//
// The browser only ever talks to localhost:5173 (same origin) so no CORS issue.
// This proxy only works in development. In production you'd deploy both behind
// the same nginx reverse proxy or configure CORS headers on the Spring Boot side.

// The proxy target is configurable so the same dev server can point at either
// a local backend (default) or a deployed one:
//   npm run dev                                              → localhost:8080
//   VITE_API_TARGET=https://<app>.azurecontainerapps.io npm run dev  → Azure
export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      '/api': {
        target: process.env.VITE_API_TARGET || 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
})
