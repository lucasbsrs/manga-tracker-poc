# M0.3 · Protocolo de observação local

A coleta compara lançamentos oficiais com a disponibilidade observada no catálogo do MangaDex e com a detecção pelo rastreador. Ela ocorre em ambiente local isolado, com o JAR da POC e PostgreSQL do Compose. Os registros da coleta ficam fora do Git. O bloqueio de publicação do beta registrado na M0.2 continua em vigor.

## Coorte e fontes

O [arquivo da coorte](../../scripts/mvp/m03-cohort.csv) identifica 10 obras pelo UUID da edição principal no MangaDex. O recorte inclui quatro séries semanais, duas mensais e quatro finalizadas. A cadência é uma classificação da coorte. Pausas editoriais, extras e diferenças de edição devem ser anotados no registro de referência.

- Para lançamentos oficiais em inglês, verificar as páginas da obra no MANGA Plus ou na VIZ e registrar a evidência observada. A disponibilidade regional pode variar. [MANGA Plus](https://mangaplus.shueisha.co.jp/faq/eng/) · [Calendário oficial da VIZ](https://www.viz.com/shonenjump)
- As obras finalizadas funcionam como controle para distinguir novos lançamentos de correções, traduções tardias e recargas. [Catálogo editorial da Shueisha](https://mangaplus.shueisha.co.jp/web_pages/2219/)
- A observação do MangaDex cobre publicações em `en` e `pt-br`. Registrar uma publicação oficial em português apenas quando houver fonte autorizada para aquele capítulo em português. Sem evidência oficial no idioma, registrar a lacuna correspondente em vez de usar a edição inglesa como substituta.

## Coleta e comparação

O Spring Scheduler roda a cada 15 minutos. O observador também sonda uma página de até 100 itens por obra a cada 15 minutos, com requisições sequenciais e uma pausa de um segundo entre obras. O filtro fixo por `updatedAtSince` começa 48 horas antes da janela para permitir uma linha de base. Uma página truncada ou com erro não é evidência de ausência. A primeira sondagem de cada obra constitui a linha de base. O observador grava apenas metadados necessários para correlacionar observações e resultados, sem armazenar conteúdo, imagens ou a resposta bruta. Ao receber `429`, `403` ou HTML do provedor, o observador encerra a execução para revisão.

Registrar diariamente os lançamentos oficiais observados em um arquivo privado no diretório da coleta. Formato CSV sugerido:

```csv
mangaExternalId,volume,chapter,language,officialPublishedAt,officialDatePrecision,officialObservedAt,sourceUrl,region,notes
```

- Usar timestamps UTC com fuso explícito. Se a fonte só informar o dia, registrar precisão de dia e evitar subtração em minutos. Preservar a URL de evidência e região observada. Registrar feriados, pausas, páginas inacessíveis e incompatibilidade de numeração.
- Correlacionar por obra, volume quando disponível, número e idioma. Capítulos sem número, versões alternativas e extras exigem conferência antes de serem classificados como correspondência. Usar o ID externo da publicação para cruzar a observação do MangaDex com a linha persistida pelo tracker.
- Manter quatro horários distintos: `officialPublishedAt` da fonte oficial, `publishAt` informado pelo MangaDex, `observedAt` da primeira sondagem que retornou a publicação e `first_seen_at` persistido pela POC. O evento inclui `previousCompleteProbeAt`, limite inferior possível da disponibilidade **dentro do recorte observado** quando houve sondagem completa anterior. Se o tracker detectar antes da sondagem, registrar a ordem observada e a incerteza, sem interpretar a diferença negativa como atraso real.
- Manter os resultados da linha de base separados da amostra de lançamentos novos. Tratar sondagens incompletas, interrupções, bloqueios e ausência de evidência oficial como lacunas de observação. O comparativo final da M0.3 reúne a amostra e lacunas. Indicadores agregados e decisão de cobertura são M0.4.

## Operação

O [observador](../../scripts/mvp/Observe-M03.ps1) escreve `cohort.json` e `observations.jsonl` no diretório privado. O [iniciador](../../scripts/mvp/Start-M03.ps1) executa uma instância própria na porta 18081 e encerra o processo Java ao terminar a janela ou sair por erro. Para retomar depois de uma interrupção, preservar o banco, o diretório e o horário inicial. A janela termina 30 dias após o horário inicial configurado. Suspensão ou reinício da máquina deixa uma lacuna e requer retomada manual.

```powershell
$env:POSTGRES_PORT = '55435'
$env:POSTGRES_DB = 'manga_tracker_m03'
docker compose -p manga-tracker-m03 up -d --wait postgres

# Criar apenas na configuração inicial, se o banco da observação ainda não existir.
docker compose -p manga-tracker-m03 exec -T postgres createdb -U manga_tracker manga_tracker_m03_observe

$directory = Join-Path $env:LOCALAPPDATA 'MangaTracker/m03-20261209-observation'
$startUtc = '2026-12-09T18:27:03.1678238+00:00'
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File ./scripts/mvp/Start-M03.ps1 -Directory $directory -StartUtc $startUtc -Jar ./target/manga-tracker-poc-0.1.0.jar
```

O iniciador usa o JDK indicado em `JAVA_HOME`. O banco `manga_tracker_m03` é de testes. O JAR de observação usa `manga_tracker_m03_observe`, evitando incluir registros sintéticos na coorte.

O histórico local está em `GET /api/mangas/{id}/sync-runs`; o banco isolado guarda os timestamps por publicação. Cruzamento local para a análise por ID:

```sql
SELECT m.external_id AS manga_id, c.volume, c.chapter_number,
       p.external_id AS publication_id, p.translated_language,
       p.publish_at, p.first_seen_at
FROM manga m
JOIN chapter c ON c.manga_id = m.id
JOIN chapter_publication p ON p.chapter_id = c.id
WHERE p.translated_language IN ('en', 'pt-br')
ORDER BY p.first_seen_at, p.id;
```

## Relatório de cobertura

Gere o snapshot do banco em modo somente leitura e mantenha os arquivos fora do Git.

```powershell
Get-Content -Raw scripts/mvp/m03-snapshot.sql |
  docker exec -i manga-tracker-m03-postgres-1 psql -X -At -v ON_ERROR_STOP=1 -U manga_tracker -d manga_tracker_m03_observe |
  Set-Content -Encoding UTF8 (Join-Path $directory 'snapshot.json')
$official = @{ completeLanguages = @(); releases = @(Import-Csv (Join-Path $directory 'oficiais.csv')) }
$official | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 (Join-Path $directory 'oficiais.json')
node scripts/mvp/m03-report.mjs $directory $startUtc (Join-Path $directory 'oficiais.json') (Join-Path $directory 'snapshot.json')
```

Preencha `completeLanguages` somente após revisar todo o recorte oficial do idioma. Para datas com precisão de dia, represente o dia em UTC e preserve a precisão no CSV. O relatório mede atraso entre a sondagem do MangaDex e a detecção, separadamente da data oficial. A faixa de atraso usa a sondagem anterior completa e a primeira observação. Lacunas, idiomas sem evidência e amostras insuficientes mantêm a decisão inconclusiva. O resumo automático não substitui a conferência editorial das correspondências e dos casos ambíguos.
