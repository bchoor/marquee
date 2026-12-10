import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  base: '/',
  plugins: [react(), tailwindcss()],
  build: { outDir: 'dist', chunkSizeWarningLimit: 99999 },
  server: { proxy: { '^/(search|tmdb|downloads|extensions|plugins|server\\.json|events)': process.env.MARQUEE_DEV_SERVER ?? 'http://localhost:8098' } },
});
