import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Api } from './api';
import { Details } from './catalog';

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
        { provide: Api, useValue: { get: vi.fn(async (path: string) => responses[path]) } },
      ],
    });
    const fixture = TestBed.createComponent(Details);
    await vi.waitFor(() => {
      const host: HTMLElement = fixture.nativeElement;
      expect(host.textContent).toContain('Histórico parcial');
      expect(host.textContent).toContain('Capítulo 1.5');
      expect(host.textContent).toContain('Marcar como lido');
    });
  });
});
