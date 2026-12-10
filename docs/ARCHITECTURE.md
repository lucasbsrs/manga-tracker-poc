# Arquitetura do Manga Tracker

## Componentes

Monólito Spring Boot 3.x em Java 21, com Maven e pacotes por domínio de catálogo, capítulos e sincronização. Controllers REST e o agendador chamam os casos de uso. Os casos de uso dependem de portas para a fonte externa, a persistência e o relógio. O adapter MangaDex usa Spring RestClient e implementa busca paginada, consulta de metadados e paginação de publicações. Os tipos da porta carregam identificadores externos como strings e os parâmetros específicos do MangaDex ficam no adapter.

Usar injeção por construtor, records para DTOs quando apropriado e mapeamento explícito entre DTOs externos, domínio, entidades JPA e DTOs REST. Flyway controla o esquema e o Hibernate valida o mapeamento. Docker Compose fornece o PostgreSQL para execução local. A API e as métricas são expostas em loopback.

## Modelo persistente

| Registro | Identidade e dados principais |
| --- | --- |
| Obra | ID local e chave única por provedor e ID externo. Títulos localizados, idioma original, estado e início do rastreamento. |
| Capítulo | ID local e vínculo com a obra. Para itens numerados, chave por obra, volume e número textual, tratando volume ausente como o mesmo valor lógico para fins de unicidade. Para itens sem número, usar a publicação de origem como discriminador. Preservar números fracionários e rótulos como texto. |
| Publicação | Chave única por provedor e ID externo. Capítulo, título quando disponível, idioma de tradução, `publishAt`, `updatedAt` e `firstSeenAt`. Atualizar metadados em releituras preservando `firstSeenAt`. |
| Checkpoint | Um registro por obra e consulta. Marco temporal confirmado para consultas incrementais, recorte e próximo offset da varredura corrente e estado da carga histórica. |
| Execução | Obra, gatilho, tipo, estado, horários, duração, páginas, inserções, atualizações e código de falha ou cobertura parcial. Indexar por obra e início para consulta do histórico. |

Usar timestamps UTC. Reclassificar o vínculo de uma publicação quando o provedor corrigir seu número ou volume, preservando a identidade e a primeira observação da publicação.

### Cadastro de obras

O cadastro normaliza o UUID do MangaDex e consulta o PostgreSQL pela referência externa antes de chamar o provedor. A primeira importação busca os metadados pelo endpoint de detalhe e usa o limitador compartilhado com a busca. A gravação usa `INSERT ... ON CONFLICT DO NOTHING` sobre a chave única já criada na V1. Em caso de conflito, uma consulta separada lê a obra gravada pela outra requisição. Repetições preservam o ID interno, os metadados e o início do rastreamento.

Importações simultâneas da mesma referência na mesma instância são serializadas antes da consulta ao provedor. A restrição do PostgreSQL protege a gravação entre instâncias.

### Carga histórica manual

A T03 usa um POST síncrono para iniciar ou repetir a carga de uma obra já cadastrada. Uma importação concorrente da mesma obra na mesma instância retorna `409`. O POST e a sincronização agendada compartilham o controle de concorrência por obra.

O adapter consulta páginas de até 100 entradas em ordem de publicação, respeita o limitador compartilhado e exclui datas posteriores ao início da varredura. O próximo offset avança pela quantidade de entradas recebidas. Cada página confirma as gravações e o offset em uma única transação. O estado histórico fica no checkpoint `HISTORY`. A carga termina como `PARTIAL` ao atingir o teto de 10.000 entradas com resultados pendentes ou ao observar sinais de paginação instável. Uma nova tentativa reinicia no offset zero, inclusive após interrupção do processo.

Números e volumes decimais são armazenados na forma canônica textual. Por exemplo, `010.50` e `10.500` representam `10.5`. Rótulos mantêm seu texto sem espaços nas extremidades. Número em branco ou ausente resulta em um capítulo próprio da publicação. A V1 garante unicidade de capítulo por obra, volume e número e de publicação por provedor e ID externo. A releitura preserva a primeira observação e a consulta pagina capítulos por ID interno antes de reunir suas publicações.

## Sincronização automática

1. O agendador verifica a fila a cada minuto, após um atraso inicial padrão de 15 minutos. Um único worker processa em sequência pedidos abertos e lotes limitados de obras com sincronização vencida. A cadência padrão por obra ativa é de 15 minutos. Obras mensais usam 12 horas, obras em hiato usam sete dias e obras finalizadas são sincronizadas sob demanda. O operador pode configurar o acompanhamento e solicitar a carga histórica pelas rotas existentes.
2. A carga histórica percorre o feed em páginas de 100, com `order[publishAt]=asc`, incluindo todos os idiomas retornados e excluindo publicações futuras. O primeiro ciclo incremental usa o início do rastreamento menos a margem de sobreposição, inclusive para obras que ainda não passaram pela carga histórica.
3. Cada ciclo incremental fixa um instante de corte no início. Executa duas consultas, uma por `publishAtSince` e outra por `updatedAtSince`, em ordem crescente do campo correspondente. Cada consulta começa uma hora antes do seu marco confirmado, com precisão de segundos. Processar apenas itens cujo timestamp do filtro seja menor ou igual ao corte local. Encerrar a consulta ao esgotar os resultados ou ultrapassar o corte em uma página ordenada. Confirmar o corte como novo marco somente após a conclusão da respectiva consulta, inclusive quando vazia.
4. Fazer HTTP fora da transação do banco. Gravar publicações, contagens e o próximo offset na mesma transação por página. Avançar o offset pela quantidade de itens retornados pelo provider antes de aplicar filtros locais. Após interrupção, registrar a execução anterior e recomeçar a consulta no offset zero do recorte confirmado, reaproveitando as gravações idempotentes. Na carga histórica interrompida, reiniciar a varredura histórica.
5. Reduzir o tamanho da última página para respeitar `offset + limit <= 10.000`. Se a paginação atingir o teto com resultados ainda pendentes dentro do recorte, registrar cobertura parcial e preservar o marco anterior da consulta. Fazer uma tentativa de reconciliação por feed completo a cada 24 horas, no mesmo worker e sujeita ao mesmo orçamento. Ausência em uma página ou varredura não implica remoção local.

Os limites, filtros e a política de uso estão documentados nos [requisitos](REQUIREMENTS.md). Paginação por offset sobre um feed mutável pode gerar repetições ou lacunas. A releitura, a unicidade e a reconciliação mitigam esses efeitos dentro da cobertura disponível.

Uma mudança de total, ID repetido, quebra da ordem cronológica ou página vazia antes do total indica instabilidade. Dados válidos recebidos continuam disponíveis. O sincronizador registra `PROVIDER_FEED_CHANGED` e preserva o marco confirmado da consulta afetada. Alterações que mantêm total e ordem e não produzem duplicatas podem passar despercebidas. Um resultado concluído descreve a cobertura observável desse recorte.

Correções movem a publicação para o capítulo da numeração corrigida e mantêm o ID da publicação e a primeira observação. O capítulo anterior, quando fica sem publicações, conserva seu ID no banco e sai das consultas públicas. O futuro progresso vinculado a esse ID será preservado. Transferência para outra numeração exige revisão explícita, já que o capítulo de destino pode representar uma obra lógica diferente.

### Chamadas externas e falhas

- Compartilhar um limitador de duas requisições por segundo entre busca, metadados e sincronização. A fila concede permissões por ordem de chegada. Busca e detalhe esperam até um segundo pela cota local. Enviar um `User-Agent` identificável e usar HTTPS com TLS 1.3.
- Ao receber `429`, persistir a pausa em `provider_state` (Flyway V4) até o maior prazo válido entre `Retry-After` e `X-RateLimit-Retry-After`, com padrão de 15 minutos. O sincronizador registra `DEFERRED`. A API síncrona retorna `429` com `Retry-After` durante a pausa.
- Um `503` com `Retry-After` futuro também persiste uma pausa e adia o sincronizador. A API síncrona retorna `503` com o cabeçalho. Em falha transitória sem prazo explícito, o sincronizador tenta até três vezes por página, com esperas de 500 ms e 1 s acrescidas de 0 a 250 ms de jitter. Busca e detalhe fazem uma única tentativa. Respostas inválidas interrompem a consulta sem retry imediato.
- Um `403` de bloqueio ou resposta de verificação persiste a suspensão até revisão do operador. Depois de confirmar que o provedor liberou o acesso, o operador pode executar `UPDATE provider_state SET blocked = false WHERE provider = 'mangadex'`. Os prazos de pausa ficam preservados.
- Uma falha isolada deixa o marco confirmado da consulta em que ocorreu no último valor válido. As outras consultas da obra ainda podem concluir e confirmar seus próprios marcos, inclusive a reconciliação se estiver devida. A execução fica `FAILED` por falha de consulta e `DEFERRED` se houver pausa por limite, que tem precedência. Pausa por limite ou bloqueio do provedor interrompe as consultas restantes da obra e preserva páginas já confirmadas.

## API REST local

| Operação | Entrada e resposta |
| --- | --- |
| `GET /api/providers/{provider}/manga` | `title` obrigatório, `limit` e `offset`. Retorna página de metadados com IDs externos e provedor. |
| `POST /api/mangas` | JSON com `provider` e `externalId`. Retorna `201` e o cabeçalho `Location` no primeiro cadastro, ou `200` na repetição. |
| `GET /api/mangas/{id}` | Retorna a obra pelo ID interno, incluindo referência externa, títulos localizados, idioma original, estado informado pelo provedor, início do rastreamento e `chapterHistoryStatus`. |
| `POST /api/mangas/{id}/chapters/import` | Executa a carga histórica manual e retorna `status` e `processedEntries`. |
| `GET /api/mangas/{id}/chapters` | Lista paginada de capítulos e suas publicações. O filtro opcional `language` mantém capítulos com publicações naquele idioma e inclui somente as publicações correspondentes. |
| `GET /api/mangas/{id}/chapters/{chapterId}` | Consulta o capítulo pelo ID interno dentro da obra. Aceita o mesmo filtro opcional de idioma. |
| `POST /api/mangas/{id}/sync` | Enfileira a sincronização incremental e retorna `202` com `runId`, `statusUrl` e `Location`. Retorna `409` se a obra estiver reservada para carga histórica ou sincronização, ou `503` se o adapter estiver indisponível. |
| `GET /api/mangas/{id}/sync-runs` | Histórico paginado por obra, com execuções mais recentes primeiro. Retorna ID, gatilho, tipo, estado, horários, duração em milissegundos, contagens e código de resultado. Uma execução em andamento tem duração e término nulos. |
| `GET /api/mangas/{id}/sync-runs/{runId}` | Consulta administrativa de uma execução específica, inclusive quando pendente ou em andamento. Retorna `404` se a execução não pertencer à obra. |
| `GET /api/mangas/{id}/tracking` e `PUT /api/mangas/{id}/tracking` | Consultam e atualizam o acompanhamento global da obra. O PUT recebe `enabled` e `cadence` (`ACTIVE`, `MONTHLY`, `HIATUS` ou `ON_DEMAND`). O retorno informa `nextSyncAt` quando aplicável. |

As listagens usam `limit` e `offset`, com padrão 20 e máximo 100 por página. Entradas inválidas retornam `400`, obras ou provedores inexistentes retornam `404` e indisponibilidade do provedor em uma operação REST síncrona retorna `503`.

O POST persiste o pedido manual como `PENDING` em `sync_run` antes de responder `202`. O worker promove o pedido para `RUNNING` ao iniciar. O PostgreSQL concede um bloqueio de sessão para um worker por esquema e outro por obra, compartilhado com a carga histórica. A operação pressupõe uma instância configurada. O bloqueio impede um segundo worker de executar simultaneamente no mesmo esquema. Após perda do processo, o próximo ciclo retoma pedidos pendentes. Registros interrompidos recebem `INTERRUPTED` e uma nova execução preserva o gatilho e a data do pedido original.

## Observabilidade

O Actuator expõe contagens de execuções, páginas confirmadas, inserções, atualizações, retries, respostas `429` e amostras de atraso inválidas, além da duração das execuções e do histograma do atraso. As dimensões são provedor e resultado, quando aplicável. Os logs registram a obra e o ID da execução, e o detalhamento fica em `sync_run`.

| Métrica | Leitura |
| --- | --- |
| `tracker.provider.requests` | Tentativas HTTP enviadas ao adapter, por provedor. Permissões recusadas pelo limitador ficam fora da contagem. |
| `tracker.sync.cycle.duration` | Duração do ciclo do worker, incluindo seleção, sincronização e medição da fila. |
| `tracker.sync.queue.due` e `tracker.sync.queue.oldest.seconds` | Obras vencidas ou com pedido aberto e idade do item mais antigo. A leitura é atualizada ao fim do ciclo. |
| `tracker.sync.checkpoint.age.seconds` | Pior idade entre obras acompanhadas, por consulta. A data de início do acompanhamento é a referência quando ainda não há marco confirmado. Para reconciliação, a carga histórica concluída também conta. |
| `jvm.memory.used` | Memória em uso por área e pool da JVM. |

Para publicações inseridas pelo sincronizador com `publishAt` igual ou posterior ao início do rastreamento, o atraso é calculado uma vez como `firstSeenAt - publishAt` e persistido em segundos. As consultas de capítulos retornam esse valor em `detectionDelaySeconds`, com `null` quando não há amostra persistida. Amostras sem data de publicação ou com diferença negativa ficam fora do histograma, assim como releituras e importações históricas manuais.
