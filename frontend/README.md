# Manga Tracker Web

O frontend usa Angular 22 e foi validado com Node 24 LTS. O backend e suas migrations permanecem no projeto Maven na raiz. [Compatibilidade do Angular](https://angular.dev/reference/versions)

## Desenvolvimento

Com o Spring Boot escutando na porta 8080, execute em `frontend/`.

```powershell
npm ci
npm start
```

Acesse `http://localhost:4200`. O servidor Angular encaminha `/api/**` ao backend. Use a variável `MANGA_API_URL` para apontar a outra porta local. Para entrar pela primeira vez, aceite um convite emitido pelo backend. As mutações buscam o token CSRF corrente e o navegador envia o cookie de sessão da mesma origem.

## Build estático e Caddy

Na pasta `frontend/`, execute `npm run build`, seguido de `caddy run --config Caddyfile --adapter caddyfile`. O padrão local é `http://localhost:8081` com Spring Boot em `127.0.0.1:8080`. O Caddy serve `dist/manga-tracker/browser`, encaminha `/api/*` ao Spring Boot e devolve o HTML da aplicação para URLs do Angular. É possível configurar essas opções com `MANGA_SITE`, `MANGA_UPSTREAM` e `MANGA_WEB_ROOT`. Para deploy, use um domínio HTTPS.

## Testes

`npm test -- --watch=false` executa a suíte unitária. A suíte Playwright exercita a API real com uma fonte MangaDex simulada e um PostgreSQL isolado. Ela emite convites nesse banco, injeta uma publicação na fonte e torna a obra elegível para o próximo ciclo do scheduler.

Em PowerShell, na raiz do repositório, prepare a aplicação e o banco.

```powershell
$env:POSTGRES_PORT = '55441'
$env:POSTGRES_DB = 'manga_tracker_m5'
docker compose -p manga-tracker-m5 up -d --wait postgres
mvn -B -ntp -DskipTests package
```

Em um terminal na pasta `frontend/`, rode `npm run fixture`. Na raiz, com as mesmas variáveis de banco, inicie o Spring Boot para o teste.

```powershell
java -jar target/manga-tracker-poc-0.1.0.jar --server.port=18084 --mangadex.base-url=http://127.0.0.1:18083 --tracker.history.initial-delay=PT1S --tracker.history.poll-interval=PT1S --tracker.sync.initial-delay=PT1S --tracker.sync.poll-interval=PT2S
```

Em outro terminal na pasta `frontend/`, defina `$env:MANGA_API_URL = 'http://127.0.0.1:18084'` e rode `npm start`. Para testar o build estático, defina `$env:MANGA_UPSTREAM = '127.0.0.1:18084'` no terminal do Caddy e `$env:MANGA_TEST_URL = 'http://localhost:8081'` no terminal do Playwright.

Por fim, em `frontend/`, instale o navegador e execute a suíte.

```powershell
npx playwright install chromium
npm run e2e
```
