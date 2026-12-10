# Arquitetura alvo — proposta

Preservar monólito Java 21/Spring Boot 3.x, Maven, RestClient, JPA, Flyway e PostgreSQL. Manter estrutura existente; adicionar frontend/ Angular e infra/ somente quando necessário. Uma VPS executa Caddy (HTTPS e SPA), backend e PostgreSQL via Compose. Caddy serve arquivos estáticos e encaminha /api ao backend; mesma origem reduz complexidade de cookies/CORS. Actuator e banco não públicos. Não usar RDS, SQS, Redis, Kubernetes, Cognito ou serviços pagos nesta etapa.

## Módulos
Catálogo, capítulos, provider e sincronização existentes; adicionar identity, library, reading, feed e admin. Comunicação por serviços/ports, não por acesso indiscriminado a repositories de outros módulos. Usar PostgreSQL para jobs duráveis e, se necessário, outbox. Não criar abstrações para serviços hipotéticos.

## Dados propostos (confirmar esquema real antes de migration)
- app_user: id, login/email normalizado único, password_hash, role, created_at, enabled.
- invitation: token_hash único, expires_at, used_at.
- user_library: user_id, manga_id, status, created_at, updated_at; PK composta ou unique equivalente.
- user_chapter_read: user_id, chapter_id, read_at; unique(user_id,chapter_id).
- user_preferences: user_id, idioma(s) preferidos.
- tracking_job: id, manga_id, tipo, estado, next_attempt_at, attempts, lease_until, erro resumido; impedir jobs ativos duplicados.
- provider_state: provider, blocked_until; persistir pausa.
- notification/outbox somente se necessário ao feed/alertas internos.
Preservar IDs e constraints atuais de obra, volume, capítulo e publicação. Adicionar índices conforme EXPLAIN; FK e política de exclusão explícitas. Não alterar V1–V3 já aplicadas; verificar versão mais recente. Timestamps UTC. Nunca mesclar obras por título apenas. Correções de capítulos devem preservar progresso ou exigir revisão explícita.

## Contratos propostos
Manter endpoints existentes quando possível; restringir operações administrativas. Novos contratos a detalhar antes da implementação:
POST /api/auth/invite/accept, POST /api/auth/login, POST /api/auth/logout, GET /api/me; GET/PATCH /api/me/preferences; GET/DELETE /api/me/data (ou contratos equivalentes documentados).
GET /api/catalog/search?q=&page=&size=; GET /api/mangas/{id}; POST /api/me/library (mangaId ou referência externa validada); GET /api/me/library; PATCH/DELETE /api/me/library/{mangaId}; PUT/DELETE /api/me/library/{mangaId}/chapters/{chapterId}/read; GET /api/me/library/{mangaId}/pending; GET /api/me/feed.
Identidade obtida da sessão, nunca de userId enviado pelo cliente. Limitar tamanho de página e lote. Usar Problem Details, 401/403/404/409/429/503 conforme contrato. Retornar 202 e estado consultável para jobs longos. Não expor DTOs do provider ou entidades JPA diretamente.

## Sessão e convites

`GET /api/auth/csrf` retorna `headerName` e `token` para a sessão atual. Envie o token nesse cabeçalho nas mutações. `POST /api/auth/invite/accept` recebe `token`, `login` e `password` e cria a conta. `POST /api/auth/login` recebe `login` e `password`, gira o ID de sessão e invalida o token CSRF anterior. `GET /api/me` identifica a conta e `POST /api/auth/logout` invalida a sessão. O cookie usa Secure, HttpOnly e SameSite=Lax. O beta usa HTTPS na mesma origem.

Um operador com acesso direto ao banco pode provisionar o primeiro administrador inserindo em `invitation` o SHA-256 hexadecimal de um token aleatório de 32 bytes codificado em Base64 URL sem preenchimento, a função `ADMIN` e uma expiração curta. Use a sessão do administrador para emitir convites de usuário em `POST /api/admin/invitations`. O sistema entrega cada token uma vez e armazena seu hash. Compartilhe o token por canal privado. Senhas usam BCrypt e a conta é criada na mesma transação que consome o convite.

Contas `USER` acessam o catálogo compartilhado. Cadastro direto, importação histórica manual, configuração e histórico de sincronização e Actuator exigem sessão `ADMIN`. O proxy de produção deve encaminhar apenas `/api` e manter Actuator privado. O backend deriva o ID da conta da sessão e revalida sua situação antes de executar a operação. Login inválido usa resposta genérica. A aplicação limita por padrão 10 tentativas de login por minuto por IP observado e 30 buscas por minuto por conta. Atrás de proxy sem encaminhamento confiável, o limite de login é compartilhado pelo IP do proxy.

## Dados da conta e recuperação

`PATCH /api/me` altera `displayName`. `GET/PATCH /api/me/preferences` consulta ou grava até cinco idiomas em ordem de preferência. `GET /api/me/data` exporta os dados pessoais da sessão e `DELETE /api/me/data` requer o campo `password`. A exclusão remove a conta do banco operacional e invalida o acesso das sessões existentes. `GET /api/privacy` informa finalidade, retenção operacional, canal de direitos e contato. Configure `tracker.privacy.contact` com o contato real do controlador e informe a retenção de backups antes de abrir o beta. Convites expirados são eliminados na rotina diária. [Direitos dos titulares na ANPD](https://www.gov.br/anpd/pt-br/assuntos/titular-de-dados-1/direito-dos-titulares)

Para recuperar uma conta `USER`, o administrador confere a identidade pelo canal já conhecido usado no convite. Com essa conferência, solicita `POST /api/admin/users/{id}/recovery` e entrega o token por canal privado. `POST /api/auth/recover` recebe o token e uma nova senha. O token expira em 30 minutos, é de uso único e invalida as sessões anteriores ao ser consumido. A emissão de outro token invalida o anterior. O administrador não define nem recebe a senha. Cadastro público segue fora deste procedimento.

## Custo
Desenvolvimento local sem hospedagem paga. Beta: teto R$50/mês total recorrente. Exemplo hipotético: VPS R$30 + domínio R$40/ano amortizado (R$3,33/mês) + backup R$0–10 = R$33,33–43,33/mês. Não é cotação. Verificar renovação, câmbio, impostos, licença e franquias. Servidor gratuito pode ser indisponível ou recuperado pelo fornecedor. VPS única é ponto único de falha; aceitar no beta com backup externo e restauração testada. Não prometer alta disponibilidade.

## Busca do catálogo

`GET /api/catalog/search?q=...&page=0&size=20` consulta o PostgreSQL, incluindo títulos localizados e alternativos. Use `source=external` para consultar o MangaDex. O resultado informa `source`, `page`, `size` e `hasMore`. Resultados externos têm `id` local nulo e incluem a referência externa. A rota antiga de busca no provedor compartilha o cache de 512 combinações por cinco minutos. Somente respostas bem-sucedidas entram no cache. Buscar não importa obras. Títulos alternativos são registrados nos novos cadastros, sem carga em massa dos cadastros antigos.

## Importação histórica ao seguir

`POST /api/me/library` recebe `mangaId` ou a dupla `provider` e `externalId`. O cadastro externo usa os metadados do catálogo central. A importação de capítulos fica em uma fila PostgreSQL com uma entrada por obra e retorna `202` enquanto está pendente ou em execução. O assinante consulta `GET /api/me/library/{mangaId}/history-job` e pode repetir um resultado terminal em `POST /api/me/library/{mangaId}/history-job/retry` após o prazo informado. Falhas transitórias têm até três tentativas automáticas. A pausa do provedor preserva a entrada e o histórico registrado. O worker compartilha o lock de execução com o sincronizador da M1. Um job interrompido é retomado pelo próximo worker e os capítulos são relidos de forma idempotente.

## Biblioteca por conta

`GET /api/me/library` aceita `page`, `size` e filtro opcional `status`. `GET/PATCH/DELETE /api/me/library/{mangaId}` consulta, altera `status` ou remove uma entrada. Uma entrada de outra conta resulta em `404`. A entrada começa como `PLANNED` e aceita `READING`, `PLANNED`, `COMPLETED`, `PAUSED` e `DROPPED`. O último unfollow desativa o rastreamento da obra e mantém catálogo e histórico. Seguir novamente reativa o tracking conforme a cadência da obra. A biblioteca integra a exportação pessoal e é removida na exclusão da conta.

## Detalhes e cobertura da obra

`GET /api/mangas/{id}` informa a referência da fonte, idioma original, estado da obra e da importação histórica. `coverage` distingue capítulos conhecidos de publicações e apresenta as contagens por idioma. `officialTotal` é nulo quando não temos total oficial autorizado. O objeto `cover` sinaliza `kind: "placeholder"` com URL nula. A API não consulta nem distribui capas enquanto a autorização estiver pendente.

## Progresso de leitura

`PUT/DELETE /api/me/library/{mangaId}/chapters/{chapterId}/read` marca ou desmarca pelo ID interno do capítulo. `PUT /api/me/library/{mangaId}/chapters/read` recebe `chapterIds` e `read` para até 100 entradas. A API exige que a conta siga a obra e valida todo o lote antes de gravar. A mesma marca vale para suas traduções e é preservada ao desfazer o seguimento. O progresso integra a exportação e é removido ao excluir a conta.

`GET /api/me/library/{mangaId}/pending` usa o primeiro idioma preferido se `language` estiver ausente e aceita `page` e `size`. As contagens de conhecidos, lidos e pendentes incluem apenas capítulos visíveis que tenham uma publicação naquele idioma. `officialTotal` permanece nulo. A correção de uma publicação muda a visibilidade do capítulo sem transferir a marca de leitura para outro ID.

## Feed pessoal

`GET /api/me/feed` usa os idiomas preferidos e aceita filtro `language`, `page` e `size`. Considera publicações detectadas pelo sincronizador e publicadas e observadas a partir do seguimento da obra. A carga histórica fica fora do feed. Para cada capítulo e idioma, a publicação elegível mais antiga representa o lançamento. A ordenação é por data de publicação decrescente, ID interno do capítulo decrescente e idioma. A marca lógica de leitura acompanha as traduções.

## Notificações internas

`GET /api/me/notifications` lista notificações da conta com `page`, `size` e `unreadOnly`. `PUT /api/me/notifications/{id}/read` registra a leitura de forma idempotente. A exportação da conta inclui as notificações, que são removidas com a conta.

A notificação é gravada na transação da publicação para quem já seguia a obra na data do lançamento e prefere o idioma. A chave única usa conta, capítulo, idioma e tipo. Importações históricas, reprocessamentos e correções de publicações existentes ficam fora da geração de alertas. V13 não cria notificações retroativas. Web Push permanece adiado.

## Frontend

O workspace Angular em `frontend/` usa URLs relativas sob `/api`. O proxy de desenvolvimento e o Caddy mantêm a mesma origem para sessão e API. O Caddy serve o build estático com fallback para as rotas do Angular. A guarda de navegação consulta `GET /api/me`; o Spring Security aplica a autorização. Cada mutação obtém o CSRF corrente pela API. Nenhum token de sessão é salvo pelo Angular.

Feed, busca, biblioteca, detalhes e perfil apresentam estados de carregamento, erro e vazio. A obra exibe o estado da importação e a cobertura observada. [Execução e testes do frontend](../../frontend/README.md)

## Operação

O Compose de produção mantém um backend com scheduler único, PostgreSQL em rede privada e Caddy como entrada HTTPS. O Actuator usa loopback no contêiner do backend. Imagens versionadas, healthchecks e o backup criptografado externo suportam deploy e recuperação. [Operação e restauração](OPERATIONS.md) · [Orçamento](BUDGET.md)

## Consulta de uma sincronização solicitada

`POST /api/mangas/{id}/sync` retorna `202` com `runId`, `statusUrl` e o mesmo caminho no cabeçalho `Location`. O administrador acompanha a execução pelo caminho retornado, inclusive enquanto ela estiver na fila. Se um processo cair após iniciar a execução, o ID original registra `FAILED` com `INTERRUPTED` e a retomada aparece como nova execução no histórico.
