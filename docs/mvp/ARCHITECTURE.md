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

## Custo
Desenvolvimento local sem hospedagem paga. Beta: teto R$50/mês total recorrente. Exemplo hipotético: VPS R$30 + domínio R$40/ano amortizado (R$3,33/mês) + backup R$0–10 = R$33,33–43,33/mês. Não é cotação. Verificar renovação, câmbio, impostos, licença e franquias. Servidor gratuito pode ser indisponível ou recuperado pelo fornecedor. VPS única é ponto único de falha; aceitar no beta com backup externo e restauração testada. Não prometer alta disponibilidade.
