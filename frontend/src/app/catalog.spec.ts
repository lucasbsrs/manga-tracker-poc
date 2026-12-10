import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Api } from './api';
import { Catalog, Details } from './catalog';

describe('Busca externa', () => {
  afterEach(() => TestBed.resetTestingModule());

  it.each(['120', 'Wed, 01 Jan 2053 10:00:00 GMT', null])('orienta após 503 com Retry-After %s', async value => {
    const headers = value ? new HttpHeaders({ 'Retry-After': value }) : new HttpHeaders();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        { provide: Api, useValue: { get: vi.fn().mockRejectedValue(new HttpErrorResponse({ status: 503, headers })) } },
      ],
    });
    const fixture = TestBed.createComponent(Catalog);
    const component = fixture.componentInstance;
    component.query = 'Atlas';
    component.source = 'external';
    await component.submit();
    await fixture.whenStable();
    const host: HTMLElement = fixture.nativeElement;
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('Sua biblioteca continua acessível');
    expect(host.querySelector('a')?.getAttribute('href')).toBe('/biblioteca');
    expect(host.textContent?.includes('Tente novamente a partir de')).toBe(Boolean(value));
  });
});

describe('Detalhes da obra', () => {
  afterEach(() => TestBed.resetTestingModule());

  it('exibe a cobertura parcial sem esconder capítulos conhecidos', async () => {
    const responses: Record<string, unknown> = {
      '/mangas/42': {
        title: { 'pt-br': 'Atlas' }, provider: 'mangadex', originalLanguage: 'ja', chapterHistoryStatus: 'PARTIAL',
        coverage: { knownChapters: 1, publications: 1, officialTotal: null, languages: [] },
      },
      '/me/library/42': { mangaId: 42, status: 'READING' },
      '/me/library/42/history-job': { status: 'PARTIAL', resultCode: 'HISTORY_PARTIAL' },
      '/me/library/42/pending': {
        data: [{ chapterId: 3, number: '1.5', volume: null }],
        language: 'pt-br', knownChapters: 1, readChapters: 0, pendingChapters: 1, officialTotal: null,
      },
    };
    TestBed.configureTestingModule({
      providers: [
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: convertToParamMap({ id: '42' }) } } },
        { provide: Api, useValue: { get: vi.fn(async (path: string, filters?: { language?: string }) =>
          path.endsWith('/pending') && filters?.language === 'en'
            ? { data: [], language: 'en', knownChapters: 0, readChapters: 0, pendingChapters: 0, officialTotal: null }
            : responses[path]) } },
      ],
    });
    const fixture = TestBed.createComponent(Details);
    await vi.waitFor(() => {
      const host: HTMLElement = fixture.nativeElement;
      expect(host.textContent).toContain('Histórico parcial');
      expect(host.textContent).toContain('Capítulo 1.5');
      expect(host.textContent).toContain('Marcar como lido');
    });
    fixture.componentInstance.language = 'en';
    await fixture.componentInstance.filter();
    await fixture.whenStable();
    const host: HTMLElement = fixture.nativeElement;
    expect(host.textContent).toContain('Nenhum capítulo conhecido neste idioma');
    expect(host.textContent).toContain('Total oficial desconhecido');
    expect(host.textContent).not.toContain('Nenhum capítulo pendente neste idioma');
  });
});
