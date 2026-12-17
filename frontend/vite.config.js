import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { Agent } from 'node:https';

const upstream = fallback => ({
  target: process.env.UNIBIO_API_ORIGIN || fallback,
  ...(process.env.UNIBIO_IDENTITY_CA ? { agent: new Agent({ ca: readFileSync(process.env.UNIBIO_IDENTITY_CA) }) } : {}),
});
const routes = {
  '^/api/v1/(?:auth(?:/|$)|me(?:$|[?]))': upstream(process.env.UNIBIO_IDENTITY_ORIGIN || 'http://127.0.0.1:8081'),
  '^/api/v1/biometrics(?:/|$)': upstream('http://127.0.0.1:8083'),
  '^/api/v1/schedule(?:$|[?])': upstream('http://127.0.0.1:8084'),
};

function gateApi(server) {
  server.middlewares.use((request, response, next) => {
    if (/^\/api(?:\/|$)/.test(request.url) && !Object.keys(routes).some(route => new RegExp(route).test(request.url))) {
      response.writeHead(404, { 'Content-Type': 'application/problem+json', 'Cache-Control': 'no-store' });
      response.end('{"code":"NOT_FOUND"}');
    } else next();
  });
}

export default defineConfig(({ command, isPreview }) => {
  const files = name => readFileSync(process.env.UNIBIO_TLS_DIR
    ? process.env.UNIBIO_TLS_DIR + '/' + name
    : fileURLToPath(new URL('../infrastructure/https/dev-certs/' + name, import.meta.url)));
  const https = command === 'serve' || isPreview ? { key: files('localhost.key'), cert: files('localhost.crt') } : undefined;
  const server = {
    host: '127.0.0.1', port: 5173, strictPort: true, https, proxy: routes,
    headers: {
      'Referrer-Policy': 'no-referrer',
      'Permissions-Policy': 'camera=(self), microphone=(), geolocation=()',
      'X-Content-Type-Options': 'nosniff',
    },
  };
  return {
    plugins: [react(), {
      name: 'unibio-api-gate',
      configureServer: gateApi,
      configurePreviewServer: gateApi,
    }],
    server, preview: server,
  };
});
