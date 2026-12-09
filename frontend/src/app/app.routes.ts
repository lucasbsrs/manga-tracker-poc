import { Routes } from '@angular/router';
import { Account, Feed } from './account';
import { Catalog, Details, Library } from './catalog';
import { Invite, SignIn, signedIn } from './session';

export const routes: Routes = [
  { path: 'entrar', component: SignIn, title: 'Entrar · Manga Tracker' },
  { path: 'convite', component: Invite, title: 'Convite · Manga Tracker' },
  { path: '', pathMatch: 'full', component: Feed, canActivate: [signedIn], title: 'Feed · Manga Tracker' },
  { path: 'buscar', component: Catalog, canActivate: [signedIn], title: 'Busca · Manga Tracker' },
  { path: 'biblioteca', component: Library, canActivate: [signedIn], title: 'Biblioteca · Manga Tracker' },
  { path: 'mangas/:id', component: Details, canActivate: [signedIn], title: 'Obra · Manga Tracker' },
  { path: 'perfil', component: Account, canActivate: [signedIn], title: 'Perfil · Manga Tracker' },
  { path: '**', redirectTo: '' },
];
