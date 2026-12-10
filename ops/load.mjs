import { readFile } from 'node:fs/promises';
import { performance } from 'node:perf_hooks';
import { setTimeout as pause } from 'node:timers/promises';

const origin = new URL(process.env.MANGA_LOAD_URL ?? 'https://localhost:18443');
if (!['localhost', '127.0.0.1'].includes(origin.hostname)) {
  throw new Error('O ensaio destina-se à pilha isolada em loopback.');
}
const users = JSON.parse(await readFile(process.env.MANGA_LOAD_USERS, 'utf8'));
if (users.length !== 10 || new Set(users.map(user => user.login)).size !== 10) {
  throw new Error('Forneça dez contas distintas no arquivo de teste.');
}

function session() {
  const cookies = new Map();
  return async (path, options = {}) => {
    const response = await fetch(new URL(path, origin), {
      ...options,
      redirect: 'error',
      signal: AbortSignal.timeout(5000),
      headers: { ...options.headers, Cookie: [...cookies.values()].join('; ') },
    });
    for (const header of response.headers.getSetCookie()) {
      const item = header.split(';', 1)[0];
      cookies.set(item.split('=', 1)[0], item);
    }
    const json = await response.json();
    if (!response.ok) throw new Error(`HTTP ${response.status} em ${path}`);
    return json;
  };
}

const clients = await Promise.all(users.map(async (user) => {
  const request = session();
  const csrf = await request('/api/auth/csrf');
  await request('/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token },
    body: JSON.stringify(user),
  });
  return request;
}));

const routes = ['/api/me', '/api/me/library', '/api/me/feed', '/api/catalog/search?q=Atlas&source=local'];
const elapsed = [];
let errors = 0;
const started = Date.now();
const duration = Number(process.env.MANGA_LOAD_SECONDS ?? 30) * 1000;
if (!Number.isFinite(duration) || duration < 1000) throw new Error('Duração inválida.');
await Promise.all(clients.map(async (request) => {
  for (let attempt = 0; Date.now() - started < duration; attempt++) {
    const start = performance.now();
    try {
      await request(routes[attempt % routes.length]);
      elapsed.push(performance.now() - start);
    } catch {
      errors++;
    }
    // Preserve the normal catalog search limit of 30 requests/minute per account.
    await pause(600);
  }
}));
elapsed.sort((a, b) => a - b);
const p95 = elapsed[Math.ceil(elapsed.length * 0.95) - 1] ?? null;
console.log(JSON.stringify({ startedAt: new Date(started), finishedAt: new Date(), users: users.length,
  requests: elapsed.length + errors, errors, p95Ms: p95 === null ? null : Math.round(p95) }));
if (errors || p95 === null || p95 >= 500) process.exitCode = 1;
