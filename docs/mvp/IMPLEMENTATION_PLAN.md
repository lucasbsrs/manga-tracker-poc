# Plano de evolução — Manga Tracker MVP

## Base e restrições
Base: branch master de https://github.com/lucasbsrs/manga-tracker-poc, README, ARCHITECTURE.md e VALIDATION.md consultados em 09/12/2026. A documentação relata 23 testes aprovados, 1.344 publicações reais em duas obras e detecção controlada; atraso real ainda inconclusivo. Não houve execução independente nesta análise. Antes de alterar código, conferir HEAD, AGENTS.md, migrations, testes e contratos reais. Preservar documentação e dados da POC. Não recriar projeto nem alterar migrations aplicadas.

Objetivo: beta web responsivo em português, 20–50 convidados, orçamento recorrente máximo de R$ 50 incluindo domínio amortizado, backup e serviços. Nenhum gasto sem autorização. Sem leitura/hospedagem de páginas, app nativo, IA, pagamentos, microsserviços, Redis ou AWS gerenciada. Uso de metadados, capas e links condicionado à autorização das fontes; API pública não implica licença comercial.

## M0 — Baseline e validação (P0)
- [x] M0.1 Registrar SHA, árvore, dependências, endpoints e esquema existentes; executar mvn -B -ntp clean verify com PostgreSQL de teste isolado; registrar resultados e falhas. [Evidências da baseline](PROGRESS.md).
- [x] M0.2 Validar condições de uso e limites do MangaDex; registrar evidência, atribuição, retenção e restrições comerciais; bloquear publicação se direitos não esclarecidos. [Auditoria concluída; publicação bloqueada](PROGRESS.md#m02--condições-de-uso-e-limites-do-mangadex--9-de-dezembro-de-2026).
- [ ] M0.3 Monitorar 10–20 obras por 30 dias com cadência real, incluindo títulos semanais, mensais e finalizados. Comparar lançamentos oficiais autorizados e disponibilidade observada por idioma. Registrar lacunas, amostra e atraso; não confundir publishAt com disponibilidade real. [Protocolo da coleta](M03_OBSERVATION.md).
- [ ] M0.4 Criar relatório de cobertura: detectados/esperados por idioma, p50/p95 de atraso, falhas, duplicidades, idade dos checkpoints. Meta proposta: 90% de cobertura no recorte escolhido, zero duplicatas, p95 até 30 min após disponibilidade observada, com amostra suficiente (alvo 20 releases). Se insuficiente, estender observação ou reduzir escopo; não declarar sucesso.
Aceite: baseline reproduzível, riscos documentados, decisão de fonte; M0.3 pode correr em paralelo, mas bloqueia lançamento público se inconclusivo.

## M1 — Robustez e custo do tracking (P0; depende M0.1)
- [x] M1.1 Isolar falhas entre consultas por publicação, atualização e reconciliação; respeitar pausa global e não avançar checkpoint em falha. [Evidências](PROGRESS.md#m11--isolamento-de-falhas--9-de-dezembro-de-2026).
- [x] M1.2 Persistir cooldown do provider (Retry-After quando disponível); distinguir 429/503, aplicar backoff limitado e jitter; evitar disputa entre busca e scheduler. [Evidências](PROGRESS.md#m12--cooldown-persistente-do-provedor--9-de-dezembro-de-2026).
- [x] M1.3 Manter uma instância explicitamente; impedir sobreposição por obra; recuperar jobs interrompidos; testar restart durante processamento.
- [x] M1.4 Testar paginação mutável, teto de 10 mil e cobertura parcial; não ocultar lacunas. Definir política de correções e capítulos órfãos preservando IDs e progresso futuro.
- [x] M1.5 Introduzir next_sync_at e seleção limitada de obras acompanhadas; intervalos configuráveis (15–60 min ativas, 12h mensais, 7 dias hiato, finalizadas sob demanda). Reativar ao seguir novamente. Não eliminar dados ao deixar de seguir.
- [x] M1.6 Medir ciclo, chamadas por provider, fila atrasada, memória e checkpoints. Comparar feed global autorizado versus polling atual; só migrar se evidência justificar. [Medição e decisão](PROGRESS.md#m16--medição-do-tracking-e-comparação-de-alternativas).
- [x] M1.7 (P1) Investigar os timeouts de consulta de capítulos e feed observados durante a sincronização. Reproduzir com feed controlado, medir as consultas durante o ciclo e validar a leitura durante o processamento e a visibilidade de uma publicação nova após a conclusão. Incluir na resposta `202` uma referência à execução para que o cliente possa consultar o estado do pedido específico.
Aceite: testes de falha, replay, concorrência, restart, rate limit e cobertura parcial; nenhum checkpoint perdido; ciclo cabe no orçamento de requisições documentado.

## M2 — Identidade e segurança (P0; depende M0.1)
- [x] M2.1 Spring Security, sessão HTTP com cookie Secure/HttpOnly/SameSite, CSRF para mutações, mesma origem em produção; senhas com BCrypt ou Argon2, nunca em logs. Beta por convite de uso único, expirável, armazenado como hash; login/logout e GET /api/me.
- [x] M2.2 Roles USER/ADMIN; autorização por proprietário em toda consulta/mutação; limitar login e busca; respostas genéricas para credenciais inválidas. Não expor Actuator ou endpoints de sync/import administrativos.
- [x] M2.3 Perfil, preferências de idioma, exportação e exclusão de conta; aviso de privacidade, retenção e contato LGPD. Recuperação de conta no beta por procedimento administrativo seguro, sem envio de senha; antes de cadastro público implementar recuperação verificada.
Aceite: testes 401/403, CSRF, isolamento A/B, sessão invalidada no logout, convite expirado, exclusão/exportação.

## M3 — Catálogo e biblioteca (P0; depende M1/M2)
- [x] M3.1 Busca local paginada com títulos alternativos; busca externa explícita quando necessário, cache Caffeine limitado e TTL; não importar resultados automaticamente.
- [x] M3.2 Ao seguir resultado externo, reutilizar cadastro idempotente existente; enfileirar histórico em job PostgreSQL, retornar 202 quando pendente; expor estado e retry controlado. Não bloquear request durante histórico longo.
- [x] M3.3 Biblioteca por usuário com READING, PLANNED, COMPLETED, PAUSED, DROPPED; seguir, alterar status, deixar de seguir; UNIQUE(user_id,manga_id).
- [x] M3.4 Detalhes da obra com fonte, idioma, estado histórico e cobertura; capas somente quando autorizadas, fallback visual.
Aceite: dois usuários seguem mesma obra sem duplicar catálogo/job; falha externa não quebra biblioteca existente; paginação e autorização testadas.

## M4 — Progresso e feed (P0; depende M3)
- [x] M4.1 Marcar/desmarcar capítulo por ID interno, idempotente; validar que pertence à obra e biblioteca do usuário; operação em lote limitada.
- [x] M4.2 Calcular pendentes a partir de capítulos visíveis com publicação no idioma escolhido e ausência de leitura; não criar registros de não lidos. Distinguir progresso conhecido de total oficial desconhecido.
- [x] M4.3 Feed dos mangás seguidos, ordenado por data de publicação e ID estável, paginação, filtros por idioma; deduplicar capítulo/idioma conforme regra documentada; não tratar carga histórica como lançamento novo.
- [x] M4.4 Notificações internas simples, opcional após feed; chave única por usuário/capítulo/idioma/tipo; persistir evento junto à transação se necessário. Web Push adiado.
Aceite: marcar/desmarcar, isolamento entre contas, capítulos fracionários e extras, tradução posterior, correção de número, histórico sem alertas falsos.

## M5 — Angular (P0; depende contratos M2–M4)
Frontend e integração com o backend validados. [Resultados de M5](PROGRESS.md#m5--frontend-angular)

- [x] M5.1 Criar frontend/ sem mover backend existente; Angular estável compatível com Node LTS, lockfile; proxy dev /api para localhost; build estático servido pelo Caddy na mesma origem da API.
- [x] M5.2 Login, convite, navegação, dashboard/feed, busca, detalhes, biblioteca, perfil. Estados loading/empty/error/partial; layout mobile-first, teclado, contraste e labels acessíveis.
- [x] M5.3 Ações de progresso, filtros, paginação, proteção de rotas apenas como UX (backend autoriza); sem tokens em localStorage.
- [x] M5.4 Testes unitários e fluxo E2E: convite -> login -> buscar -> seguir -> histórico -> marcar -> feed -> logout.
- [x] M5.5 (P2) Orientar a recuperação quando a busca externa estiver indisponível. Em resposta a um `503`, informar que a biblioteca continua acessível, oferecer acesso a ela e indicar quando tentar novamente se a API informar um prazo. Validar com uma falha simulada do provedor.
- [x] M5.6 (P2) Explicar a cobertura por idioma nos detalhes da obra. Quando o filtro não retornar publicações, exibir “Nenhum capítulo conhecido neste idioma”. Indicar separadamente quando o total oficial for desconhecido. Validar com uma obra que tenha capítulos em um idioma e nenhum no idioma selecionado.
Aceite: build reproduzível, fluxo completo desktop e celular, erros de provider tratados sem perder dados.

## M6 — Operação e deploy econômico (P0; depende M1–M5)
- [x] M6.1 Dockerfile multi-stage backend e frontend, Compose produção separado, Caddy HTTPS, PostgreSQL em volume persistente sem porta pública, usuário não-root onde possível, secrets fora do Git; healthchecks e restart policy. Um scheduler apenas.
- [x] M6.2 GitHub Actions para mvn verify com banco isolado e npm ci/test/build; deploy manual aprovado inicialmente; imagens versionadas; rollback de app compatível com migrations; backup antes de migração.
  - A abertura automática de PRs segue o [fluxo de branches](../GITFLOW.md).
- [x] M6.3 Backup pg_dump diário criptografado fora da VPS, retenção inicial 7 diários/4 semanais, testar restore em banco separado. RPO 24h, RTO 4h como metas. Rotacionar logs e limitar disco.
- [x] M6.4 Medir RAM/CPU/disco e latência com carga sintética local (10 usuários simultâneos inicialmente), scheduler concorrente; alvo p95 API local <500ms sem chamadas externas, zero OOM. Ajustar heap/pool com evidência. Monitorar uptime, idade do último sync, falhas e backup.
- [x] M6.5 Cotar servidor gratuito elegível ou VPS 2 vCPU/4GB como referência, domínio, backup, impostos e renovação. Só contratar se total <= R$50/mês aprovado; caso contrário manter local ou reduzir escopo. Não usar serviços com cobrança variável sem limites/alertas. [Cotação e decisão aprovada](BUDGET.md)
Aceite: HTTPS, banco/Actuator privados, restore comprovado, deploy e rollback documentados, orçamento aprovado, smoke test.

## M7 — Beta e decisão (depende M0–M6)
O [roteiro do beta](BETA.md) prepara o ensaio e a coleta. O recrutamento e a decisão de publicação dependem da autorização de uso dos metadados e da avaliação da cobertura.
- [ ] M7.1 Convidar 20–50 leitores, divulgar organicamente no Bunker Animes; feedback simples, sem rastreadores de terceiros inicialmente.
- [ ] M7.2 Medir ativação (3 obras seguidas), retorno semanal, erros de catálogo e custo real. Metas exploratórias: 60% ativação, 40% retorno semanal; amostra pequena não comprova mercado.
- [ ] M7.3 Corrigir problemas críticos e decidir lançamento público somente com fonte autorizada, cobertura adequada, segurança, recuperação de conta, backup e orçamento comprovados.

## Depois do beta (não implementar agora)
Web Push, importação MAL/AniList, calendário, segundo provider se lacuna demonstrada, estatísticas avançadas, afiliados, assinatura, Flutter. Cada item requer justificativa de valor, custo e licenciamento.

## Definition of Done por tarefa
Código e migrations revisados; testes executados com evidência; contratos/README atualizados; sem segredos; sem gasto novo; riscos e rollback documentados; PROGRESS.md atualizado. Não marcar concluído se teste não rodou. Não avançar fase sem aprovação. Não fazer push ou contratar serviço sem autorização.

Para entregas com comportamento visível ao usuário, solicite uma rodada de aceite ao agente [manga_tracker_cliente](../../.codex/agents/manga_tracker_cliente.toml) após a implementação. Exemplo de pedido no Codex: “Use o subagente `manga_tracker_cliente` para validar os critérios de aceite de M2.1 em uma instância local isolada e reportar as evidências.” O agente usa o contrato documentado e as interfaces públicas. A suíte Maven continua responsável pela regressão automatizada. O agente atua sob demanda e não requer serviço ou dependência adicional no Manga Tracker. A primeira rodada de aceite fica pendente até que o agente seja carregado no Codex e tenha uma instância de teste disponível.
