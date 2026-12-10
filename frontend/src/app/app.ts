import { Component, inject } from '@angular/core';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Api, RequestState } from './api';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <a class="skip-link" href="#conteudo">Ir para o conteúdo</a>
    <header class="site-header">
      <div class="site-bar">
        <a class="brand" [routerLink]="api.profile() ? '/' : '/entrar'"><span class="brand-mark" aria-hidden="true">M</span> Manga Tracker</a>
        @if (api.profile()) {
          <nav class="navigation" aria-label="Navegação principal">
            <a routerLink="/" routerLinkActive="active" [routerLinkActiveOptions]="{ exact: true }" ariaCurrentWhenActive="page">Feed</a>
            <a routerLink="/buscar" routerLinkActive="active" ariaCurrentWhenActive="page">Buscar</a>
            <a routerLink="/biblioteca" routerLinkActive="active" ariaCurrentWhenActive="page">Biblioteca</a>
            <a routerLink="/perfil" routerLinkActive="active" ariaCurrentWhenActive="page">Perfil</a>
          </nav>
          <button class="sign-out" type="button" [disabled]="request.busy()" (click)="logout()">Sair</button>
        }
      </div>
    </header>
    <main id="conteudo" tabindex="-1">
      @if (request.error()) { <p role="alert">{{ request.error() }}</p> }
      <router-outlet />
      @if (api.profile()) {
        <footer class="muted source-credit">Metadados fornecidos pelo <a href="https://mangadex.org/">MangaDex</a>.</footer>
      }
    </main>
  `,
})
export class App {
  readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly request = new RequestState();

  logout() {
    return this.request.run(async () => {
      await this.api.write('POST', '/auth/logout');
      this.api.profile.set(null);
      await this.router.navigateByUrl('/entrar');
    });
  }
}
