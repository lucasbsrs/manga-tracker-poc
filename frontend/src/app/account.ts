import { DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { Api, Page, Profile, Release, RequestState, title } from './api';
import { Pager } from './ui';

@Component({
  imports: [FormsModule, RouterLink, DatePipe, Pager],
  template: `
    <header class="page-heading"><h1>Seus lançamentos</h1></header>
    <form class="panel filters" (ngSubmit)="filter()">
      <label>Idioma <input name="language" [(ngModel)]="language" placeholder="Idiomas preferidos" maxlength="12"></label>
      <button [disabled]="request.busy() || action.busy()">Filtrar</button>
    </form>
    @if (request.busy()) { <p role="status">Carregando lançamentos…</p> }
    @if (request.error()) { <p role="alert">{{ request.error() }}</p> }
    @if (action.error()) { <p role="alert">{{ action.error() }}</p> }
    @if (page; as result) {
      @if (!result.data.length) {
        <p class="panel">Nenhum lançamento neste filtro. <a routerLink="/buscar">Buscar obras para seguir</a></p>
      }
      <ul class="cards">
        @for (item of result.data; track item.chapterId + ':' + item.language) {
          <li class="panel list-row">
            <div>
              <a [routerLink]="['/mangas', item.mangaId]">{{ title(item.title) }}</a>
              <p>{{ item.number ? 'Capítulo ' + item.number : 'Extra' }} · {{ item.language }}</p>
              <p class="muted"><time [attr.datetime]="item.publishedAt">{{ item.publishedAt | date:'dd/MM/yyyy HH:mm' }}</time></p>
            </div>
            <button type="button" [disabled]="request.busy() || action.busy()" (click)="mark(item)">
              {{ item.read ? 'Desmarcar leitura' : 'Marcar como lido' }}
            </button>
          </li>
        }
      </ul>
      <app-pager [page]="result.page" [hasMore]="result.hasMore" [busy]="request.busy() || action.busy()" (change)="load($event)" />
    }
  `,
})
export class Feed {
  private readonly api = inject(Api);
  readonly request = new RequestState();
  readonly action = new RequestState();
  readonly title = title;
  page?: Page<Release>;
  language = '';
  private applied = '';

  constructor() { void this.load(0); }

  filter() {
    this.applied = this.language.trim().toLowerCase();
    return this.load(0);
  }

  load(page: number) {
    return this.request.run(async () => {
      this.page = await this.api.get<Page<Release>>('/me/feed', this.applied ? { page, language: this.applied } : { page });
    });
  }

  mark(item: Release) {
    return this.action.run(async () => {
      await this.api.write(item.read ? 'DELETE' : 'PUT',
        `/me/library/${item.mangaId}/chapters/${item.chapterId}/read`);
      await this.load(this.page?.page ?? 0);
    });
  }
}

@Component({
  imports: [FormsModule],
  template: `
    <header class="page-heading"><h1>Perfil</h1></header>
    @if (initial.busy()) { <p role="status">Carregando preferências…</p> }
    @if (initial.error()) { <p role="alert">{{ initial.error() }}</p> }
    @if (loaded) {
      <form class="panel stack" (ngSubmit)="saveProfile()">
        <h2>Dados da conta</h2>
        <p>Usuário: {{ api.profile()?.login }}</p>
        <label>Nome de exibição <input name="displayName" [(ngModel)]="displayName" maxlength="80" autocomplete="nickname"></label>
        <button class="primary" [disabled]="request.busy()">Salvar perfil</button>
      </form>
      <form class="panel stack" (ngSubmit)="saveLanguages()">
        <h2>Preferências</h2>
        <label>Idiomas, em ordem de preferência
          <input name="languages" [(ngModel)]="languages" aria-describedby="idiomas">
        </label>
        <p id="idiomas" class="muted">Separe até cinco códigos por vírgula. Exemplo: pt-br, en.</p>
        <button class="primary" [disabled]="request.busy()">Salvar idiomas</button>
      </form>
      <section class="panel stack">
        <h2>Seus dados</h2>
        <button type="button" [disabled]="request.busy()" (click)="download()">Exportar meus dados</button>
        <details>
          <summary>Excluir minha conta</summary>
          <form class="stack" (ngSubmit)="remove()">
            <p>A exclusão remove a conta, a biblioteca e o progresso de leitura.</p>
            <label>Confirme sua senha <input name="password" [(ngModel)]="password" type="password" autocomplete="current-password" required></label>
            <button [disabled]="request.busy() || !password">Excluir conta definitivamente</button>
          </form>
        </details>
      </section>
    }
    @if (notice) { <p role="status">{{ notice }}</p> }
    @if (request.error()) { <p role="alert">{{ request.error() }}</p> }
  `,
})
export class Account {
  readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly request = new RequestState();
  readonly initial = new RequestState();
  loaded = false;
  displayName = '';
  languages = '';
  password = '';
  notice = '';

  constructor() {
    void this.initial.run(async () => {
      const preferences = await this.api.get<{ languages: string[] }>('/me/preferences');
      this.displayName = this.api.profile()?.displayName ?? '';
      this.languages = preferences.languages.join(', ');
      this.loaded = true;
    });
  }

  saveProfile() {
    return this.request.run(async () => {
      this.notice = '';
      this.api.profile.set(await this.api.write<Profile>('PATCH', '/me', { displayName: this.displayName.trim() }));
      this.notice = 'Perfil salvo.';
    });
  }

  saveLanguages() {
    return this.request.run(async () => {
      this.notice = '';
      const languages = this.languages.split(',').map(language => language.trim().toLowerCase()).filter(Boolean);
      const updated = await this.api.write<{ languages: string[] }>('PATCH', '/me/preferences', { languages });
      this.languages = updated.languages.join(', ');
      this.notice = 'Preferências salvas.';
    });
  }

  download() {
    return this.request.run(async () => {
      this.notice = '';
      const data = await this.api.get('/me/data');
      const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }));
      const link = document.createElement('a');
      link.href = url;
      link.download = 'manga-tracker-dados.json';
      link.click();
      setTimeout(() => URL.revokeObjectURL(url), 1_000);
    });
  }

  remove() {
    return this.request.run(async () => {
      this.notice = '';
      await this.api.write('DELETE', '/me/data', { password: this.password });
      this.password = '';
      this.api.profile.set(null);
      await this.router.navigateByUrl('/entrar');
    });
  }
}
