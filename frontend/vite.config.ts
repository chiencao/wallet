// nexxo-fp: 82024deb
import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// The wallet SPA is served by Spring Boot under /wallet/ (same origin as /api: no CORS, cookies just work).
export default defineConfig({
  base: '/wallet/',
  plugins: [react(), tailwindcss()],
  server: {
    // npm run dev → http://localhost:5173/wallet/ with the API proxied to the app on :8080
    proxy: { '/api': 'http://localhost:8080', '/.well-known': 'http://localhost:8080' },
  },
})
