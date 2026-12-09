# Progresso MVP

## M0.1 · Inventário e baseline · 9 de dezembro de 2026

**Concluída.** Baseline em `feature/mvp`, SHA `ddeede7d0603a63ce671017f64ee7d2f17f9d7d5` (obtido com `git rev-parse HEAD`). O `git status --short --branch` inicial mostrava `START_HERE.md` e `docs/mvp/` como arquivos não rastreados e nenhum arquivo rastreado modificado. A branch de trabalho já existia.

### Árvore e dependências

| Local | Conteúdo no SHA analisado |
| --- | --- |
| `src/main/java/br/com/mangatracker` | 21 arquivos Java. Bootstrap Spring Boot e módulos `catalog` (portas, cadastro, adapter MangaDex e REST), `chapter` (feed, histórico, bloqueio e REST) e `sync` (scheduler, histórico REST, métricas e persistência). |
| `src/main/resources` | `application.properties` e migrations Flyway V1–V3. |
| `src/test/java` | 9 classes de teste, com 23 casos executados. |
| Raiz | `pom.xml`, `compose.yaml` com PostgreSQL e healthcheck, documentação da POC e configuração de IDE. |

Ambiente executado com Maven 3.10.0, Java 21.0.12.1, Docker Engine 29.9.3 e PostgreSQL 17.12. A árvore Maven confirmou Spring Boot Web/Data JPA/Actuator 3.5.16, Spring Web 6.2.19 (RestClient), Hibernate 6.6.53.Final, `flyway-core` e `flyway-database-postgresql` 11.7.2 e driver JDBC 42.7.11. A suíte resolve JUnit Jupiter 5.12.2, Mockito 5.17.0 e WireMock standalone 3.13.2. Os três adapters PostgreSQL usam `JdbcClient`. Não há entidades ou repositórios JPA no código. O Flyway é a fonte do esquema.

### Contratos existentes

| Método e rota | Comportamento |
| --- | --- |
| `GET /api/providers/{provider}/manga` | Busca externa no MangaDex com `title`, `limit` e `offset`. Até 100 por página, respeitando o teto de 10.000. |
| `POST /api/mangas` | Cadastro idempotente por `provider` e UUID externo. Retorna `201` ou `200`. |
| `GET /api/mangas/{id}` | Metadados locais e estado do histórico. |
| `POST /api/mangas/{id}/chapters/import` | Carga histórica síncrona, confirmação por página e cobertura parcial explícita no teto. |
| `GET /api/mangas/{id}/chapters` e `GET /api/mangas/{id}/chapters/{chapterId}` | Lista paginada e detalhe, com filtro opcional por idioma e atraso persistido por publicação. |
| `POST /api/mangas/{id}/sync` | Enfileira sincronização manual em memória, responde `202` e rejeita concorrência por obra com `409`. |
| `GET /api/mangas/{id}/sync-runs` | Histórico paginado com gatilho, estado, horários, duração, contagens e código de resultado. |
| `GET /actuator`, `/actuator/health`, `/actuator/info`, `/actuator/metrics`, `/actuator/metrics/{name}` | Descoberta, saúde, informações e métricas. API e Actuator em loopback na configuração atual. |

### Esquema confirmado no banco de testes

- **V1** cria `manga`, `chapter` e `chapter_publication`, com PKs internas e FKs. Obras e publicações têm unicidade por provedor e ID externo. Capítulos numerados são únicos por obra, volume e número (incluindo volume nulo); itens sem número usam a publicação de origem. Os títulos são JSONB, e as publicações guardam idioma, timestamps e atraso.
- **V2** cria `sync_checkpoint` com PK por obra e consulta, e `sync_run` com índices de histórico e unicidade parcial de execução aberta por obra.
- **V3** adiciona `history_status` ao checkpoint e índice de paginação por obra e capítulo. `public.flyway_schema_history` registrou V1, V2 e V3 com sucesso.

### Reuso, divergências e riscos

| Planejamento | Evidência e ajuste proposto para aprovação |
| --- | --- |
| M0.2–M0.4 · Fonte e cobertura | A evidência anterior cobre duas obras e 1.344 publicações. Na janela de 15 minutos houve zero novas inserções; o atraso real ficou inconclusivo. O teste controlado mede `firstSeenAt - publishAt`, enquanto o MVP exige também disponibilidade observada e cobertura por idioma. Licença, atribuição e limites para o beta seguem para M0.2; coleta de 30 dias e relatório ficam em M0.3–M0.4. |
| M1.1–M1.4 · Robustez | Reaproveitar worker único por instância, checkpoints por consulta, replay idempotente e pausa por `429`. Uma exceção na primeira consulta impede as demais naquela obra. Cooldown, bloqueio e fila manual somem no reinício. O banco registra a execução ao iniciar e encerra registros interrompidos na tentativa seguinte; isso ainda não equivale a jobs duráveis ou teste de restart real. Offset em feed mutável pode perder itens; correções podem mover publicações e deixar capítulos órfãos, afetando o progresso futuro. |
| M1.5–M1.6 · Escala | O scheduler percorre sequencialmente todo o catálogo a cada 15 minutos, com reconciliação diária quando devida. Faltam seleção por obras seguidas e `next_sync_at`, intervalos por estado e métricas de atraso da fila e idade do checkpoint. Busca/cadastro e feed disputam a mesma cota local de duas requisições por segundo. |
| M2 · Identidade e segurança | Não há Spring Security, sessão, convites, CSRF, autorização por proprietário ou operações de conta. O loopback limita o alcance local; publicar a API atrás de proxy requer proteger as mutações administrativas e manter Actuator e PostgreSQL privados. |
| M3–M4 · Catálogo, biblioteca e leitura | Reutilizar IDs, cadastro idempotente, histórico e filtros por idioma. A busca atual é exclusivamente externa e o histórico ocupa a requisição. Faltam busca local, cache limitado, jobs em PostgreSQL, biblioteca, preferências, marcação de leitura e feed por usuário. O `202` da sincronização manual existente não representa uma fila durável nem substitui o job de importação histórica. |
| Arquitetura e M5–M7 | A proposta cita JPA; a persistência existente é JDBC. Resolver essa divergência explicitamente antes de criar novos adapters, preservando IDs, constraints e migrations aplicadas. Ainda faltam Angular, proxy/Caddy, imagens e Compose de produção, CI, backup/restauração e ensaio de capacidade. A VPS única é um ponto de falha previsto. O orçamento de produção ainda precisa de cotação e aprovação em M6.5. |

### Execução reproduzível

Comandos PowerShell usados com o projeto Compose isolado e porta distinta do ambiente usual:

```powershell
$env:POSTGRES_PORT = '55433'
$env:POSTGRES_DB = 'manga_tracker_m01'
docker compose -p manga-tracker-m01-baseline up -d --wait postgres
mvn -B -ntp clean verify
docker compose -p manga-tracker-m01-baseline down
```

- O container ficou saudável e a suíte terminou com **BUILD SUCCESS** (código 0), **23 testes, zero falhas, zero erros e zero ignorados**, em 33,707 s. Contagens dos relatórios Surefire: busca 11, cadastro 2, histórico 4, infraestrutura e Flyway 2, sincronização e REST 4. WireMock isolou o comportamento do provedor tratado pela suíte.
- `mvn -B -ntp dependency:tree` com filtro para Spring, Hibernate, Flyway, PostgreSQL, JUnit, Mockito e WireMock terminou com sucesso. Consulta via `psql` confirmou PostgreSQL 17.12, migrations aplicadas e as cinco tabelas funcionais no esquema `public`.
- Avisos observados: HTTP 401 do repositório GitHub Packages ao consultar metadados do suporte comunitário Flyway e carregamento dinâmico do agente Mockito. O acesso inicial ao daemon pelo sandbox foi negado; os comandos Docker foram executados com a permissão necessária.
- O ambiente de teste foi encerrado com `down`, preservando o volume dedicado `manga-tracker-m01-baseline_postgres-data`. Para repetir a validação de migração sobre banco vazio, use outro nome de projeto e uma porta livre.

### Fechamento

- Arquivos alterados pela M0.1: `docs/mvp/PROGRESS.md` e a marcação correspondente em `docs/mvp/IMPLEMENTATION_PLAN.md`. A baseline preserva código, contratos e migrations. O rollback da entrega é documental.
- Custo recorrente adicionado: **R$ 0/mês**. A rodada foi local. O teto de R$ 50/mês para o beta permanece por validar.
- Próxima tarefa indicada no fechamento da baseline: **M0.2**.

## M0.2 · Condições de uso e limites do MangaDex · 9 de dezembro de 2026

**Auditoria concluída. Publicação do beta com dados do MangaDex bloqueada.** A política oficial permite consumir a API em projetos que cumpram suas condições. As fontes verificadas não esclarecem o direito de persistir e republicar os metadados no beta nem o prazo aplicável a cache, histórico e backups. A confirmação precisa cobrir os campos usados, a exibição a convidados e ao público, a retenção e o procedimento para remover dados. Capas, links de leitura e imagens de capítulos ficam fora da decisão de uso atual. [Política da API](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/index.md) · [OpenAPI 5.13.1](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/raw/main/static/api.yaml)

### Atribuição, uso comercial e retenção

- **Atribuição.** O MangaDex exige crédito. O README já identifica a fonte com um link. Antes do beta, o crédito deve ficar visível também na interface que exibe os metadados. A política exige crédito aos grupos de tradução e respeito aos seus pedidos de remoção se o aplicativo oferecer leitura, funcionalidade fora do escopo. [Política da API](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/index.md)
- **Uso comercial.** A política veda anúncios e serviços pagos no site ou app e veda vender acesso ao que a API fornece. O beta planejado é gratuito e sem publicidade. A política distingue doações de anúncios ou venda de acesso, mas nenhuma monetização é aprovada por esta auditoria. [Política da API](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/index.md)
- **Retenção.** A POC guarda metadados normalizados de obras e publicações, IDs externos, idioma, número, volume, datas e primeira observação. O código atual não tem expiração automática nem fluxo de retirada por ID externo. A política consultada não especifica prazo de retenção para esses metadados. Para o beta, a proposta é limitar a guarda aos campos necessários, evitar arquivo de respostas brutas e exportações de catálogo e definir prazos de cache, histórico e backups após confirmar os direitos. A retirada deve abranger exibição, cache e restaurações de backup, sem excluir progresso de leitura por inferência. A ausência de um item numa página não comprova remoção. [Esquema atual](../../src/main/resources/db/migration/V1__create_catalog.sql) · [Política da API](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/index.md)

### Limites e comparação com o código

| Evidência oficial | Implementação e lacuna |
| --- | --- |
| HTTPS com TLS 1.3 e SNI, `User-Agent` legítimo, sem `Via`; chamadas web passam pelo backend. [Requisitos do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/2-limitations.md) | RestClient no backend, URL HTTPS, identificação `MangaTrackerPOC/0.1` e negociação TLS da JVM. A negociação efetiva no ambiente de produção e a ausência de `Via` no caminho de saída ainda precisam de verificação nesse ambiente. |
| Limite geral de aproximadamente 5 requisições por segundo por IP. Podem existir limites por endpoint e restrições adicionais contra padrões abusivos. [Limites do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/2-limitations.md) | O código espaça requisições em 500 ms por instância, com cota compartilhada entre busca, detalhe e feed. O limite do fornecedor incide sobre todo o tráfego do IP. O rate limit local não valida a capacidade do beta. |
| Busca aceita até 100 resultados por página, feed até 500 e a janela de coleção tem teto de 10.000 para `offset + limit`. [Limites do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/2-limitations.md) · [OpenAPI](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/raw/main/static/api.yaml) | A POC usa até 100 por página e respeita o teto, sinalizando cobertura parcial no histórico. Busca, detalhe e feed usam os endpoints GET documentados. |
| Insistir durante `429` pode levar a bloqueio. O cabeçalho `X-RateLimit-Retry-After` usa timestamp Unix nas rotas que o fornecem. [Limites do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/2-limitations.md) | A POC pausa pelo maior prazo válido entre esse cabeçalho e `Retry-After`, com padrão de 15 minutos. `403` ou sucesso com HTML suspendem chamadas. A pausa e o bloqueio ficam em memória e se perdem no reinício. A persistência fica em M1.2. |

### Validação e fechamento

- A política e a OpenAPI foram verificadas no repositório oficial do MangaDex. O site da documentação e as páginas de termos tentadas no domínio principal não puderam ser abertas pela ferramenta web. A auditoria se baseia nas fontes oficiais acessíveis, sem inferir autorização de redistribuição a partir de acesso público à API.
- Executado `mvn -B -ntp clean verify` no projeto Compose isolado `manga-tracker-m02`, com `POSTGRES_PORT=55434` e `POSTGRES_DB=manga_tracker_m02`. Resultado: **BUILD SUCCESS**, 23 testes, zero falhas, erros ou ignorados, em 30,920 s. A suíte com WireMock cobre busca paginada, pausa por `429`, bloqueio por `403`, ausência de chamadas durante a pausa no sincronizador e teto da carga histórica. Nenhum teste de volume ou de bloqueio foi disparado contra a API real.
- O aceite documental cobre evidências, atribuição, retenção, restrições comerciais e limites. O aceite de publicação segue bloqueado até confirmar por escrito o uso público e no beta, a retenção e a retirada dos metadados, ou adotar fonte com autorização adequada. Esse bloqueio é uma decisão de liberação registrada no plano.
- Alterações documentais no README, plano e progresso, sem custo recorrente adicional. O PostgreSQL isolado foi encerrado com `docker compose -p manga-tracker-m02 down`, preservando o volume de teste. A próxima tarefa é **M0.3**, pendente de aprovação.

## M0.3 · Monitoramento real · iniciado em 9 de dezembro de 2026

**Em andamento.** Janela configurada de **09/12/2026 às 15:27:03 a 08/01/2027 às 15:27:03**, no horário de Brasília. A primeira rodada começou às 15:27:25. A coleta roda na máquina local, sem serviço pago, com JAR dedicado na porta 18081 e banco `manga_tracker_m03_observe` no Compose isolado. A retomada após desligamento da máquina é manual e deve preservar o horário inicial.

- Coorte cadastrada com 10 obras (quatro semanais, duas mensais e quatro finalizadas). Primeira rodada com **10 sondagens completas e 13 registros de linha de base** em `en` e `pt-br`, sem erros ou páginas truncadas nessa rodada. Esses registros antecedem a comparação de novos lançamentos e não constituem uma amostra de atraso.
- O coletor separa disponibilidade observada do `publishAt`. O comparativo com lançamentos oficiais será preenchido durante a janela. Não há lançamento oficial correlacionado nesta primeira rodada. Os registros ficam em `%LOCALAPPDATA%/MangaTracker/m03-20261209-observation`, fora do Git. [Protocolo, fontes e retomada](M03_OBSERVATION.md)
- `mvn -B -ntp clean verify` com PostgreSQL isolado na porta 55435 e banco de testes `manga_tracker_m03`: **23 testes aprovados**, zero falhas, erros ou ignorados, em 31,274 s. A validação operacional confirmou a saúde do JAR, o cadastro da coorte e a leitura do feed real. Uma inicialização anterior recebeu `503`; a retomada após liberar a porta usou um banco exclusivo para evitar que fixtures dos testes entrassem na coleta.
- Custo recorrente adicional contratado: **R$ 0/mês**. A evidência é interna. O bloqueio de publicação da M0.2 segue em vigor.
- Aceite pendente: completar a janela de 30 dias, correlacionar eventos oficiais por idioma e registrar lacunas, amostra e atraso com a incerteza da sondagem. **M0.4 permanece pendente.**

## M1.1 · Isolamento de falhas · 9 de dezembro de 2026

**Concluída.** Falhas isoladas de publicação ou atualização deixam a outra consulta e a reconciliação devida prosseguirem. A consulta que falhou mantém o último marco confirmado e as linhas já persistidas. Uma pausa global do provedor encerra a execução como `DEFERRED` e evita as consultas restantes. Um bloqueio por `403` ou HTML também interrompe a obra e mantém o estado `FAILED` e o código `PROVIDER_UNAVAILABLE`. Mensagens de bloqueio e suspensão foram preservadas.

- **Evidência:** WireMock e PostgreSQL confirmaram falha após a primeira página, avanço exclusivo do checkpoint da consulta bem-sucedida, releitura idempotente e pausa por `429` sem chamadas adicionais. Os testes de política cobriram reconciliação quando publicação ou atualização falha e interrupção das consultas restantes sob bloqueio.
- **Execução:** a primeira rodada de `mvn -B -ntp clean verify` teve uma falha na mensagem de suspensão após `403`. A mensagem foi restaurada. A segunda rodada, em PostgreSQL isolado na porta 55436 e banco novo `manga_tracker_m11_retry`, terminou com **BUILD SUCCESS**, **27 testes aprovados**, zero falhas, erros ou ignorados, em 33,514 s.
- O código, os testes e os documentos de arquitetura e progresso foram atualizados. O rollback pode usar o JAR anterior com o mesmo esquema, pois a tarefa não adicionou migrations. Custo recorrente adicional de **R$ 0/mês**. A coleta M0.3 continua com seu JAR e banco próprios.
- Próxima tarefa de implementação: **M1.2**, pendente de aprovação.

## M1.2 · Cooldown persistente do provedor · 9 de dezembro de 2026

**Concluída.** A migration aditiva V4 cria `provider_state`. O MangaDex grava prazos separados para `429` e `503` com `Retry-After`, além do bloqueio por `403` ou HTML de verificação. Recriar o limitador preserva o estado e uma gravação concorrente de prazo menor não reduz uma pausa existente. O bloqueio é liberado por revisão manual, conforme a arquitetura.

- A API síncrona distingue `429` de `503` e devolve `Retry-After` nas pausas. O sincronizador registra a causa ao adiar o processamento. Para falhas transitórias sem prazo explícito, ele faz até três tentativas por página, com espera de 500 ms e 1 s acrescida de até 250 ms de jitter.
- Busca, detalhe e feed usam a mesma fila por ordem de chegada, com intervalo de 500 ms entre permissões por instância. Busca e detalhe aguardam até um segundo pela cota. A limitação de taxa entre instâncias fica fora desta tarefa.
- **Validação:** `mvn -B -ntp clean verify` em PostgreSQL isolado na porta 55437, banco final `manga_tracker_m12_final`, terminou com **BUILD SUCCESS**, **30 testes aprovados**, zero falhas, erros ou ignorados, em 32,965 s. A suíte cobre recriar o limitador com prazos e bloqueio persistidos, preferência pelo maior prazo de `429`, `503` com pausa, compartilhamento da cota, resposta REST `429` com cabeçalho e ausência de tráfego ao provedor durante a pausa. O banco isolado começou vazio e aplicou V1–V4.
- **Operação e rollback:** README, arquitetura, código, testes e plano atualizados. Custo recorrente adicional de **R$ 0/mês**. Em um rollback do JAR, preserve V4 e mantenha o tráfego de integração suspenso enquanto houver cooldown ou bloqueio ativo, pois o JAR anterior não lê esse estado persistido. A coleta M0.3 segue com o próprio JAR e banco.
- Próxima tarefa de implementação: **M1.3**, pendente de aprovação.
