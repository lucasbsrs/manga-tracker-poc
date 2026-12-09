import { Component, inject } from '@angular/core';
import { ActivatedRoute, CanActivateFn, Router, RouterLink } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { Api, Profile, RequestState } from './api';

export const signedIn: CanActivateFn = async () => {
  const api = inject(Api);
  const router = inject(Router);
  try {
    api.profile.set(await api.get<Profile>('/me', {}, true));
    return true;
  } catch (error) {
    api.profile.set(null);
    return router.createUrlTree(['/entrar'], {
      queryParams: error instanceof HttpErrorResponse && error.status === 401 ? {} : { indisponivel: '1' },
    });
  }
};

@Component({
  imports: [RouterLink],
  template: `
    <section class="auth panel">
      <h1>Entrar</h1>
      <form (submit)="submit($event)">
        <label>Usuário <input name="login" autocomplete="username" required></label>
        <label>Senha <input name="password" type="password" autocomplete="current-password" required></label>
        <button class="primary" [disabled]="request.busy()">Entrar</button>
      </form>
      @if (request.busy()) { <p role="status">Entrando…</p> }
      @if (request.error()) { <p role="alert">{{ request.error() }}</p> }
      <a routerLink="/convite">Tenho um convite</a>
    </section>`,
})
export class SignIn {
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  readonly request = new RequestState();

  constructor() {
    if (inject(ActivatedRoute).snapshot.queryParamMap.has('indisponivel')) {
      this.request.error.set('Não foi possível verificar a sessão. Tente novamente.');
    }
  }

  submit(event: SubmitEvent) {
    event.preventDefault();
    const form = event.currentTarget as HTMLFormElement;
    const data = new FormData(form);
    return this.request.run(async () => {
      this.api.profile.set(await this.api.write<Profile>('POST', '/auth/login', {
        login: String(data.get('login')).trim(), password: data.get('password'),
      }, true));
      form.reset();
      await this.router.navigateByUrl('/');
    });
  }
}

@Component({
  imports: [RouterLink],
  template: `
    <section class="auth panel">
      <h1>Aceitar convite</h1>
      <form (submit)="submit($event)">
        <label>Código do convite <input name="token" autocomplete="off" required></label>
        <label>Usuário <input name="login" autocomplete="username" minlength="3" maxlength="100"
          aria-describedby="usuario-convite" required></label>
        <p id="usuario-convite" class="muted">Use letras, números, pontos ou os caracteres _ @ + -.</p>
        <label>Senha <input name="password" type="password" autocomplete="new-password"
          minlength="12" maxlength="72" aria-describedby="senha-convite" required></label>
        <p id="senha-convite" class="muted">Use pelo menos 12 caracteres.</p>
        <button class="primary" [disabled]="request.busy() || accepted">Criar conta</button>
      </form>
      @if (request.busy()) { <p role="status">Criando conta…</p> }
      @if (request.error()) { <p role="alert">{{ request.error() }}</p> }
      @if (accepted) { <p role="status">Conta criada. Entre com seu usuário e senha.</p> }
      <a routerLink="/entrar">Ir para o login</a>
    </section>`,
})
export class Invite {
  private readonly api = inject(Api);
  readonly request = new RequestState();
  accepted = false;

  submit(event: SubmitEvent) {
    event.preventDefault();
    const form = event.currentTarget as HTMLFormElement;
    const data = new FormData(form);
    return this.request.run(async () => {
      if (this.accepted) return;
      await this.api.write('POST', '/auth/invite/accept', {
        token: String(data.get('token')).trim(), login: String(data.get('login')).trim(), password: data.get('password'),
      }, true);
      form.reset();
      this.accepted = true;
    });
  }
}
