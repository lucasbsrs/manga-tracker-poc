
# Manga Tracker POC

## Objetivo

Desenvolver uma prova de conceito de um sistema de
rastreamento automático de lançamentos de mangás,
inspirado no MangaTime.

## Contexto

Antes de implementar qualquer funcionalidade, consulte:

- docs/REQUIREMENTS.md
- docs/ARCHITECTURE.md
- docs/IMPLEMENTATION_PLAN.md

## Stack tecnológica

- Java 21
- Spring Boot 3.x
- Maven
- PostgreSQL
- Spring Data JPA
- Spring RestClient
- Flyway
- Docker Compose
- JUnit 5
- Mockito
- WireMock

## Regras de desenvolvimento

- Utilize arquitetura de ports e adapters simplificada.
- Organize os pacotes por domínio.
- Utilize injeção de dependência por construtor.
- Utilize records para DTOs quando apropriado.
- Separe entidades de persistência dos DTOs externos.
- Não exponha entidades JPA diretamente nos controllers.
- Utilize migrations para alterações no banco.
- Garanta idempotência na importação de capítulos.
- Respeite os limites das APIs externas.
- Não adicione dependências desnecessárias.
- Não utilize versões SNAPSHOT.

## Regras de execução

- Implemente somente a etapa solicitada.
- Execute os testes após cada implementação.
- Não marque tarefas como concluídas sem validação.
- Documente decisões técnicas relevantes.
- Atualize o plano de implementação.
- Não realize commits ou pushes sem autorização.
- Não avance para a próxima etapa automaticamente.

## Restrições da POC

- Não implementar frontend.
- Não implementar autenticação.
- Não implementar microsserviços.
- Não utilizar serviços AWS inicialmente.
- Não armazenar imagens ou páginas dos capítulos.
- Trabalhar somente com metadados autorizados.


## Diretrizes de infraestrutura e custos

- Priorizar soluções gratuitas e open source.
- Manter o custo operacional inicial abaixo de R$ 50/mês.
- Utilizar arquitetura de monólito modular.
- Utilizar Docker Compose para desenvolvimento e produção.
- Evitar microsserviços prematuros.
- Evitar serviços cloud gerenciados pagos inicialmente.
- Utilizar PostgreSQL como banco principal.
- Utilizar PostgreSQL para pesquisa e jobs persistidos.
- Utilizar Caffeine para cache local.
- Utilizar Spring Scheduler para tarefas agendadas.
- Priorizar frontend Angular estático.
- Importar mangás sob demanda quando possível.
- Minimizar requisições às APIs externas.
- Respeitar licenciamento e limites dos providers.
- Implementar backups externos e testes de restauração.
- Documentar o impacto financeiro de novas dependências.
- Não adicionar serviços pagos sem aprovação.
- Escalar infraestrutura somente mediante métricas reais.
