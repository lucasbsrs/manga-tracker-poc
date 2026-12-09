import { createServer } from 'node:http';
import { randomUUID } from 'node:crypto';

const manga = {
  id: '503df0d0-bad1-4be4-b87f-6c57db09a04c',
  type: 'manga',
  attributes: { title: { 'pt-br': 'Atlas da Meia-Noite' }, originalLanguage: 'ja', status: 'ongoing' },
};
const history = '2025-01-01T12:00:00Z';
const releases = [chapter('1', history)];

function chapter(number, time) {
  return {
    id: number === '1' ? '42929677-a71a-49e7-81da-52d3fdf00001' : randomUUID(), type: 'chapter',
    attributes: { chapter: number, translatedLanguage: 'pt-br', publishAt: time, updatedAt: time },
  };
}

function collection(data, params) {
  const limit = Number(params.get('limit') ?? 20);
  const offset = Number(params.get('offset') ?? 0);
  return { result: 'ok', response: 'collection', data: data.slice(offset, offset + limit),
    total: data.length, offset, limit };
}

createServer((request, response) => {
  const { pathname, searchParams } = new URL(request.url, 'http://127.0.0.1');
  function reply(status, body) {
    response.writeHead(status, { 'content-type': 'application/json' });
    response.end(JSON.stringify(body));
  }
  if (request.method === 'POST' && pathname === '/release') {
    const number = searchParams.get('chapter');
    if (!/^\d{8}$/.test(number ?? '')) return reply(400, {});
    if (!releases.some(item => item.attributes.chapter === number)) {
      releases.push(chapter(number, new Date().toISOString()));
    }
    return reply(201, {});
  }
  if (request.method !== 'GET') return reply(405, {});
  if (pathname === '/health') return reply(200, {});
  if (pathname === '/manga') {
    if (searchParams.get('title') === 'Falha simulada') return reply(503, { result: 'error' });
    return reply(200, collection([manga], searchParams));
  }
  if (pathname === `/manga/${manga.id}`) {
    return reply(200, { result: 'ok', response: 'entity', data: manga });
  }
  if (pathname === `/manga/${manga.id}/feed`) {
    const since = searchParams.get('publishAtSince') ?? searchParams.get('updatedAtSince');
    const cutoff = since ? Date.parse(`${since}Z`) : Number.NEGATIVE_INFINITY;
    return reply(200, collection(releases.filter(item => Date.parse(item.attributes.publishAt) >= cutoff), searchParams));
  }
  return reply(404, {});
}).listen(Number(process.env['MANGA_FIXTURE_PORT'] ?? 18083), '127.0.0.1');
