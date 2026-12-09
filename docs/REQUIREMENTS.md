# Requisitos do Manga Tracker

## Objetivo e escopo

Validar se uma aplicação consegue importar o histórico de um mangá e detectar automaticamente novas publicações disponibilizadas pelo MangaDex. A API REST atende quem opera e valida a POC em ambiente local.

A POC acompanha obras cadastradas explicitamente e armazena apenas metadados autorizados. Frontend, autenticação, microsserviços, AWS, leitura de capítulos, armazenamento de imagens e páginas e integração com outros provedores fazem parte do escopo excluído.

## Requisitos funcionais

| ID | Requisito | Critério de aceite |
| --- | --- | --- |
| RF-01 | Pesquisar mangás por título no MangaDex. | A pesquisa retorna resultados paginados com título e identificador externo. |
| RF-02 | Cadastrar uma obra e persistir seus metadados no PostgreSQL. | Repetir o cadastro retorna a mesma obra local. |
| RF-03 | Importar o histórico disponível de publicações. | Um feed com múltiplas páginas é percorrido e uma cobertura parcial fica explícita quando o limite externo impede a conclusão. |
| RF-04 | Distinguir capítulos lógicos de publicações. | Traduções e versões com IDs externos distintos coexistem sob o mesmo capítulo numerado. A consulta pode filtrar por idioma. |
| RF-05 | Detectar novas publicações automaticamente. | Uma publicação disponibilizada após a carga inicial é gravada no próximo ciclo saudável que cobre o item. O agendador dispara a cada 15 minutos. |
| RF-06 | Persistir checkpoints e garantir idempotência. | Falhas e releituras preservam os dados confirmados, a primeira observação e a unicidade das publicações. |
| RF-07 | Disponibilizar operações REST para validação. | É possível buscar, cadastrar, consultar obras e capítulos, solicitar uma sincronização e consultar seu histórico. |
| RF-08 | Medir e registrar a sincronização. | Cada execução registra estado, duração, contagens e erro quando aplicável. O atraso de publicações novas é consultável e agregado em métricas. |
| RF-09 | Permitir integração futura com outros provedores. | O domínio consome uma porta comum e identifica obras e publicações dentro do namespace do provedor. |

## Semântica e critérios do experimento

- Um capítulo é a unidade lógica de uma obra. Uma publicação é uma versão disponibilizada por um provedor em um idioma de tradução. O mesmo capítulo pode ter várias publicações no mesmo idioma.
- O atraso de detecção é a diferença entre a primeira observação persistida e a data de publicação informada pelo provedor. Publicações anteriores ao início do rastreamento ficam fora do histograma. Amostras com timestamps ausentes ou inconsistentes são contabilizadas separadamente.
- A cadência de 15 minutos é a frequência de disparo. O atraso observado também depende da disponibilidade no provedor, da espera pelo próximo ciclo e do processamento.
- O aceite exige uma demonstração reproduzível com uma publicação introduzida após a carga histórica. A observação de títulos reais registra a amostra e o atraso medido. Se nenhuma publicação aparecer durante a janela observada, o resultado com a fonte real é inconclusivo.

## Contrato externo do MangaDex

Documentação oficial consultada em 9 de dezembro de 2026. O contrato publicado será conferido com chamadas pontuais na tarefa T01 do [plano de implementação](IMPLEMENTATION_PLAN.md).

| Operação | Endpoint público | Parâmetros relevantes |
| --- | --- | --- |
| Buscar | `GET /manga` | `title`, `limit` de até 100 e `offset`. |
| Consultar metadados | `GET /manga/{id}` | UUID da obra. |
| Listar publicações | `GET /manga/{id}/feed` | `limit` de até 500, `offset`, `translatedLanguage[]`, `publishAtSince`, `updatedAtSince` e ordenação por `publishAt` ou `updatedAt`. |

A especificação declara essas operações sem autenticação. Os filtros temporais do feed usam UTC com precisão de segundos, no formato `YYYY-MM-DDTHH:mm:ss` sem sufixo de fuso. [OpenAPI oficial do MangaDex](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/raw/main/static/api.yaml)

O limite global documentado é de aproximadamente cinco requisições por segundo por IP. O serviço rejeita `offset + limit > 10.000`, exige TLS 1.3 e um `User-Agent` legítimo e rejeita requisições com `Via`. Continuar enviando chamadas após um `429` pode levar ao bloqueio temporário. [Limitações e requisitos oficiais](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/raw/main/2-limitations.md)

O MangaDex exige atribuição e veda anúncios e serviços pagos. Aplicações que oferecem leitura também devem creditar os grupos de tradução e atender seus pedidos de remoção. [Política de uso oficial](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/blob/main/index.md)

O histórico da POC cobre as publicações retornadas nos filtros e dentro do teto da consulta. A paginação por offset opera sobre um feed mutável e a reconciliação reduz o risco de omissão. Os timestamps do provedor permitem medir atraso em relação ao dado publicado no MangaDex. [OpenAPI oficial](https://gitlab.com/mangadex-pub/mangadex-api-docs/-/raw/main/static/api.yaml)
