import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { Api, errorMessage, RequestState, title } from './api';

describe('Manga Tracker API', () => {
  let api: Api;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(Api);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => {
    try { http.verify(); } finally { TestBed.resetTestingModule(); }
  });

  it('gets the current CSRF token before each mutation and uses the server header', async () => {
    for (const token of ['first', 'rotated']) {
      const request = api.write('PUT', '/me/library/42/chapters/3/read');
      http.expectOne('/api/auth/csrf').flush({ token, headerName: 'X-CSRF-TOKEN' });
      await new Promise(resolve => setTimeout(resolve, 0));
      const write = http.expectOne('/api/me/library/42/chapters/3/read');
      expect(write.request.method).toBe('PUT');
      expect(write.request.headers.get('X-CSRF-TOKEN')).toBe(token);
      write.flush(null, { status: 204, statusText: 'No Content' });
      await request;
    }
  });

  it('keeps filter characters inside the query parameter', async () => {
    const request = api.get('/catalog/search', { q: 'A & B', page: 2 });
    const search = http.expectOne(req => req.url === '/api/catalog/search');
    expect(search.request.params.get('q')).toBe('A & B');
    expect(search.request.params.get('page')).toBe('2');
    search.flush({ data: [] });
    await request;
  });

  it('localizes titles and exposes provider errors without the raw server body', () => {
    expect(title({ en: 'Title', 'pt-br': 'Título' })).toBe('Título');
    expect(title({ ja: '題' })).toBe('題');
    expect(title({})).toBe('Título indisponível');
    expect(errorMessage(new HttpErrorResponse({ status: 503, error: 'upstream details' })))
      .toContain('temporariamente indisponível');
  });

  it('releases the busy state after a failed request', async () => {
    const request = new RequestState();
    await request.run(async () => { throw new HttpErrorResponse({ status: 429 }); });
    expect(request.error()).toContain('Limite');
    expect(request.busy()).toBe(false);
    await request.run(async () => {});
    expect(request.error()).toBe('');
  });
});
