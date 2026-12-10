import assert from 'node:assert/strict';
import test from 'node:test';
import { coverageReport } from './m03-report.mjs';

test('separates baseline observations, official releases and observation uncertainty', () => {
  const startUtc = '2026-12-09T00:00:00Z';
  const release = { mangaExternalId: 'external-work', volume: null, chapter: '02.50', language: 'en',
    officialPublishedAt: '2026-12-09T00:10:00Z', sourceUrl: 'https://example.invalid/official', region: 'BR' };
  const report = coverageReport({
    startUtc, asOf: '2026-12-09T00:31:00Z', cohort: [{ mangaId: 1, externalId: release.mangaExternalId }],
    official: { completeLanguages: ['en'], releases: [release, release] },
    observations: [
      { kind: 'probe', mangaId: 1, observedAt: '2026-12-09T00:01:00Z', complete: true },
      { kind: 'publication', mangaId: 1, externalId: 'baseline', chapter: '2.5', language: 'en',
        observedAt: '2026-12-09T00:01:00Z' },
      { kind: 'publication', mangaId: 1, externalId: 'fresh', chapter: '2.5', language: 'en',
        previousCompleteProbeAt: '2026-12-09T00:01:00Z', observedAt: '2026-12-09T00:16:00Z' },
      { kind: 'probe', mangaId: 1, observedAt: '2026-12-09T00:16:00Z', complete: true },
      { kind: 'provider-gap', mangaId: 1, observedAt: '2026-12-09T00:30:00Z' },
    ],
    snapshot: { publications: [{ ...release, publicationId: 'fresh', firstSeenAt: '2026-12-09T00:14:00Z' }] },
  });
  assert.equal(report.byLanguage.en.expected, 1);
  assert.equal(report.byLanguage.en.detected, 1);
  assert.deepEqual(report.byLanguage.en.p95Seconds, { lower: 0, upper: 780 });
  assert.equal(report.byLanguage['pt-br'].coverage, null);
  assert.equal(report.gaps.errors, 1);
  assert.equal(report.decision, 'INCONCLUSIVA');
});
