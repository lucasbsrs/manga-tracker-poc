# Manga Tracker POC

Prova de conceito de rastreamento automático de lançamentos de mangás, inspirada no MangaTime. O objetivo é importar o histórico disponível no MangaDex, detectar novas publicações em ciclos de 15 minutos e medir quanto tempo leva até a primeira observação local.

A aplicação permite buscar e cadastrar obras do MangaDex no PostgreSQL, importar o histórico sob demanda e acompanhar novas publicações automaticamente.

## Documentação

- [Requisitos](docs/REQUIREMENTS.md) — escopo, critérios de aceite, contrato e restrições do MangaDex.
- [Arquitetura](docs/ARCHITECTURE.md) — modelo de dados, API REST, sincronização e métricas.
- [Plano de implementação](docs/IMPLEMENTATION_PLAN.md) — tarefas incrementais, dependências e testes.
- [Relatório de validação](docs/VALIDATION.md) — resultados da suíte, cobertura observada, atraso medido e próximos passos.

## Execução local

Pré-requisitos locais: JDK 21, Maven e Docker com o plugin Compose.

```shell
docker compose up -d --wait postgres
mvn verify
mvn spring-boot:run
```

O frontend do MVP roda a partir de `frontend/` com Node e Angular. O guia descreve o proxy local, o build estático e os testes de navegador. [Guia do frontend](frontend/README.md)

Consulte `http://127.0.0.1:8080/actuator/health` para verificar a inicialização e a conexão com o banco. As migrations são aplicadas durante a inicialização. Execute os testes de integração apontando para um PostgreSQL dedicado a testes. Os padrões locais de banco, usuário e senha são `manga_tracker` e a porta padrão é `5432`. Para sobrescrevê-los, use `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` e `POSTGRES_PORT` no ambiente do terminal.

## Buscar no MangaDex

As rotas da API do MVP usam sessão. Peça o token em `GET /api/auth/csrf` e preserve o cookie retornado. Envie o token no cabeçalho com o nome informado na resposta, inclusive para login e aceitação de convite. Após login, solicite um token novo. A sessão usa cookie seguro e requer HTTPS no navegador do beta. As rotas de identidade e o provisionamento inicial estão descritos na [arquitetura do MVP](docs/mvp/ARCHITECTURE.md).

```shell
curl "http://127.0.0.1:8080/api/providers/mangadex/manga?title=Blue%20Lock&limit=5&offset=0"
```

A resposta contém os IDs externos, os títulos localizados e os campos `limit`, `offset` e `total`. Durante uma pausa por limite do MangaDex, a aplicação retorna HTTP `429` com `Retry-After`. Indisponibilidade retorna `503`, com `Retry-After` quando o provedor informa um prazo.

## Importar e consultar uma obra

```shell
curl -i -H 'Content-Type: application/json' \
  -d '{"provider":"mangadex","externalId":"4141c5dc-c525-4df5-afd7-cc7d192a832f"}' \
  http://127.0.0.1:8080/api/mangas
```

O primeiro cadastro retorna `201 Created` com o endereço local no cabeçalho `Location`. Use esse endereço em `GET /api/mangas/{id}` para consultar a obra pelo ID interno. Repetir o cadastro retorna `200 OK` com a mesma obra, mesmo se o MangaDex estiver indisponível. A resposta contém `id`, `provider`, `externalId`, `title`, `originalLanguage`, `status` da obra e `trackingStartedAt`.

## Importar e consultar o histórico

Substitua `1` pelo ID interno devolvido no cadastro.

```shell
curl -X POST 'http://127.0.0.1:8080/api/mangas/1/chapters/import'
curl 'http://127.0.0.1:8080/api/mangas/1/chapters?language=pt-br&limit=20&offset=0'
```

A carga manual percorre páginas do feed e retorna `COMPLETED` ou `PARTIAL` com a quantidade de entradas percorridas. Em caso de limite do provedor, retorna `429` com `Retry-After`. Outras falhas do provedor retornam `503`. Páginas já confirmadas continuam disponíveis. Repita o POST para refazer a varredura sem duplicar capítulos ou publicações. A consulta da obra expõe `chapterHistoryStatus`. Para consultar um capítulo específico, use `GET /api/mangas/{id}/chapters/{chapterId}`.

Cada publicação inclui `publishAt`, `firstSeenAt` e `detectionDelaySeconds`. O atraso é `null` quando não há amostra persistida, como na carga histórica manual.

## Sincronização automática

Uma instância seleciona obras acompanhadas com sincronização vencida, em lotes de até 20 por padrão. O agendador verifica a fila a cada minuto. A cadência padrão é de 15 minutos para obras ativas, 12 horas para mensais e sete dias para hiato. Obras finalizadas são sincronizadas sob demanda. A primeira execução usa o início do rastreamento como referência. As consultas por publicação e por atualização usam checkpoints independentes e releem uma hora de sobreposição. Uma falha mantém o último marco confirmado da consulta interrompida.

```shell
curl -i -X POST 'http://127.0.0.1:8080/api/mangas/1/sync'
curl 'http://127.0.0.1:8080/api/mangas/1/sync-runs?limit=20&offset=0'
curl 'http://127.0.0.1:8080/actuator/metrics/tracker.sync.detection.delay'
```

Consulte o acompanhamento em `GET /api/mangas/{id}/tracking`. Para pausá-lo, envie `PUT /api/mangas/{id}/tracking` com `{"enabled":false,"cadence":"ACTIVE"}`. Reative com `enabled:true` e a cadência desejada. Os capítulos e o histórico são preservados.

O gatilho manual retorna `202 Accepted` com `runId`, `statusUrl` e o cabeçalho `Location`. Uma sessão administrativa pode consultar esse caminho desde o estado `PENDING`. Se o processo for interrompido após o início, a execução original fica registrada como `FAILED`, com código `INTERRUPTED`, quando o worker retoma o processamento em uma nova execução. O histórico retorna as execuções mais recentes primeiro, com estado, duração em milissegundos, contagens e código de resultado.

Use `GET /actuator/metrics` para listar as métricas disponíveis depois de uma execução. Entre elas estão `tracker.sync.runs`, `tracker.sync.duration`, `tracker.sync.pages`, `tracker.sync.retries`, `tracker.sync.rate.limited`, `tracker.sync.publications.inserted` e `tracker.sync.detection.delay`. A métrica de atraso é registrada quando há uma publicação nova com data de publicação elegível.

Para acompanhar capacidade, consulte `tracker.provider.requests`, `tracker.sync.cycle.duration`, `tracker.sync.queue.due`, `tracker.sync.queue.oldest.seconds`, `tracker.sync.checkpoint.age.seconds` e `jvm.memory.used`. Os indicadores de fila e checkpoint são atualizados ao fim de cada ciclo.

Para reproduzir a validação controlada, execute `mvn -B -ntp clean verify` com o PostgreSQL de testes em execução e `POSTGRES_PORT` apontando para a porta publicada. O teste `ScheduledDetectionTest` usa WireMock e o agendador real.

## Créditos

Fonte dos metadados da integração inicial: [MangaDex](https://mangadex.org/). A POC acompanha publicações e não oferece leitura de capítulos. A publicação do beta com esses dados depende das condições registradas na [auditoria do MVP](docs/mvp/PROGRESS.md).
