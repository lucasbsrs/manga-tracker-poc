import { HttpErrorResponse } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Api, Chapter, Entry, Job, Manga, Page, Pending, RequestState, Result, title } from './api';
import { historyLabels, libraryStatuses, Pager } from './ui';

@Component({
  imports: [FormsModule, RouterLink, Pager, DatePipe],
  template: `
    <header class="page-heading"><h1>Buscar mangás</h1></header>
    <form class="panel filters" (ngSubmit)="submit()">
      <label>Título <input name="q" [(ngModel)]="query" required minlength="2" maxlength="120" type="search"></label>
      <label>Fonte <select name="source" [(ngModel)]="source">
        <option value="local">Catálogo local</option><option value="external">MangaDex</option>
      </select></label>
      <button class="primary" [disabled]="request.busy()">Buscar</button>
    </form>
    @if (request.busy()) { <p role="status">Buscando obras…</p> }
    @if (providerUnavailable()) {
      <div class="panel">
        <p role="alert">
          A busca no MangaDex está temporariamente indisponível. Sua biblioteca continua acessível.
          @if (retryAt(); as time) { Tente novamente a partir de {{ time | date:'dd/MM/yyyy HH:mm:ss' }}. }
          @else { Tente novamente mais tarde. }
        </p>
        <a routerLink="/biblioteca">Abrir minha biblioteca</a>
      </div>
    } @else if (request.error()) { <p role="alert">{{ request.error() }}</p> }
    @if (action.error()) { <p role="alert">{{ action.error() }}</p> }
    @if (results; as page) {
      @if (!page.data.length) {
        <p class="panel" role="status">Nenhuma obra encontrada. Altere o título ou a fonte da busca.</p>
      }
      <ul class="cards">
        @for (item of page.data; track item.provider + item.externalId) {
          <li class="panel list-row">
            <div>
              @if (item.id) { <a [routerLink]="['/mangas', item.id]">{{ title(item.title) }}</a> }
              @else { <strong>{{ title(item.title) }}</strong> }
              <p class="muted">Fonte dos metadados: {{ item.provider }}</p>
            </div>
            <button type="button" [disabled]="action.busy()"
              [attr.aria-label]="'Seguir ' + title(item.title)" (click)="follow(item)">Seguir</button>
          </li>
        }
      </ul>
      <app-pager [page]="page.page" [hasMore]="page.hasMore" [busy]="request.busy()" (change)="search($event)" />
    }
  `,
})
export class Catalog {
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly title = title;
  readonly request = new RequestState();
  readonly action = new RequestState();
  readonly providerUnavailable = signal(false);
  readonly retryAt = signal<Date | null>(null);
  query = '';
  source = 'local';
  results?: Page<Result>;
  private submitted = { q: '', source: 'local' };

  submit() {
    this.submitted = { q: this.query.trim(), source: this.source };
    return this.search(0);
  }

  search(page: number) {
    return this.request.run(async () => {
      this.providerUnavailable.set(false);
      this.retryAt.set(null);
      const filters = { ...this.submitted, page };
      if (filters.q.length < 2) {
        this.request.error.set('Informe pelo menos dois caracteres.');
        return;
      }
      try {
        this.results = await this.api.get<Page<Result>>('/catalog/search', filters);
      } catch (error) {
        if (filters.source !== 'external' || !(error instanceof HttpErrorResponse) || error.status !== 503) {
          throw error;
        }
        this.providerUnavailable.set(true);
        const after = error.headers.get('Retry-After')?.trim();
        if (after) {
          const now = Date.now();
          const deadline = /^\d+$/.test(after) ? now + Number(after) * 1000 : Date.parse(after);
          const time = new Date(Math.max(now, deadline));
          if (Number.isFinite(time.getTime())) this.retryAt.set(time);
        }
      }
    });
  }

  follow(item: Result) {
    return this.action.run(async () => {
      const followed = await this.api.write<Entry>('POST', '/me/library',
        item.id ? { mangaId: item.id } : { provider: item.provider, externalId: item.externalId });
      await this.router.navigate(['/mangas', followed.mangaId]);
    });
  }
}

@Component({
  imports: [FormsModule, RouterLink, Pager],
  template: `
    <header class="page-heading"><h1>Minha biblioteca</h1></header>
    <form class="panel filters" (ngSubmit)="filter()">
      <label>Status <select name="status" [(ngModel)]="status">
        <option value="">Todos</option>
        @for (option of statuses; track option[0]) { <option [value]="option[0]">{{ option[1] }}</option> }
      </select></label>
      <button [disabled]="request.busy()">Filtrar</button>
    </form>
    @if (request.busy()) { <p role="status">Carregando biblioteca…</p> }
    @if (request.error()) { <p role="alert">{{ request.error() }}</p> }
    @if (page; as list) {
      @if (!list.data.length) { <p class="panel">Nenhuma obra neste filtro. <a routerLink="/buscar">Buscar mangás</a></p> }
      <ul class="cards">
        @for (item of list.data; track item.mangaId) {
          <li class="panel list-row">
            <a [routerLink]="['/mangas', item.mangaId]">{{ caption(item.mangaId) }}</a>
            <span class="muted">{{ statusLabel(item.status) }}</span>
          </li>
        }
      </ul>
      <app-pager [page]="list.page" [hasMore]="list.hasMore" [busy]="request.busy()" (change)="load($event)" />
    }
  `,
})
export class Library {
  private readonly api = inject(Api);
  readonly request = new RequestState();
  readonly statuses = libraryStatuses;
  status = '';
  private appliedStatus = '';
  page?: Page<Entry>;
  captions = new Map<number, string>();

  constructor() { void this.load(0); }

  caption(id: number) { return this.captions.get(id) ?? `Obra #${id}`; }
  statusLabel(status: string) { return this.statuses.find(([code]) => code === status)?.[1] ?? status; }

  filter() {
    this.appliedStatus = this.status;
    return this.load(0);
  }

  load(page: number) {
    return this.request.run(async () => {
      const result = await this.api.get<Page<Entry>>('/me/library',
        this.appliedStatus ? { page, status: this.appliedStatus } : { page });
      const missing = result.data.filter(item => !this.captions.has(item.mangaId));
      const details = await Promise.allSettled(missing.map(item => this.api.get<Manga>(`/mangas/${item.mangaId}`)));
      details.forEach((detail, index) => {
        if (detail.status === 'fulfilled') this.captions.set(missing[index].mangaId, title(detail.value.title));
      });
      this.page = result;
    });
  }
}

@Component({
  imports: [FormsModule, Pager],
  templateUrl: './details.html',
})
export class Details {
  private readonly api = inject(Api);
  readonly id = Number(inject(ActivatedRoute).snapshot.paramMap.get('id'));
  readonly request = new RequestState();
  readonly reading = new RequestState();
  readonly action = new RequestState();
  readonly title = title;
  readonly historyLabels = historyLabels;
  readonly statuses = libraryStatuses;
  manga?: Manga;
  entry: Entry | null = null;
  job?: Job;
  pending?: Pending;
  page = 0;
  size = 20;
  language = '';
  private appliedLanguage = '';
  undo: Chapter[] = [];
  private readonly path = `/me/library/${this.id}`;

  constructor() { void this.refresh(); }

  refresh() {
    return this.request.run(async () => {
      this.manga = await this.api.get<Manga>(`/mangas/${this.id}`);
      try {
        this.entry = await this.api.get<Entry>(this.path);
      } catch (error) {
        if (!(error instanceof HttpErrorResponse) || error.status !== 404) throw error;
        this.entry = null;
        this.pending = undefined;
        this.job = undefined;
        this.undo = [];
        return;
      }
      await this.loadPending(this.page);
      this.job = await this.api.get<Job>(`${this.path}/history-job`);
    });
  }

  follow() {
    return this.action.run(async () => {
      await this.api.write('POST', '/me/library', { mangaId: this.id });
      await this.refresh();
    });
  }

  update(status: string) {
    return this.action.run(async () => {
      this.entry = await this.api.write<Entry>('PATCH', this.path, { status });
    });
  }

  unfollow() {
    return this.action.run(async () => {
      await this.api.write('DELETE', this.path);
      await this.refresh();
    });
  }

  retry() {
    return this.action.run(async () => {
      this.job = await this.api.write<Job>('POST', `${this.path}/history-job/retry`);
    });
  }

  filter() {
    this.appliedLanguage = this.language.trim().toLowerCase();
    return this.loadPending(0);
  }

  loadPending(page: number) {
    return this.reading.run(() => this.fetchPending(page));
  }

  private async fetchPending(page: number) {
    const pagination = { page, size: this.size };
    this.pending = await this.api.get<Pending>(`${this.path}/pending`,
      this.appliedLanguage ? { ...pagination, language: this.appliedLanguage } : pagination);
    this.page = page;
    if (!this.pending.data.length && page > 0) await this.fetchPending(page - 1);
  }

  mark(chapter: Chapter, read: boolean) {
    return this.action.run(async () => {
      await this.api.write(read ? 'PUT' : 'DELETE', `${this.path}/chapters/${chapter.chapterId}/read`);
      this.undo = read ? [chapter, ...this.undo] : this.undo.filter(item => item.chapterId !== chapter.chapterId);
      await this.loadPending(this.page);
    });
  }
}
