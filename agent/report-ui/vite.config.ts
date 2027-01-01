import { defineConfig } from 'vite';
import path from 'node:path';

export default defineConfig({
  root: path.resolve(import.meta.dirname),
  define: {
    'process.env.NODE_ENV': '"production"',
    'process.env': '{}',
    process: '{}'
  },
  resolve: {
    alias: {
      vue: 'vue/dist/vue.esm-bundler.js'
    }
  },
  build: {
    target: 'es2020',
    outDir: path.resolve(import.meta.dirname, 'dist'),
    emptyOutDir: true,
    lib: {
      entry: path.resolve(import.meta.dirname, 'src/main.ts'),
      formats: ['iife'],
      name: 'JvmHotpathReport',
      fileName: () => 'report-app.js'
    },
    rollupOptions: {
      output: {
        entryFileNames: 'report-app.js',
        chunkFileNames: '[name].js',
        assetFileNames: (assetInfo) => {
          if (assetInfo.name === 'style.css') return 'report-style.css';
          return '[name].[ext]';
        }
      }
    }
  }
});
