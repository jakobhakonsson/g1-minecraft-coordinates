import { defineConfig } from 'vite'
// Relative paths, because the packed app is not at the root of a website.
export default defineConfig({ base: './', build: { target: 'es2022' } })
