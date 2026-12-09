# Progresso da POC

## Etapa atual

T05 concluída. Plano da POC concluído.

## Etapas

- [x] Fundação do projeto
- [x] Integração com MangaDex
- [x] Importação de mangás
- [x] Importação de capítulos
- [x] Tracking automático e gatilho manual
- [x] Validação da POC

## Decisões técnicas

- O gatilho manual reutiliza o worker e o bloqueio por obra da sincronização agendada. O POST retorna `202` e a execução recebe o gatilho `MANUAL` ao começar.
- O histórico de sincronização é paginado por obra. As consultas de capítulos expõem o atraso persistido por publicação.

## Testes executados

- `mvn -B -ntp clean verify` com `POSTGRES_PORT=5433`: 23 testes aprovados, sem falhas, erros ou ignorados. O cenário controlado com agendador real verificou atraso de 5 segundos e ausência de contagem duplicada.
- PostgreSQL saudável no Compose, migrações V1–V3 aplicadas e Actuator com estado `UP`.

## Problemas conhecidos

- A porta 5432 estava ocupada no Windows. Esta validação usou a porta 5433.
- A fila de pedidos manuais fica em memória. Um reinício descarta pedidos ainda enfileirados.
- Em 9 de dezembro de 2026, um ciclo com cadência padrão concluiu a sincronização de Blue Lock e One Piece, com 1.344 publicações na linha de base e zero novas inserções. A [observação](VALIDATION.md) ficou inconclusiva para atraso real.

## Próxima tarefa

Repetir a coleta em uma janela com lançamentos para obter uma amostra real de atraso de detecção.
