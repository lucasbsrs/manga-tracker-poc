# Revisão da Manga Tracker POC

**Data:** 9 de dezembro de 2026.

## Método e ambiente

A revisão cobre o catálogo, a importação histórica, o sincronizador e a observabilidade. Foram usados Java 21.0.13.1, Maven 3.9.9 e PostgreSQL 17.12 nativo em loopback. Cada rodada usou um banco dedicado. A API local da porta padrão não respondeu e `docker compose ps -a -q postgres` não retornou um contêiner do projeto. Portanto, a população descrita abaixo é a da revisão.

`docker compose config --quiet` foi executado com sucesso. O daemon 29.5.3 respondeu à consulta de versão, mas a listagem da imagem do PostgreSQL retornou erro de leitura no armazenamento do Docker Desktop. A inicialização via Compose ficou sem validação nesta rodada.

## Suíte automatizada

`mvn verify` terminou com **21 testes, zero falhas, zero erros e zero ignorados**. A aplicação iniciou, o Actuator reportou saúde e o Flyway aplicou V1, V2 e V3 em banco vazio.

| Verificação | Evidência da suíte |
| --- | --- |
| Busca e cadastro | 11 testes do adapter e 2 do catálogo. Busca paginada, títulos Unicode, resposta vazia e cadastro concorrente com um único ID interno. |
| Histórico e unicidade | 3 testes de integração. A carga relê páginas, agrupa numerais equivalentes, mantém publicações distintas por ID, filtra por idioma e preserva o checkpoint em falha ou rollback. |
| Teto do provedor | 1 teste com feed simulado. A carga histórica retorna `PARTIAL` quando há 10.001 entradas e a última chamada permitida usa offset 9.900 e limite 100. |
| Sincronização | 2 testes. Inspeção do agendamento de 15 minutos, exclusão mútua com carga histórica, reconciliação quando devida, falha na segunda página, duas retentativas, replay, checkpoint independente por consulta e finalização de registro interrompido. |
| Falhas externas | Os testes WireMock cobrem respostas HTTP de erro, timeout, JSON inválido, bloqueio `403` e pausa `429` sem novas chamadas durante o período observado. |
| Métricas | Contadores de retries, inserções, respostas `429` e duas observações no timer de atraso, sem recontagem da publicação reprocessada. |

As linhas da tabela agrupam verificações sobrepostas. Os 21 casos incluem também 2 testes de inicialização e saúde.

## Aplicação empacotada com feed controlado

Executei o JAR com o agendador real em uma cadência de **6 segundos** para acelerar o cenário. A janela observada foi de **13:59:52 a 14:00:18**, horário de Brasília, no intervalo UTC `16:59:52.473–17:00:18.940`. Após a carga histórica e o primeiro ciclo, deixei disponíveis duas publicações do mesmo capítulo, em inglês e português brasileiro. O provedor de teste entregou uma entrada por página, mesmo com limite solicitado de 100, e reapresentou os mesmos IDs na consulta por atualizações e no ciclo seguinte.

| Obra | Cadastro e carga inicial | Cobertura observada após três ciclos |
| --- | --- | --- |
| Review A, ID local 1 | `201`, repetição `200` com o mesmo ID, histórico com 1 entrada | 2 capítulos, 3 publicações em `en` e `pt-br`, 3 execuções concluídas. |
| Review B, ID local 2 | `201`, repetição `200` com o mesmo ID, histórico vazio com sucesso | 0 capítulos, 0 publicações, 3 execuções concluídas. |
| Terceira obra do provedor | Fora do cadastro | 0 requisições ao seu ID externo. |

O PostgreSQL retornou zero grupos duplicados nas quatro chaves conferidas, de obra, capítulo numerado, capítulo sem número e publicação. O feed recebeu quatro chamadas com offset 1. A consulta REST paginada filtrada por `pt-br` retornou somente a publicação desse idioma no capítulo normalizado `2`. A execução 3 inseriu as duas publicações e a execução 5 repetiu a leitura com zero inserções e zero atualizações.

| Idioma da publicação | `publishAt` em UTC | `firstSeenAt` em UTC | Atraso persistido | Diferença recalculada no PostgreSQL |
| --- | --- | --- | ---: | ---: |
| `en` · ID externo terminado em `5551` | `17:00:06.630800` | `17:00:10.235995` | 3,605 s | 3,605195 s |
| `pt-br` · ID externo terminado em `5552` | `17:00:06.630800` | `17:00:10.737115` | 4,106 s | 4,106315 s |

No Actuator, observei seis execuções concluídas, 16 páginas confirmadas e duas publicações inseridas pela sincronização. O timer do atraso ainda retornava HTTP 404 após a carga histórica e a coleta inicial. Após o lançamento controlado, retornou HTTP 200, `COUNT=2`, `TOTAL_TIME=7.711 s` e `MAX=4.106 s`. A diferença abaixo de 1 ms entre o valor persistido e o recalculado é compatível com a precisão em milissegundos da implementação.

Uma primeira tentativa de montar a amostra enviou o segundo cadastro imediatamente após uma página de histórico. O cadastro retornou `503` e o provedor de teste registrou somente as chamadas da primeira obra. A rodada acima partiu de um banco novo e espaçou essas operações em 600 ms. Os atrasos medidos nessa rodada pertencem ao cenário de 6 segundos.

## Observação com o MangaDex

Na primeira tentativa pela aplicação, entre **14:00:43 e 14:00:56**, os dois cadastros retornaram `503`. A coleta terminou sem obras registradas e sem execuções. Em sondagens pontuais posteriores, com o mesmo `User-Agent`, a API do MangaDex respondeu HTTP 200 e JSON aos dois detalhes e à consulta do feed de Blue Lock com `limit=1&offset=0`. Esse feed informou `total=326`. O `503` original não se repetiu e sua causa ficou sem confirmação.

Na segunda tentativa, de **14:02:03 a 14:02:42** no horário de Brasília, cadastrei as duas obras, repeti o POST de cadastro e executei as cargas históricas. Usei o agendador real com intervalo reduzido para **20 segundos** nessa rodada. Ambos os primeiros cadastros retornaram `201`, suas repetições retornaram `200` com os mesmos IDs e as cargas retornaram `COMPLETED`.

| Obra | ID externo | Capítulos lógicos com publicação | Publicações | Idiomas distintos | Execuções incrementais concluídas |
| --- | --- | ---: | ---: | ---: | ---: |
| Blue Lock | `4141c5dc-c525-4df5-afd7-cc7d192a832f` | 159 | 326 | 7 | 2 |
| One Piece | `a1c7c817-4e59-43b7-9365-09675a149a6f` | 718 | 1.018 | 15 | 2 |

As **2 de 2** obras cadastradas nessa amostra rodaram nos dois ciclos, totalizando **1.344 publicações históricas**, **quatro execuções incrementais** e **oito páginas incrementais confirmadas**. O PostgreSQL retornou zero grupos duplicados nas mesmas quatro chaves conferidas no cenário controlado. O Actuator retornou `COUNT=4` para execuções, `COUNT=8` para páginas e `COUNT=0` para novas inserções incrementais.

**Atraso com o provedor real permanece inconclusivo.** Nenhuma publicação nova foi detectada durante essa janela curta, nenhuma linha tinha atraso persistido e o timer de atraso retornou HTTP 404. Os totais acima correspondem ao feed acessível com os parâmetros da POC nessa amostra. A cadência de 15 minutos foi verificada na configuração registrada pelo Spring na suíte. A observação real usou 20 segundos e o cenário controlado usou 6 segundos.

## Limitações e próximos passos

| Prioridade | Limitação ou lacuna | Próximo passo |
| --- | --- | --- |
| Alta | Na implementação atual, se a consulta por publicação lança uma exceção, a consulta por atualização e a reconciliação daquela obra são adiadas. O checkpoint impede avançar sobre páginas com erro, mas uma falha persistente em uma consulta pode atrasar as demais. | Isolar falhas por consulta sem ignorar pausas globais do provedor. Medir a idade de cada checkpoint. |
| Alta | O teto de 10.000 entradas e a paginação por offset de um feed mutável limitam a completude. A sobreposição e a reconciliação mitigam lacunas. A carga acaba parcial quando detecta o teto. | Testar a mutação entre páginas e avaliar recortes menores quando o contrato do MangaDex os permitir. Alertar quando houver cobertura parcial ou checkpoint atrasado. |
| Alta | O controle de concorrência por obra e a pausa do provedor ficam em memória. O fluxo pressupõe uma instância agendadora. A pausa se perde no reinício. | Definir lock distribuído ou manter instância única explícita. Persistir a pausa antes de habilitar recuperação automática ou múltiplas réplicas. |
| Alta | A janela real validou cadastro, histórico e ciclos, mas terminou sem amostra de atraso. | Manter uma coorte pequena de títulos com a configuração padrão durante janelas de lançamento, registrar publicações de controle e comparar `publishAt`, primeira disponibilidade observada e `firstSeenAt`. |
| Média | A execução é sequencial entre títulos e não houve ensaio de capacidade com catálogo grande. O intervalo configurado mede o disparo e a latência observada também depende do provedor e da fila. | Medir tempo do ciclo, quantidade de obras processadas, volume seguro por IP e percentis de atraso em uma janela com publicações reais. |
| Média | O limitador compartilhado pode retornar `503` para um cadastro local logo após outra chamada legítima ao provedor. Isso foi observado na montagem da amostra controlada. | Expor informação acionável de espera ao consumidor e testar competição entre o agendador e tráfego REST. |
| Média | O histórico detalhado em `sync_run` e o atraso por publicação no banco ainda carecem de endpoints REST. Os agregados do Actuator são do processo atual. | Publicar os endpoints previstos, consolidar métricas em um coletor e expor a cobertura por obra. |
| Média | A V1 garante unicidade física. Uma correção de número pode deixar o capítulo antigo sem publicações, oculto da consulta. | Definir uma política para capítulos órfãos e medir a diferença entre linhas físicas e capítulos visíveis. |
| Média | O ambiente Docker Desktop não validou a execução via Compose nesta rodada. | Repetir a subida com armazenamento saudável e verificar healthcheck e migrations usando a configuração oficial do projeto. |

Os testes simulam a recuperação ao inserir um registro de execução interrompida e chamar novamente o sincronizador. Interrupção forçada no meio de uma transação, múltiplas réplicas, carga de produção e emissão de amostras inválidas no Actuator ficaram fora das execuções desta revisão.

## Validação da entrega T05 · 9 de dezembro de 2026

- `mvn -B -ntp clean verify` com PostgreSQL 17.12 do Compose na porta 5433 terminou com 23 testes, zero falhas, erros ou ignorados.
- `ScheduledDetectionTest` usa PostgreSQL em esquema isolado, WireMock, relógio fixo e o agendador real com intervalo reduzido de 2 segundos. Após a carga histórica, o teste disponibiliza duas publicações novas em `pt-br`. A publicação válida tem `publishAt` em `2025-04-01T11:59:55Z`, `firstSeenAt` em `2025-04-01T12:00:00Z` e atraso REST de 5 segundos. A outra tem data ausente e atraso nulo.
- O histórico REST mostra a execução `SCHEDULED` concluída, com duas páginas e duas inserções. Uma execução posterior confirma a releitura sem novas inserções. O Actuator registra uma amostra de atraso, total de 5 segundos e uma amostra inválida. A publicação da carga histórica continua com atraso nulo.
- A observação real registrada acima continua inconclusiva para atraso. O teste controlado mede a diferença de timestamps com relógio fixo e cadência reduzida.

## Observação com cadência padrão · 9 de dezembro de 2026

A coleta foi de **14:34:49 a 14:49:52**, no horário de Brasília. O JAR rodou em uma instância local isolada na porta 18080, com PostgreSQL 17.12 do Compose e esquema `mangadex_observation_20261209`. O primeiro ciclo foi disparado 15 minutos após a inicialização.

| Obra | ID local | Publicações após carga e após o ciclo | Último `publishAt` da carga, em UTC | Execução | Páginas | Inserções | Atualizações |
| --- | ---: | ---: | --- | ---: | ---: | ---: | ---: |
| Blue Lock | 1 | 326 | `2026-12-08T03:04:50Z` | 1 | 2 | 0 | 0 |
| One Piece | 2 | 1.018 | `2026-12-09T15:12:26Z` | 2 | 2 | 0 | 0 |

O histórico REST confirmou as duas execuções `SCHEDULED` como `COMPLETED`. Blue Lock levou 12,298 segundos e One Piece levou 0,997 segundo. O PostgreSQL confirmou zero amostras persistidas de atraso e o endpoint da métrica respondeu HTTP 404. A janela, de um ciclo, ficou **inconclusiva para atraso real**, pois nenhuma publicação nova foi detectada.
