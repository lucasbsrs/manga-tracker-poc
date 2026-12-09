# Plano de implementação do Manga Tracker

Executar somente a etapa solicitada, rodar os testes após cada implementação, registrar decisões e evidências neste plano e marcar tarefas como concluídas apenas após o aceite. Commits e pushes exigem autorização.

As tarefas seguem os [requisitos](REQUIREMENTS.md) e o [contrato de arquitetura](ARCHITECTURE.md).

| Tarefa | Dependências | Entrega | Testes e critério de aceite |
| --- | --- | --- | --- |
| T01 · Confirmar o contrato e preparar a base local | Aprovação da documentação | Fazer chamadas pontuais de busca, detalhe e feed com identificação legítima. Registrar acesso, formato, paginação e cabeçalhos observados, sem forçar o limite externo. Montar projeto Maven com Java 21, Spring Boot 3.x, PostgreSQL via Compose e Flyway. | Build com Java 21, PostgreSQL saudável, migração aplicada em banco vazio e evidências das chamadas registradas. Se o acesso externo estiver bloqueado, registrar a resposta e manter a validação do provider pendente. |
| T02 · Buscar e cadastrar mangás | T01 | Implementar a porta de catálogo, o adapter MangaDex com RestClient, o limitador compartilhado e os endpoints de busca, cadastro e consulta. Cadastrar a obra de forma idempotente e registrar o início do rastreamento. | WireMock cobre paginação, títulos Unicode, erro HTTP, `429` e resposta inválida. PostgreSQL confirma que cadastros repetidos ou concorrentes retornam o mesmo ID local e criam uma única obra. Testes REST confirmam os status e DTOs. |
| T03 · Importar o histórico e consultar capítulos | T02 | Implementar a carga paginada, o agrupamento capítulo–publicação, os checkpoints e o endpoint com filtro de idioma. | JUnit 5 testa capítulos sem número ou com números fracionários. WireMock e PostgreSQL validam múltiplas páginas, traduções e publicações distintas no mesmo idioma, repetição de páginas, falha transacional e cobertura parcial ao atingir o teto. O checkpoint acompanha apenas páginas confirmadas. |
| T04 · Automatizar a detecção e a recuperação | T03 | Integrar o worker e os gatilhos manual e agendado, separar os checkpoints por consulta e implementar a reconciliação diária. | Com relógio controlado, JUnit 5 e Mockito validam a cadência de 15 minutos, exclusão mútua e retomada após interrupção. WireMock e PostgreSQL confirmam detecção no próximo ciclo saudável, releitura de fronteira temporal, correção de metadados, pausa por `429`, preservação da primeira observação e avanço do marco somente após conclusão. |
| T05 · Expor métricas e validar a POC | T04 | Expor histórico REST, atraso por publicação e métricas agregadas pelo Actuator. Atualizar o README com os comandos executados. | Com PostgreSQL e WireMock, importar um histórico, introduzir uma nova publicação e comprovar que o gatilho agendado cria uma única linha com idioma e atraso esperados. Verificar histórico, amostras inválidas, ausência de contagem duplicada em releituras e exclusão da carga histórica do histograma. Realizar uma observação com poucos títulos reais e registrar a janela e os atrasos disponíveis. |

## Evidências de aceite

- Executar `mvn verify` ao final de cada tarefa executável. Usar instância PostgreSQL local dedicada aos testes de persistência e WireMock para falhas, paginação e mudanças do feed.
- Na demonstração final, registrar ID da obra, IDs das execuções, ID e idioma da publicação, `publishAt`, `firstSeenAt` e atraso calculado. Guardar o resultado da repetição da sincronização como evidência de idempotência.
- Registrar separadamente o resultado reproduzível com WireMock e a observação real. Se a janela real terminar sem lançamento, classificá-la como inconclusiva para o atraso com o MangaDex.

### Integração inicial com MangaDex · 9 de dezembro de 2026

- Entrega parcial de T01 e T02. A base Maven compila para Java 21. A busca por título está disponível em `GET /api/providers/mangadex/manga` com `title`, `limit` (padrão 20) e `offset` (padrão 0). A página contém IDs externos e títulos localizados fornecidos pelo MangaDex.
- O adapter usa Spring RestClient com timeouts configuráveis de conexão (2 s) e leitura (5 s), `User-Agent` próprio e um limitador em memória de duas chamadas por segundo por instância. Buscas acima do orçamento recebem `503`. Após `429`, o adapter usa o maior prazo válido entre os cabeçalhos de espera ou pausa por 15 minutos. Um bloqueio `403` ou uma página HTML em resposta de sucesso suspende novas chamadas até revisão do operador e reinício da aplicação.
- A chamada HTTPS autorizada a `GET /manga?title=Blue%20Lock&limit=5&offset=0` retornou HTTP 200, `Content-Type: application/json`, `limit=5`, `offset=0` e `total=14`. A página incluiu **Blue Lock**, com ID `4141c5dc-c525-4df5-afd7-cc7d192a832f` e título em `ja-ro`.
- Pelo endpoint local, a primeira tentativa com TLS 1.3 explícito na JVM retornou `503`. A repetição com `-Djava.net.preferIPv4Stack=true` e negociação TLS padrão retornou a mesma página, com o PostgreSQL desativado apenas para essa execução de validação.
- Os 11 testes WireMock passaram, cobrindo paginação, Unicode, resultado vazio, erros HTTP, pausa, payload inválido e timeout de leitura. O Maven foi executado com JDK 25 e gerou bytecode para Java 21. O `mvn verify` completo teve dois erros nos testes que usam PostgreSQL porque o armazenamento do banco estava em modo somente leitura.
- Ao fim dessa rodada, T01 e T02 ainda tinham critérios de aceite pendentes.

### Fundação local · 9 de dezembro de 2026

- Configuração Maven com Java 21 e Spring Boot 3.5.16, PostgreSQL 17 com healthcheck no Compose e Actuator em loopback. Flyway gerencia o esquema e o Hibernate está configurado para validar o mapeamento.
- Na validação mais recente, `mvn verify` passou com Maven 3.9.9 e JDK 21.0.13.1. Foram 13 testes, incluindo dois da fundação e 11 de busca, com zero falhas, erros ou testes ignorados.
- Em um banco PostgreSQL 17.12 vazio, Flyway aplicou a V1 para obras, capítulos e publicações e a V2 para checkpoints e histórico de sincronização. A aplicação iniciou e `GET /actuator/health` retornou HTTP 200 com estado `UP`.
- O JAR empacotado também iniciou com `java -jar` e respondeu `UP` no Actuator. Nesse segundo início, o Flyway confirmou que o esquema já estava atualizado.
- `docker compose config --quiet` passou. A subida pelo Compose ficou pendente porque o disco C: estava sem espaço e o armazenamento do Docker retornou erro de sistema de arquivos somente leitura. A validação do banco e da aplicação usou um PostgreSQL 17.12 temporário em loopback no Windows.
- A T01 permanece parcialmente validada. Faltam a subida pelo Compose e as chamadas de confirmação dos endpoints de detalhe e feed do MangaDex. A busca existente foi preservada.

### Importação de obras · 9 de dezembro de 2026

- Implementação da T02 validada. `POST /api/mangas` importa metadados do MangaDex e devolve o ID interno e a referência externa. `GET /api/mangas/{id}` consulta a obra persistida.
- A gravação reutiliza a chave única da V1 e usa `ON CONFLICT DO NOTHING`. Uma repetição consulta o registro local sem nova chamada externa e preserva a data de início do rastreamento.
- `mvn verify` passou com Java 21 e PostgreSQL 17.12 em banco dedicado. Foram 15 testes, sem falhas, erros ou testes ignorados. O teste REST com WireMock confirmou `201` e `200` para requisições concorrentes, uma única chamada ao provedor, uma única linha persistida e os mesmos dados no GET.
- A validação do novo fluxo de importação usou WireMock para o endpoint de detalhe. Os itens pendentes da T01 registrados acima permanecem abertos. A T03 segue pendente.

### Histórico de capítulos · 9 de dezembro de 2026

- T03 implementada e validada. A carga manual pagina o feed do MangaDex, normaliza volume e número, agrupa capítulos e preserva publicações distintas pelo ID externo e pelo idioma informado. A V3 adiciona o estado da carga ao checkpoint e um índice para a consulta paginada.
- A aplicação expõe o POST de carga, o GET paginado por obra, o GET de detalhe por capítulo e o estado da carga no GET da obra. Cada página e seu próximo offset são confirmados na mesma transação. Uma nova tentativa relê o feed desde o início e preserva a primeira observação.
- `mvn verify` passou com 19 testes e zero falhas, erros ou testes ignorados, usando Java 21 e PostgreSQL 17.12 em um banco dedicado. WireMock simulou um feed com várias páginas, duplicatas, traduções e falha transitória. Foram verificados o filtro por idioma, a estabilidade dos IDs após uma releitura, o rollback de página e o estado parcial no limite de 10.000 entradas.
- A validação do feed em execução no MangaDex continua registrada na T01. A T04 permanece pendente.

### Sincronização automática · 9 de dezembro de 2026

- Implementado o recorte automático da T04. O agendador usa cadência de 15 minutos com um worker por instância. Consultas paginadas por publicação e atualização usam checkpoints distintos, uma hora de sobreposição e um corte temporal fixo por execução.
- Publicações, progresso da página e contagens da execução são confirmados juntos. Após uma interrupção, a consulta retoma pelo último marco confirmado. A reconciliação diária percorre o feed completo dentro do teto de 10.000 entradas.
- O adapter compartilha o rate limit com busca e carga histórica. Falhas de transporte e respostas `5xx` têm até três tentativas por página. Um `429` adia chamadas e mantém o checkpoint confirmado. O detalhamento fica em `sync_run` e os contadores e temporizadores estão disponíveis pelo Actuator.
- `mvn verify` passou com 21 testes, sem falhas, erros ou testes ignorados, usando Java 21, PostgreSQL 17.12 e WireMock. A suíte verificou a configuração do intervalo, a releitura após falha na segunda página sem duplicatas, a recuperação de execução interrompida, a ausência de novas chamadas durante a pausa por `429`, a exclusão mútua com a carga histórica, a reconciliação diária e a contagem de atrasos.
- O gatilho incremental manual previsto na T04 permanece pendente. O histórico por REST e a exposição do atraso por publicação permanecem na T05.

### Revisão da POC · 9 de dezembro de 2026

- A suíte completa passou novamente com 21 testes e zero falhas, erros ou testes ignorados. O JAR também foi exercitado com o agendador ativo, PostgreSQL isolado e dados controlados.
- A verificação real de detalhe e feed da T01 foi exercitada com Blue Lock e One Piece. Ambas as cargas concluíram com 1.344 publicações no total e dois ciclos incrementais por obra. O Compose permanece pendente e o atraso em fonte real ficou inconclusivo na janela observada.
- As evidências, a verificação com títulos reais, as limitações e a ordem proposta de trabalho estão no [relatório de validação](VALIDATION.md). A revisão não encerra os critérios ainda pendentes da T01, T04 e T05.

### Validação do Compose e conclusão da T04 · 9 de dezembro de 2026

- A pendência local da T01 foi resolvida com `POSTGRES_PORT=5433`, pois a porta 5432 estava ocupada por outro PostgreSQL no Windows. O Compose reportou o container saudável, o Flyway aplicou V1–V3 em banco vazio e o Actuator respondeu `UP`. A revisão anterior já havia validado busca, detalhe e feed reais.
- O POST `/api/mangas/{id}/sync` aceita execução incremental manual e retorna `202`. O agendador e o POST usam o mesmo worker e bloqueio por obra. O pedido fica em memória até iniciar, quando a execução é persistida com gatilho `MANUAL`.
- A T04 foi validada com `mvn -B -ntp clean verify`, Java 21 e PostgreSQL do Compose na porta 5433. Foram 22 testes, sem falhas, erros ou ignorados. O novo teste cobriu aceitação assíncrona, ID inválido, obra inexistente, conflito com a carga histórica, pedido duplicado, exclusão com o agendador e registro do gatilho manual ao iniciar.
- A próxima tarefa é a T05. Faltam a consulta REST do histórico e a exposição do atraso por publicação. A coleta real registrada ainda é inconclusiva para o atraso de detecção.

### Conclusão da T05 · 9 de dezembro de 2026

- A API expõe o histórico paginado em `GET /api/mangas/{id}/sync-runs` e o atraso persistido como `detectionDelaySeconds` nas consultas de capítulos. O README documenta as operações e o comando de validação.
- `mvn -B -ntp clean verify` passou com 23 testes no PostgreSQL do Compose. O cenário com WireMock e agendador real verificou o atraso de 5 segundos, a amostra inválida, a exclusão da carga histórica, o histórico REST e a releitura sem contagem duplicada.
- A observação anterior de Blue Lock e One Piece cumpre o registro da janela real. O resultado para atraso permanece inconclusivo porque não houve nova publicação na janela. As evidências estão no [relatório de validação](VALIDATION.md).
