import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const day = 86_400_000;
const languages = ['en', 'pt-br'];
const time = value => value ? Date.parse(value) : NaN;

function number(value) {
  const text = String(value ?? '').trim();
  if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/.test(text)) return text;
  const [whole, fraction = ''] = text.replace(/^[+-]/, '').split('.');
  const canonical = (whole.replace(/^0+(?=\d)/, '') || '0') + (fraction.replace(/0+$/, '') ? '.' + fraction.replace(/0+$/, '') : '');
  return text.startsWith('-') && canonical !== '0' ? '-' + canonical : canonical;
}

const key = (manga, volume, chapter, language) => JSON.stringify([manga, number(volume), number(chapter), language]);
const percentile = (values, p) => values.length
  ? Math.round(values.toSorted((a, b) => a - b)[Math.ceil(values.length * p) - 1] / 1_000)
  : null;

export function coverageReport({ startUtc, asOf, cohort, observations, official, snapshot }) {
  const start = time(startUtc);
  const end = start + 30 * day;
  const asOfMs = time(asOf);
  if (!Number.isFinite(start) || !Number.isFinite(asOfMs) || asOfMs < start) {
    throw new Error('Informe um início válido e um corte igual ou posterior.');
  }
  const cutoff = Math.min(end, asOfMs);
  const works = new Map(cohort.map(work => [String(work.mangaId), work.externalId]));
  const inWindow = value => time(value) >= start && time(value) <= cutoff;
  const events = observations.filter(event => works.has(String(event.mangaId)) && inWindow(event.observedAt));
  const probes = new Map();
  for (const event of events.filter(event => event.kind === 'probe' && event.complete)) {
    const times = probes.get(String(event.mangaId)) ?? [];
    times.push(time(event.observedAt));
    probes.set(String(event.mangaId), times);
  }
  const anonymousGaps = events.filter(event => ['provider-gap', 'provider-stop', 'tracker-gap'].includes(event.kind)).length;
  const incompleteProbes = events.filter(event => event.kind === 'probe' && !event.complete).length;
  let cadenceGaps = 0;
  for (const id of works.keys()) {
    const times = (probes.get(id) ?? []).toSorted((a, b) => a - b);
    const points = [start, ...times, cutoff];
    cadenceGaps += points.slice(1).filter((next, index) => next - points[index] > 20 * 60_000).length;
  }

  const officialKeys = new Map();
  const cohortIds = new Set(works.values());
  for (const release of official.releases ?? []) {
    if (!cohortIds.has(release.mangaExternalId) || !languages.includes(release.language)
        || !number(release.chapter) || !inWindow(release.officialPublishedAt)
        || !release.sourceUrl || !release.region) continue;
    officialKeys.set(key(release.mangaExternalId, release.volume, release.chapter, release.language), release.language);
  }

  const publications = new Map();
  let duplicatePublicationIds = 0;
  for (const row of snapshot.publications ?? []) {
    if (publications.has(row.publicationId)) duplicatePublicationIds++;
    else publications.set(row.publicationId, row);
  }
  const matches = new Map();
  for (const event of events) {
    if (event.kind !== 'publication' || !event.previousCompleteProbeAt || !number(event.chapter)) continue;
    const matchKey = key(works.get(String(event.mangaId)), event.volume, event.chapter, event.language);
    const tracked = publications.get(event.externalId);
    if (!officialKeys.has(matchKey) || !tracked || !inWindow(tracked.firstSeenAt)
        || key(tracked.mangaExternalId, tracked.volume, tracked.chapter, tracked.language) !== matchKey) continue;
    const previous = time(event.previousCompleteProbeAt);
    const observed = time(event.observedAt);
    const detected = time(tracked.firstSeenAt);
    const timelyProbe = previous >= start && observed > previous && observed - previous <= 20 * 60_000;
    const delay = timelyProbe && detected >= previous
      ? { lower: Math.max(0, detected - observed), upper: detected - previous }
      : null;
    const current = matches.get(matchKey);
    if (!current || detected < current.detected) matches.set(matchKey, { detected, delay });
  }

  const outcomes = new Map();
  for (const event of events) {
    if (event.kind === 'tracker' && event.run?.id) outcomes.set(`${event.mangaId}/${event.run.id}`, event.run.status);
  }
  const byLanguage = Object.fromEntries(languages.map(language => {
    const expected = [...officialKeys].filter(([, item]) => item === language).map(([id]) => id);
    const detected = expected.map(id => matches.get(id)).filter(Boolean);
    const delays = detected.map(item => item.delay).filter(Boolean);
    const designComplete = official.completeLanguages?.includes(language) === true;
    return [language, {
      expected: expected.length, detected: detected.length,
      coverage: expected.length ? detected.length / expected.length : null,
      officialEvidenceComplete: designComplete,
      delaySamples: delays.length,
      p50Seconds: { lower: percentile(delays.map(item => item.lower), .5), upper: percentile(delays.map(item => item.upper), .5) },
      p95Seconds: { lower: percentile(delays.map(item => item.lower), .95), upper: percentile(delays.map(item => item.upper), .95) },
    }];
  }));
  const gaps = { cadenceGaps, incompleteProbes, errors: anonymousGaps };
  const checkpoints = (snapshot.checkpoints ?? []).filter(row => cohortIds.has(row.mangaExternalId)).map(row => ({
    ...row, ageSeconds: time(row.confirmedThrough) <= cutoff ? Math.floor((cutoff - time(row.confirmedThrough)) / 1_000) : null,
  }));
  const enoughEvidence = asOfMs >= end && Object.values(gaps).every(count => count === 0)
    && Object.values(byLanguage).every(item => item.officialEvidenceComplete && item.delaySamples >= 20);
  return {
    startUtc, endUtc: new Date(end), asOf, titles: works.size, gaps, byLanguage, duplicatePublicationIds, checkpoints,
    syncFailures: [...outcomes.values()].filter(state => ['FAILED', 'PARTIAL', 'DEFERRED'].includes(state)).length,
    decision: !enoughEvidence ? 'INCONCLUSIVA'
      : duplicatePublicationIds === 0 && Object.values(byLanguage).every(item => item.coverage >= .9 && item.p95Seconds.upper <= 1_800)
        ? 'META_ATINGIDA' : 'META_NÃO_ATINGIDA',
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [directory, startUtc, officialFile, snapshotFile, asOf = new Date().toISOString()] = process.argv.slice(2);
  if (!directory || !startUtc || !officialFile || !snapshotFile) {
    throw new Error('Uso: node m03-report.mjs diretório início-UTC oficiais.json banco.json [corte-UTC]');
  }
  const read = file => readFileSync(file, 'utf8').replace(/^\uFEFF/, '');
  const observations = read(join(directory, 'observations.jsonl')).split(/\r?\n/).filter(Boolean).map(line => JSON.parse(line));
  console.log(JSON.stringify(coverageReport({ startUtc, asOf, observations,
    cohort: JSON.parse(read(join(directory, 'cohort.json'))), official: JSON.parse(read(officialFile)),
    snapshot: JSON.parse(read(snapshotFile)),
  }), null, 2));
}
