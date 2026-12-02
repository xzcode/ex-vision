import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';

export default defineConfig({
  plugins: [vue()],
  server: {
    proxy: {
      '/api': { target: process.env.VISION_API_TARGET || 'http://127.0.0.1:8080', changeOrigin: false },
      '/media/hls': { target: 'http://127.0.0.1:8888', rewrite: path => path.replace(/^\/media\/hls/, '') },
      '/media/webrtc': { target: 'http://127.0.0.1:8889', rewrite: path => path.replace(/^\/media\/webrtc/, '') },
    },
  },
  build: { sourcemap: false, rollupOptions: { output: { manualChunks: { 'hls-player': ['hls.js'] } } } },
});
