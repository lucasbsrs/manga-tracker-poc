import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

export type Titles = Record<string, string>;
export type Profile = { id: number; login: string; displayName: string | null };
export type Page<T> = { data: T[]; page: number; size: number; hasMore: boolean };
export type Result = { id: number | null; provider: string; externalId: string; title: Titles };
export type Manga = { title: Titles; provider: string; originalLanguage: string | null;
  chapterHistoryStatus: string; coverage: { knownChapters: number; publications: number;
    officialTotal: number | null; languages: { language: string; knownChapters: number }[] } };
export type Job = { status: string; resultCode: string | null };
export type Entry = { mangaId: number; status: string };
export type Chapter = { chapterId: number; volume: string | null; number: string | null };
export type Pending = { data: Chapter[]; language: string; knownChapters: number; readChapters: number;
  pendingChapters: number; officialTotal: number | null };
export type Release = Chapter & { mangaId: number; title: Titles; language: string; publishedAt: string; read: boolean };

export function title(titles: Titles): string {
  return titles['pt-br'] ?? titles['en'] ?? Object.values(titles)[0] ?? 'Título indisponível';
}

export function errorMessage(error: unknown): string {
  const status = error instanceof HttpErrorResponse ? error.status : undefined;
  switch (status) {
    case 400: return 'Confira os dados informados e tente novamente.';
    case 401: return 'Confira suas credenciais ou entre novamente.';
    case 403: return 'A operação não foi autorizada. Atualize a página e tente novamente.';
    case 404: return 'O item solicitado não está disponível.';
    case 409: return 'A operação já foi solicitada ou os dados mudaram. Atualize a página.';
    case 429: return 'Limite de solicitações atingido. Aguarde antes de tentar novamente.';
    case 502:
    case 503:
    case 504: return 'O serviço está temporariamente indisponível. Tente novamente mais tarde.';
    default: return 'Não foi possível concluir a operação. Tente novamente.';
  }
}

@Injectable({ providedIn: 'root' })
export class Api {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  readonly profile = signal<Profile | null>(null);

  async get<T>(path: string, params: Record<string, string | number> = {}, allowAnonymous = false): Promise<T> {
    return this.authorized(firstValueFrom(this.http.get<T>(`/api${path}`, { params })), allowAnonymous);
  }

  async write<T>(method: 'POST' | 'PATCH' | 'PUT' | 'DELETE', path: string, body?: unknown,
                 allowAnonymous = false): Promise<T> {
    const csrf = await this.get<{ token: string; headerName: string }>('/auth/csrf');
    return this.authorized(firstValueFrom(this.http.request<T>(method, `/api${path}`, {
      body, headers: { [csrf.headerName]: csrf.token },
    })), allowAnonymous);
  }

  private async authorized<T>(request: Promise<T>, allowAnonymous: boolean): Promise<T> {
    try {
      return await request;
    } catch (error) {
      if (!allowAnonymous && error instanceof HttpErrorResponse && error.status === 401) {
        this.profile.set(null);
        void this.router.navigateByUrl('/entrar');
      }
      throw error;
    }
  }
}

export class RequestState {
  readonly busy = signal(false);
  readonly error = signal('');

  async run(action: () => Promise<void>): Promise<void> {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      await action();
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.busy.set(false);
    }
  }
}
