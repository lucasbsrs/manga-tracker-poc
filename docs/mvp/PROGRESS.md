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

## M1.3 · Exclusão e retomada após reinício

**Concluída.** Pedidos manuais são persistidos como `PENDING` antes do `202`. Um lock de sessão PostgreSQL limita a execução a um worker por esquema. O lock por obra também protege a carga histórica. Ao retomar, um pedido pendente mantém seu ID, enquanto uma execução interrompida fica no histórico como `INTERRUPTED` e é repetida a partir dos checkpoints confirmados. O gatilho manual e o horário de solicitação são preservados.

- `mvn -B -ntp clean verify` com PostgreSQL isolado na porta 55438, banco `manga_tracker_m13`: **31 testes aprovados**, zero falhas, erros ou ignorados, em 1 min 28 s. O teste iniciou processos Java reais, recusou importação concorrente em outra instância, encerrou o worker durante a segunda página e confirmou recuperação do pedido em execução e do pendente, sem duplicar publicação nem perder `firstSeenAt`.
- O esquema existente suporta `PENDING`. Custo recorrente adicional de **R$ 0/mês**. Para voltar ao JAR anterior, drene os pedidos pendentes primeiro, pois o JAR anterior não os promove. A coleta M0.3 segue isolada.

## M1.4 · Cobertura parcial e correções

**Concluída.** Repetição de ID, variação de total, quebra de ordem e página vazia prematura sinalizam instabilidade. A carga histórica expõe `PARTIAL`; a sincronização registra `PROVIDER_FEED_CHANGED` e preserva o marco confirmado. O teto de 10.000 itens continua explícito. Mutações invisíveis para paginação por offset permanecem uma limitação.

- Correções preservam o ID e a primeira observação da publicação. O capítulo órfão mantém seu ID físico e fica fora da listagem. A regra para progresso futuro preserva o vínculo existente e exige revisão explícita para transferi-lo.
- `mvn -B -ntp clean verify` com PostgreSQL isolado na porta 55438 e banco `manga_tracker_m14`: **32 testes aprovados**, zero falhas, erros ou ignorados, em 1 min 22 s. WireMock e PostgreSQL cobriram mutação durante paginação, preservação do checkpoint, deduplicação e mudança de capítulo com retenção do ID órfão. A carga no teto foi testada com 10.000 IDs distintos.
- Nenhuma migration nova e custo recorrente adicional de **R$ 0/mês**. O rollback do JAR mantém a estrutura de dados.

## M1.5 · Agendamento por obra

**Concluída.** A V5 adiciona `next_sync_at`, ativação e cadência por obra. O agendador seleciona um lote limitado de pedidos abertos e obras com sincronização vencida. A configuração padrão usa 15 minutos para obras ativas, 12 horas para mensais, sete dias para hiato e sincronização manual para finalizadas. O operador controla ativação e cadência em `GET/PUT /api/mangas/{id}/tracking`. Desativar ou reativar preserva o catálogo, capítulos, checkpoints e histórico. O controle por usuário ficará na biblioteca da M3.

- O agendador verifica a fila a cada minuto por padrão e só executa obras vencidas. `tracker.sync.interval` configura a cadência ativa entre 15 e 60 minutos. `tracker.sync.batch-size` limita cada lote, com padrão 20 e máximo 100.
- `mvn -B -ntp clean verify` em PostgreSQL isolado na porta 55438, banco `manga_tracker_m15`: **33 testes aprovados**, zero falhas, erros ou ignorados, em 57,895 s. A suíte validou lote limitado, cadências, trabalho manual para obra finalizada e pausa/reativação pela API, preservando o histórico e o ID da obra.
- Uma verificação adicional com `psql` aplicou V1–V4, inseriu dados e aplicou V5 em `manga_tracker_m15_upgrade`. Obras ativas, em hiato e finalizadas receberam as cadências esperadas e o vínculo entre obra, capítulo e publicação manteve os IDs. A primeira tentativa de selecionar V1–V4 usou um filtro de nomes incompatível com o PowerShell e parou antes de inserir dados. A repetição com o filtro corrigido passou.
- Custo recorrente adicional de **R$ 0/mês**. A V5 é aditiva. Ao voltar ao JAR antigo, preserve V5 e desabilite o tráfego de sincronização até a revisão, pois o JAR antigo ignora as preferências de acompanhamento.

## M1.6 · Medição do tracking e comparação de alternativas

### Medição reproduzível

PostgreSQL isolado na porta 55438, WireMock, 22 obras ativas vencidas e o lote padrão de 20. Cada consulta retornou uma página vazia. O primeiro ciclo mediu 40 chamadas reais ao WireMock, 19,863 s de duração, 98.252.400 bytes de heap JVM em uso e duas obras ainda na fila. A idade do item mais antigo e do checkpoint de atualização mais antigo foi de 139,906 s. O segundo ciclo processou as duas obras restantes com quatro chamadas e zerou a fila. As métricas foram verificadas pelo Actuator. Heap JVM descreve o uso no instante da leitura e não mede o total de memória do host ou o pico.

O lote saudável observado coube no intervalo de inspeção de um minuto. A cota local permanece em uma permissão a cada 500 ms. Retentativas, páginas adicionais e reconciliação podem alongar um ciclo. Esses casos ficam limitados pela cota e pelos tetos por consulta e aparecem nas métricas de duração e fila. O ensaio local não estima cobertura real nem garante a mesma latência em produção.

### Polling por obra e feed global

| Opção | Custo e cobertura |
| --- | --- |
| Feed por obra atual | Duas chamadas por obra com uma página por consulta. Usa marcos independentes e consulta apenas a coorte. Foram 40 chamadas para 20 obras no ensaio. |
| `GET /chapter` global | A OpenAPI permite janelas por publicação e atualização, limite de 100 por página e filtro por um único mangá. Sem o filtro, as duas janelas paginam também itens fora da coorte, e o limite de 10.000 pode truncar resultados. O custo mínimo é uma página por janela; em termos de volume, é a soma das páginas dos dois recortes globais, incluindo publicações alheias. [OpenAPI do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/static/api.yaml#L1756) · [Limites de coleção](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/2-limitations.md) |
| `GET /list/{id}/feed` | Agrega a coorte se houver lista autorizada e atualizada. Com até 500 itens por página, pode usar uma chamada por janela em cenário pequeno. A manutenção da lista e os marcos em mudanças de membros precisam ser validados antes de trocar a estratégia. [OpenAPI do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/static/api.yaml#L2281) |

**Decisão:** manter o polling por obra. A comparação dos feeds agregados é documental, sem chamadas globais reais, alterações de listas externas ou evidência de cobertura que justifique migração. A coleta M0.3 continua com seu próprio JAR e banco. Custo recorrente adicional de **R$ 0/mês**.

`mvn -B -ntp clean verify` no banco limpo `manga_tracker_m16_final` encerrou com **35 testes aprovados**, zero falhas, erros ou ignorados, em 1 min 47 s. A suíte inclui teto de paginação incremental sem avanço de marco, retentativas, retomada após perda do processo, exclusão por obra, deduplicação e resposta a limites do provedor. Os pontos de medição foram adicionados sem migration nesta tarefa. O lote autorizado deste ciclo termina na M1.6.

## M5 · Verificação de pré-requisitos

No HEAD `e3e3132`, M2–M4 seguem pendentes. A API contém catálogo, busca no provedor, histórico e sincronização da POC. A inspeção dos controllers e do Maven confirmou a ausência de sessão e convite, biblioteca por usuário, marcação de leitura e feed pessoal. As rotas em `ARCHITECTURE.md` ainda são propostas.

M5.1 aguarda uma decisão para antecipar a infraestrutura Angular e Caddy como etapa independente, ou a entrega dos contratos previstos. M5.2–M5.4 precisam desses contratos para validar o fluxo integrado. A inspeção também encontrou acesso negado ao Docker Desktop no sandbox. Nenhuma tarefa M5 foi implementada ou marcada como concluída e `mvn -B -ntp clean verify` não foi executado neste ciclo. O JAR e o banco da coleta M0.3 foram preservados. Custo adicional de R$ 0.

## M2.1 · Identidade e sessão

**Concluída.** V6 cria contas e convites. A API usa sessão protegida por CSRF, cookie Secure/HttpOnly/SameSite=Lax, BCrypt e convites expiráveis de uso único armazenados como SHA-256. Login gira o ID de sessão e o logout o invalida. O primeiro administrador é provisionado pelo operador com um convite com prazo curto. O perfil de verificação legado existe apenas no classpath de testes.

`mvn -B -ntp clean verify` em banco PostgreSQL isolado `manga_tracker_m21_retry`, porta 55439, passou com **36 testes**, zero falhas, erros ou ignorados, em 1 min 57 s. A primeira rodada expôs conflito entre filtros de teste e um despacho HTTP que mascarava `403` como `401`. Os dois pontos foram corrigidos e a suíte confirmou expiração, reutilização recusada, hash da senha, flags do cookie, CSRF e invalidação de sessão. Custo adicional de R$ 0. Em rollback, preservar V6 e manter o acesso externo fechado, pois o JAR antigo não aplica autenticação.

## M2.2 · Autorização e limites

**Concluída.** A sessão carrega o ID interno da conta e seu papel é revalidado. Operações administrativas e Actuator exigem `ADMIN`. Login inválido responde genericamente e login e busca têm limites em memória com Caffeine, sem custos adicionais.

`mvn -B -ntp clean verify` em `manga_tracker_m22`, porta 55439, passou com **36 testes**, zero falhas, erros ou ignorados, em 1 min 47 s. O teste HTTP cobre `401`, `403` de rotas administrativas e limites `429` de login e busca. Para rollback, preserve o banco e restrinja o acesso a rotas cuja proteção muda no JAR anterior.

## M2.3 · Dados pessoais e recuperação

**Concluída.** V7 adiciona perfil, idiomas e recuperação por token. A conta exporta seus dados, pode excluir o próprio cadastro com confirmação da senha e recebe aviso de privacidade com contato configurável. Recuperação administrativa usa token de uso único e revoga sessões anteriores. O operador deve configurar o contato real e a retenção de backups antes da publicação.

`mvn -B -ntp clean verify` em `manga_tracker_m23_retry`, porta 55439, passou com **37 testes**, zero falhas, erros ou ignorados, em 2 min. A primeira execução encontrou retorno incorreto na reutilização do token e esgotamento de conexões no teste multiprocesso. A correção preserva `400` e limita o cache de contextos Spring apenas no teste. A repetição confirmou isolamento A/B, exportação, recuperação, invalidação de sessões e exclusão. Custo adicional de R$ 0. Preserve V7 em rollback e suspenda a recuperação enquanto usar binário que não revoga sessões por versão da credencial.

## M3.1 · Busca do catálogo

**Concluída.** Busca local paginada inclui nomes alternativos dos novos cadastros (V8). A busca remota é explícita, usa cache limitado a 512 entradas por cinco minutos e não cadastra resultados. Obras antigas preservam títulos e IDs.

`mvn -B -ntp clean verify` em `manga_tracker_m31`, porta 55439, passou com **38 testes**, zero falhas, erros ou ignorados, em 1 min 38 s. O teste HTTP com WireMock verificou cache, ausência de registro automático, título alternativo e paginação. Custo adicional de R$ 0. Em rollback, mantenha a coluna aditiva de V8.

## M3.2 · Importação histórica durável

**Concluída.** Seguir uma referência externa reutiliza o catálogo e cria uma entrada de biblioteca e um job compartilhado por obra (V9). O histórico roda fora da requisição. A API devolve `202` enquanto há trabalho e expõe status e retry para o titular da entrada. Os locks da M1 evitam execução concorrente do worker e a importação continua idempotente.

`mvn -B -ntp clean verify` em `manga_tracker_m32`, porta 55439, passou com **39 testes**, zero falhas, erros ou ignorados, em 2 min 5 s. O teste HTTP confirmou duas contas, uma obra, um job, ausência de consulta de feed durante o POST, retry controlado e recuperação de falha simulada. Custo adicional de R$ 0. Em rollback preserve V9 e considere que pedidos pendentes aguardam o worker novo.

## M3.3 · Biblioteca por conta

**Concluída.** Biblioteca paginada com cinco estados e operações limitadas à conta autenticada. V10 sincroniza seguimento com rastreamento global. O último unfollow desativa o tracking, preserva catálogo e histórico e permite reativação ao seguir novamente. A exportação inclui as entradas da conta.

`mvn -B -ntp clean verify` em `manga_tracker_m33`, porta 55439, passou com **39 testes**, zero falhas, erros ou ignorados, em 2 min 5 s. Os testes verificaram filtro, paginação, estados independentes, `404` em mutação cruzada, desativação, reativação e reuso do histórico. Custo adicional de R$ 0. Preserve V10 em rollback da aplicação.

## M3.4 · Detalhes e cobertura

**Concluída.** Detalhes expõem fonte, idioma original, situação do histórico e contagens locais por idioma. Total oficial desconhecido permanece nulo. O contrato indica capa substituta e URL nula enquanto faltar autorização para imagens.

`mvn -B -ntp clean verify` em `manga_tracker_m34`, porta 55439, passou com **39 testes**, zero falhas, erros ou ignorados, em 1 min 59 s. O teste de integração conferiu três capítulos e cinco publicações, distinção por idioma, metadados e fallback. Sem migration ou custo adicional nesta tarefa.

## M4.1 · Progresso de leitura

**Concluída.** V11 guarda apenas marcas de leitura por conta e capítulo interno. Marcações individuais e lotes de até 100 IDs são idempotentes. Os lotes são validados por inteiro sob o vínculo da biblioteca antes de gravar.

`mvn -B -ntp clean verify` em `manga_tracker_m41`, porta 55439, passou com **40 testes**, zero falhas, erros ou ignorados, em 2 min 5 s. A integração verificou isolamento A/B, lote inválido sem gravações parciais, capítulo fracionário, extra, exportação e repetição de marcar ou desmarcar. Custo adicional de R$ 0. Preserve V11 no rollback.

## M4.2 · Pendentes por idioma

**Concluída.** A API calcula capítulos conhecidos, lidos e pendentes por idioma, com uma página consistente de pendentes. O total oficial permanece nulo. Traduções posteriores do mesmo capítulo respeitam sua marca. Uma correção que move a publicação conserva a leitura no ID antigo.

`mvn -B -ntp clean verify` em `manga_tracker_m42`, porta 55439, passou com **41 testes**, zero falhas, erros ou ignorados, em 1 min 50 s. Foram validados extras, capítulo fracionário, idioma padrão, tradução posterior, correção e vínculo de primeira leitura. Não houve migration nem custo adicional.

## M4.3 · Feed pessoal

**Concluída.** O feed usa os idiomas preferidos ou um filtro explícito, exibe lançamentos observados durante o seguimento e escolhe a publicação elegível mais antiga por capítulo e idioma. V12 indexa as publicações elegíveis.

`mvn -B -ntp clean verify` em `manga_tracker_m43`, porta 55439, passou com **42 testes**, zero falhas, erros ou ignorados, em 1 min 56 s. A integração verificou ordenação, paginação, filtros, leitura, deduplicação e exclusão de histórico, publicações anteriores ao seguimento e obras de outra conta. Custo adicional de R$ 0.

## M4.4 · Notificações internas

**Concluída.** V13 grava a notificação na mesma transação que insere a publicação elegível. O usuário recebe um alerta por capítulo, idioma e tipo de evento, conforme o seguimento e suas preferências. A caixa de notificações é paginada, permite filtrar por não lidas e integra a exportação de dados da conta. A carga histórica não gera alertas. Web Push permanece adiado.

`mvn -B -ntp clean verify` em `manga_tracker_m44`, porta 55439, passou com **43 testes**, zero falhas, erros ou ignorados, em 2 min 8 s. A integração verificou rollback de publicação e notificação, carga histórica, reprocessamento, deduplicação de versões, nova tradução, preferências, isolamento entre contas, leitura idempotente e exportação. Custo adicional de R$ 0. Preserve V13 em rollback da aplicação. M2–M4 validados. M5 aguarda aprovação.

## M5 · Frontend Angular

**M5.1–M5.4 concluídas em 9 de dezembro de 2026.** O workspace `frontend/` usa Angular 22.3, Node 24.18.1 e lockfile npm. O backend continua na raiz. O proxy Angular encaminha `/api` em desenvolvimento e o Caddy 2.11.9 serve o build e encaminha as chamadas à API na mesma origem. A configuração também resolve URLs internas do Angular após recarregar a página.

A interface inclui convite, login, feed, busca local e externa, biblioteca, detalhes com cobertura histórica e perfil. O progresso pode ser alterado no feed e nos detalhes. A reversão nos detalhes está disponível para as marcas feitas na visita atual. Filtros e paginação usam os contratos existentes. O cookie de sessão permanece no navegador e as mutações usam o token CSRF corrente. O frontend não persiste tokens.

- `npm ci` instalou pelo lockfile. `npm run build` gerou um bundle inicial de **353,08 kB**, com transferência estimada de **91,79 kB**.
- `npm test -- --watch=false` passou com **6 testes**. A suíte cobre o CSRF, parâmetros de busca, mensagens de erro, paginação e a preservação dos capítulos conhecidos quando a cobertura é parcial.
- `npm run e2e` passou em **desktop e celular emulado**, tanto via proxy Angular (15,3 s) quanto via Caddy (13,1 s). O fluxo usou Spring Boot, PostgreSQL 17 isolado e fonte simulada. Validou teclado, proteção de navegação, convite, cookie, busca, seguimento, histórico, leitura, filtros, atualização de perfil, falha externa sem perda da biblioteca, novo lançamento e logout com resposta 401 para a sessão encerrada.
- `mvn -B -ntp clean verify` passou com **43 testes**, zero falhas, erros ou ignorados, em 2 min 12 s, no banco `manga_tracker_m5_verify_retry`, porta 55441. A execução anterior esbarrou na remoção de `replacement.log` pelo teste de reinício no Windows. A reexecução limpa completou com sucesso.

Custo adicional de R$ 0. Nenhuma migration nova. Em rollback, basta voltar ao build anterior do frontend. A operação de produção fica para M6. [Execução e testes](../../frontend/README.md)

## Pull requests automáticos do Gitflow

Adicionado workflow de abertura de PRs por push. O `actionlint` passou e oito cenários locais com API simulada verificaram os destinos, PR existente, ausência de commits novos para integrar, destino ausente e push fora das branches de trabalho. A execução remota depende da branch `develop` e da permissão do GitHub Actions para criar PRs. Os demais itens de CI e deploy da M6.2 seguem pendentes. [Fluxo e configuração](../GITFLOW.md)

## M6.1 · Pilha de produção

Imagens multi-stage de Java 21 e Angular/Caddy, Compose separado, segredo de banco em arquivo, três healthchecks e política de reinício. O ensaio isolado confirmou TLS via CA interna do Caddy, resposta da API na mesma origem, um backend e portas do PostgreSQL e do backend sem publicação. Caddy e Java usam usuário sem privilégios de root. O Actuator de saúde responde em loopback do backend, com a rota recusada no Caddy. A suíte Maven em PostgreSQL separado passou com **43 testes** e a Angular passou com **6 testes**. Nenhuma migration foi adicionada.

## M6.2 · CI, imagens e rollback

Workflows de CI e publicação manual de imagens adicionados. O `actionlint`, a verificação de sintaxe dos scripts, os testes Angular e os builds Docker AMD64 e ARM64 passaram. A regressão equivalente ao job de CI em Linux passou com **43 testes**, zero falhas, erros ou ignorados, em **4 min 27 s**, em PostgreSQL efêmero separado. O workflow de release publica no GHCR por SHA e fornece digests para o operador, com execução manual na branch padrão e ambiente `production`.

O ensaio local baixou duas versões de um registro Docker em loopback e executou `deploy` e `rollback` com backup SSH antes de cada troca. O smoke respondeu 200 para a interface e CSRF, 401 para a sessão anônima e 404 para o Actuator público. Ambos os lados usaram o esquema V13. O monitor consultou saúde, CPU, memória, disco, sincronização e idade do backup após o rollback. A execução hospedada no GitHub e a emissão de certificado público dependem de publicar o código e provisionar o ambiente correspondente. [Guia de operação](OPERATIONS.md)

## M6.3 · Backup e restauração

O ensaio usou uma chave age descartável, `pg_dump -Fc`, transporte SSH autenticado e um destino isolado fora da pilha. `ops/restore.sh` restaurou em `restore_m6`, com Flyway V13 válido, **10 contas e 10 seguimentos**, em uma execução conjunta de backup e restore de aproximadamente quatro segundos no volume sintético. A retenção foi exercitada com arquivos adicionais no destino e deixou **7 diários e 4 semanais**. A rotina diária, o limite de logs e a configuração de quotas estão no guia. RPO de 24 h e RTO de 4 h seguem como metas operacionais.

## M6.4 · Ensaio de capacidade

Em 9 de dezembro de 2026, dez contas distintas fizeram **480 requisições autenticadas** em 30,28 s via HTTPS com **p95 de 41 ms**, zero erros e **seis sincronizações concluídas** no mesmo intervalo, usando fonte simulada. As rotas exercitadas foram perfil, biblioteca, feed e busca local. Nenhum contêiner registrou OOM ou restart no ensaio. O PostgreSQL tinha 8.550 kB de tamanho lógico e 51 MB no volume, incluindo WAL e o banco do restore.

As amostras ficaram próximas de 253 MiB no backend, 21 MiB no Caddy e 85 MiB no PostgreSQL. Durante a leitura concorrente, houve amostras de 9–23% de CPU do backend, 0,6–2,84% no Caddy e 0,96–3,49% no PostgreSQL. O login simultâneo apresentou um pico inicial de 554% no backend em Docker Desktop com múltiplos núcleos. Mantivemos temporariamente os limites de 768/128/768 MiB, heap de até 55% e pool de dez conexões. A latência em VPS de 2 vCPU precisa de medição após provisionamento. O roteiro inclui coleta de estado por HTTPS, sincronização, uso de disco e idade do backup. [Operação](OPERATIONS.md)

## M6.5 · Orçamento

Comparados VPS mensais e anuais, domínio .br e CPU ARM no nível gratuito. O usuário aprovou manter a operação local, com **R$ 0 de custo adicional contratado**. A escolha de hospedagem externa ficou condicionada à confirmação de renovação, disponibilidade e destino de backup dentro do teto. [Cotações e condições](BUDGET.md)

## M1.7 · Leituras durante a sincronização e acompanhamento de execução

A resposta 202 inclui o ID e a URL administrativa da execução. Com 3,5 s de atraso no feed controlado, as consultas de capítulos e feed pessoal responderam em 10 ms e 7 ms durante a execução no ensaio final. A nova publicação ficou visível em ambas após a conclusão. O cenário controlado não reproduziu os timeouts originais. A causa no ambiente original continua indeterminada. A regressão Maven final passou com 44 testes no PostgreSQL isolado.

## Preparação da M0.4 e da M7

O relatório provisório da M0.4, produzido em 9 de dezembro de 2026 às 22h42 em São Paulo, confirmou 10 obras, 22 lacunas de cadência, 9 erros de coleta, 55 execuções com resultado FAILED, PARTIAL ou DEFERRED e zero IDs duplicados no snapshot. Sem registros oficiais verificados e com a janela aberta, cobertura e percentis seguem inconclusivos. O teste do gerador passou. A janela original chega a 8 de janeiro de 2027 às 15h27 em São Paulo.

A M7 tem roteiro de convites e feedback e relatório de ativação e retorno. A migration V14 registra atividade semanal apenas quando habilitada, inclui exportação e remoção com a conta. A regressão Maven passou e o SQL retornou 50% de ativação e 50% de retorno em dados sintéticos. O beta real, suas métricas e a decisão de lançamento permanecem pendentes da autorização da fonte e da evidência de cobertura.

Em 10 de dezembro de 2026, o Docker e a instância de observação estavam parados. Retomei a coleta por volta das 10h20 de São Paulo, com o JAR, o banco, o diretório de evidências e o início originais. O endpoint de saúde retornou UP e o observador voltou a gravar. A interrupção entre a última gravação de 9 de dezembro e a retomada deve entrar como lacuna na análise.

A VIZ listava em 10 de dezembro os capítulos mais recentes de One Piece, Kagurabachi e Ichi the Witch com data de 6 de dezembro e o de Dandadan com data de 7 de dezembro. Essas entradas antecedem o início da janela. Essa checagem cobre apenas os títulos citados no catálogo inglês da VIZ. [Calendário de capítulos da VIZ](https://www.viz.com/shonenjump)

## M5.5–M5.6 · Recuperação da busca e cobertura por idioma

Em 10 de dezembro de 2026, passaram 9 testes Angular, o build de produção e as jornadas Playwright de desktop e celular. Os testes Angular cobrem 503 com e sem Retry-After, incluindo prazo em segundos e data HTTP. No navegador, o 503 simulado ofereceu acesso à biblioteca e a obra continuou lá. Um filtro em idioma sem publicações exibiu a ausência de capítulos conhecidos e o total oficial desconhecido separadamente.

Na revalidação conjunta de M1.7, M5.5 e M5.6, `mvn verify` passou com 44 testes em PostgreSQL 18.6 isolado, sem falhas, erros ou testes ignorados. Os 9 testes Angular e o build de produção também passaram.
