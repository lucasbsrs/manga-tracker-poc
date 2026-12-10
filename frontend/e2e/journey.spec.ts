import { execFileSync } from 'node:child_process';
import { createHash, randomBytes, randomInt } from 'node:crypto';
import { expect, test } from '@playwright/test';

function testDatabase(sql: string) {
  return execFileSync('docker', ['exec', 'manga-tracker-m5-postgres-1', 'psql', '-X', '-v', 'ON_ERROR_STOP=1',
    '-U', 'manga_tracker', '-d', 'manga_tracker_m5', '-c', sql], { encoding: 'utf8' });
}

test('convite, login, busca, biblioteca, histórico, leitura, feed e logout', async ({ page, request, baseURL }, info) => {
  if (!baseURL || !['localhost', '127.0.0.1'].includes(new URL(baseURL).hostname)) {
    throw new Error('O teste exige uma origem em loopback.');
  }
  const invite = randomBytes(32).toString('base64url');
  const hash = createHash('sha256').update(invite).digest('hex');
  testDatabase(`INSERT INTO invitation (token_hash, expires_at) VALUES ('${hash}', CURRENT_TIMESTAMP + INTERVAL '15 minutes')`);
  const login = `leitor-e2e-${info.project.name}-${Date.now()}`;
  const password = 'Senha-do-teste-local-42';
  const expectedRelease = randomInt(10_000_000, 99_999_999).toString();

  await page.goto('/biblioteca');
  await expect(page).toHaveURL(/\/entrar/);
  await expect(page.getByRole('heading', { name: 'Entrar' })).toBeVisible();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Ir para o conteúdo' })).toBeFocused();
  await page.getByRole('link', { name: 'Tenho um convite' }).click();
  await page.getByLabel('Código do convite').fill(invite);
  await page.getByLabel('Usuário').fill(login);
  await page.getByLabel('Senha').fill(password);
  await page.getByRole('button', { name: 'Criar conta' }).click();
  await expect(page.getByRole('status')).toContainText('Conta criada');

  await page.getByRole('link', { name: 'Ir para o login' }).click();
  await page.getByLabel('Usuário').fill(login);
  await page.getByLabel('Senha').fill(password);
  await page.getByRole('button', { name: 'Entrar', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Seus lançamentos' })).toBeVisible();
  await expect(page.getByText('Nenhum lançamento neste filtro.')).toBeVisible();
  expect((await page.context().cookies()).find(cookie => cookie.name === 'JSESSIONID'))
    .toMatchObject({ secure: true, httpOnly: true, sameSite: 'Lax' });

  await page.getByRole('link', { name: 'Buscar', exact: true }).click();
  await page.getByLabel('Título').fill('Atlas');
  await page.getByLabel('Fonte').selectOption('external');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await page.getByRole('button', { name: 'Seguir Atlas da Meia-Noite' }).click();
  await expect(page.getByRole('heading', { name: 'Atlas da Meia-Noite' })).toBeVisible();
  await expect.poll(async () => {
    await page.getByRole('button', { name: 'Atualizar histórico' }).click();
    return page.getByRole('button', { name: 'Marcar como lido' }).count();
  }, { timeout: 25_000, intervals: [500, 1000, 1600] }).toBeGreaterThanOrEqual(1);
  await expect(page.getByText('Histórico importado', { exact: true })).toBeVisible();

  await page.getByLabel('Idioma', { exact: true }).fill('ja');
  await page.getByRole('button', { name: 'Filtrar', exact: true }).click();
  await expect(page.getByText('Nenhum capítulo conhecido neste idioma.')).toBeVisible();
  await expect(page.getByText('Total oficial desconhecido.')).toBeVisible();
  await page.getByLabel('Idioma', { exact: true }).fill('pt-br');
  await page.getByRole('button', { name: 'Filtrar', exact: true }).click();
  const chapter = page.getByRole('listitem').filter({ has: page.getByText('Capítulo 1', { exact: true }) });
  await chapter.getByRole('button', { name: 'Marcar como lido' }).click();
  await expect(page.getByText('Capítulo 1 · Lido nesta visita')).toBeVisible();
  await page.getByRole('button', { name: 'Desmarcar leitura' }).click();
  await expect(chapter).toBeVisible();
  await chapter.getByRole('button', { name: 'Marcar como lido' }).click();
  await expect(page.getByText('Capítulo 1 · Lido nesta visita')).toBeVisible();

  await page.getByLabel('Status na biblioteca').selectOption('READING');
  await page.getByRole('link', { name: 'Biblioteca', exact: true }).click();
  await expect(page.getByRole('link', { name: 'Atlas da Meia-Noite' })).toBeVisible();
  await page.getByLabel('Status').selectOption('READING');
  await page.getByRole('button', { name: 'Filtrar', exact: true }).click();
  await expect(page.getByRole('listitem').getByText('Lendo', { exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Perfil', exact: true }).click();
  await page.getByLabel('Nome de exibição').fill('Leitor de teste');
  await page.getByRole('button', { name: 'Salvar perfil' }).click();
  await expect(page.getByRole('status')).toHaveText('Perfil salvo.');

  await page.getByRole('link', { name: 'Buscar', exact: true }).click();
  await page.getByLabel('Título').fill('Falha simulada');
  await page.getByLabel('Fonte').selectOption('external');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('temporariamente indisponível');
  await expect(page.getByRole('alert')).toContainText('Sua biblioteca continua acessível');
  await page.getByRole('link', { name: 'Abrir minha biblioteca' }).click();
  await expect(page.getByRole('link', { name: 'Atlas da Meia-Noite' })).toBeVisible();

  const fixture = process.env['MANGA_FIXTURE_URL'] ?? 'http://127.0.0.1:18083';
  expect((await request.post(`${fixture}/release?chapter=${expectedRelease}`)).ok()).toBe(true);
  testDatabase("UPDATE manga SET next_sync_at = CURRENT_TIMESTAMP WHERE external_id = '503df0d0-bad1-4be4-b87f-6c57db09a04c'");
  await page.getByRole('link', { name: 'Feed', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Seus lançamentos' })).toBeVisible();
  await expect.poll(async () => {
    await page.reload();
    await expect(page.getByRole('heading', { name: 'Seus lançamentos' })).toBeVisible();
    return page.getByText(`Capítulo ${expectedRelease} · pt-br`, { exact: true }).isVisible();
  }, { timeout: 25_000, intervals: [700, 1400, 2000] }).toBe(true);
  await expect(page.getByText('Capítulo 1 · pt-br', { exact: true })).toHaveCount(0);
  await page.getByLabel('Idioma', { exact: true }).fill('en');
  await page.getByRole('button', { name: 'Filtrar', exact: true }).click();
  await expect(page.getByText('Nenhum lançamento neste filtro.')).toBeVisible();
  expect(await page.evaluate(() => localStorage.length)).toBe(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.getByRole('button', { name: 'Sair', exact: true }).click();
  await expect(page).toHaveURL(/\/entrar/);
  expect((await page.request.get('/api/me')).status()).toBe(401);
});
