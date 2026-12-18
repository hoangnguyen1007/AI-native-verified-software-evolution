'use strict';

const assert = require('node:assert/strict');
const { createServer } = require('node:http');
const { mkdtemp, readFile } = require('node:fs/promises');
const { tmpdir } = require('node:os');
const path = require('node:path');
const { edge, until } = require('./m9-edge.cjs');

async function main([browser]) {
  assert.ok(browser, 'Usage: node ai-review.browser.cjs <edge-exe>');
  const web = path.resolve(__dirname, '../../main/resources/web');
  const mime = { '.html': 'text/html', '.css': 'text/css', '.js': 'text/javascript', '.svg': 'image/svg+xml' };
  const sha = digit => 'sha256:' + digit.repeat(64);
  const repo = 'repo:' + sha('1');
  const graphId = sha('6');
  const snapshot = 'snapshot:' + sha('6');
  const scope = 'analysis:' + sha('2');
  const date = new Date(6 * 86400000).toISOString();
  const job = {
    id: 'run-6', setup: 'example', state: 'SUCCEEDED', stage: 'FINISHED',
    revision: 2, submittedAt: date, finishedAt: date, elapsedMillis: 100, events: [],
    result: { graph: graphId, snapshot, contexts: [snapshot, scope], gapCount: 0, completion: 'COMPLETE', reports: [] }
  };

  const reviewRequests = [];
  const makeReviewData = (lang, cached) => ({
    schema: 'architecture.ai-review:v1',
    trustTier: 'ADVISORY_UNVERIFIED',
    canonicalLeakage: 0,
    status: 'LLM_REVIEW',
    language: lang,
    cached,
    evidenceDigest: sha('9'),
    model: {
      provider: 'OPENAI_COMPATIBLE',
      configuredModel: 'mock-arch-model',
      returnedModel: 'mock-arch-model',
      remote: false,
      latencyMs: 320,
      usage: { inputTokens: 900, outputTokens: 280 }
    },
    evidenceHighlights: {
      analyzedFiles: 48,
      topLanguages: [{ language: 'Java', files: 40 }],
      contextCount: 2,
      analyzedEntities: 24,
      internalDependencies: 38,
      serviceCount: 1,
      syncServiceEdges: 0,
      asyncServiceEdges: 0,
      tangleCount: 1,
      hotspotCount: 2,
      communityCount: 3,
      communityModularity: 0.46,
      inferredLayerStyle: 'Layered Architecture',
      scoreV2: 81.4,
      healthBand: 'Good',
      confidenceTier: 'HIGH',
      openGapCount: 0,
      buildTools: ['Maven'],
      deployArtifacts: ['Dockerfile']
    },
    review: {
      architectureClassification: {
        primaryStyle: lang === 'vi' ? 'Layered Modular Monolith (Viễn cảnh)' : 'Layered Modular Monolith',
        deploymentTopology: 'Modular Monolith',
        codeOrganization: 'Layered Architecture',
        integrationStyle: 'In-Process DI + REST / HTTP API',
        secondaryPatterns: ['Controller-Service-Repository', 'Leiden Communities Q=0.46'],
        confidence: 'HIGH',
        confidenceRationale: lang === 'vi' ? 'Xác nhận qua đồ thị phụ thuộc và Maven.' : 'Corroborated by Maven modules and 3-tier dependency direction.',
        classificationEvidence: ['OrderController -> OrderService -> OrderRepository', '1 Maven module detected']
      },
      executiveSummary: lang === 'vi'
        ? 'Hệ thống tuân thủ mô hình Modular Monolith phân tầng rõ ràng với độ kết dính tốt.'
        : 'This codebase implements a modular layered monolith with strong vertical cohesion.',
      scoreInterpretation: lang === 'vi'
        ? 'Điểm 81.4/100 phản ánh cấu trúc ổn định nhưng có 1 vòng lặp nhỏ cần xử lý.'
        : 'Score 81.4/100 reflects clean layer direction offset by one internal cyclic tangle.',
      strengths: [
        { title: lang === 'vi' ? 'Phân tầng chuẩn xác' : 'Clean Tier Flow', detail: lang === 'vi' ? 'Không có bỏ qua tầng.' : 'Zero controller-to-repository skips.', evidenceRef: 'inferredLayers=Layered' },
        { title: lang === 'vi' ? 'Có bộ test kiểm chứng' : 'Test Suite Present', detail: '', evidenceRef: '' }
      ],
      keyRisks: [
        { severity: 'MEDIUM', title: lang === 'vi' ? 'Vòng lặp phụ thuộc nội bộ' : 'Internal Cyclic Tangle', impact: lang === 'vi' ? 'Cần tách interface.' : 'Extract interface between services.', evidenceRef: 'OrderService <-> BillingService' }
      ],
      prioritizedActions: [
        { priority: 'P1', title: lang === 'vi' ? 'Tách vòng lặp OrderService' : 'Break OrderService Cycle', rationale: lang === 'vi' ? 'Giảm ghép nối chéo.' : 'Eliminate bidirectional coupling.', target: 'com.acme.service.OrderService', effort: 'MEDIUM' }
      ],
      techStackSummary: ['Java', 'Maven', 'Docker'],
      caveats: [lang === 'vi' ? 'Chỉ mang tính tham khảo AI.' : 'Advisory synthesis verified against static graph only.'],
      outputFormat: 'STRUCTURED_JSON'
    }
  });

  const server = createServer(async (req, res) => {
    const route = new URL(req.url, 'http://127.0.0.1').pathname;
    const respond = (data, status = 200) => {
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ data }));
    };
    try {
      if (!route.startsWith('/api/')) {
        const asset = route === '/' ? '/index.html' : route;
        const file = path.join(web, asset.slice(1));
        res.setHeader('Content-Type', mime[path.extname(file)] || 'application/octet-stream');
        res.end(await readFile(file));
      } else if (route === '/api/v1') {
        respond({
          analysisJobsEnabled: true,
          analysisCoverageEnabled: true,
          architectureScoreV2Enabled: true,
          architectureReviewEnabled: true,
          architectureReviewStreamEnabled: true,
          architectureChatEnabled: true,
          architectureChatStreamEnabled: false,
          evolutionEnabled: true,
          analysisModes: ['FULL', 'FAST_ARCHITECTURE']
        });
      } else if (route.endsWith('/setups')) {
        respond({ items: [{ id: 'example', repository: repo }] });
      } else if (route.endsWith('/history')) {
        respond({ items: [job] });
      } else if (route.endsWith('/coverage')) {
        respond({ totalGaps: 0, counted: 0, ledgerTotal: 0, topReasons: [] });
      } else if (route.endsWith('/architecture-score')) {
        respond({
          score: 81.4,
          status: 'COMPLETE',
          healthBand: 'Good',
          scopeMode: 'WHOLE_REPOSITORY',
          dimensions: [{ id: 'coupling', displayName: 'Coupling', status: 'COMPLETE', score: 81.4 }],
          confidence: { tier: 'HIGH', confidenceScore: 90, openGapCount: 0 }
        });
      } else if (route === '/api/v1/graphs/' + graphId + '/architecture-review/stream') {
        let raw = '';
        for await (const chunk of req) raw += chunk;
        const parsed = raw ? JSON.parse(raw) : {};
        reviewRequests.push({ route, ...parsed });
        const lang = parsed.language === 'vi' ? 'vi' : 'en';
        res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-store' });
        res.write('event: stage\ndata: ' + JSON.stringify({ message: lang === 'vi' ? 'Đang gửi ngữ cảnh...' : 'Sending grounded packet...' }) + '\n\n');
        res.write('event: delta\ndata: ' + JSON.stringify({ text: '{"architectureClassification":{"primaryStyle":"Layered Modular Monolith"}' }) + '\n\n');
        res.write('event: complete\ndata: ' + JSON.stringify({ data: makeReviewData(lang, false) }) + '\n\n');
        res.end();
      } else if (route === '/api/v1/graphs/' + graphId + '/architecture-review') {
        let raw = '';
        for await (const chunk of req) raw += chunk;
        const parsed = raw ? JSON.parse(raw) : {};
        reviewRequests.push({ route, ...parsed });
        const lang = parsed.language === 'vi' ? 'vi' : 'en';
        respond(makeReviewData(lang, false));
      } else if (route.includes('/architecture-review')) {
        respond({ error: { code: 'INVALID_REQUEST', message: 'The request does not satisfy the API contract.' } }, 400);
      } else if (route === '/api/v1/graphs/' + graphId + '/conversations') {
        respond({ graph: graphId, conversations: [] });
      } else if (route === '/api/v1/graphs/' + graphId) {
        respond({ snapshot, contexts: [{ identity: snapshot }, { identity: scope }], reports: [] });
      } else {
        respond(null, 404);
      }
    } catch (_) {
      if (!res.headersSent) respond(null, 404);
      else res.end();
    }
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));

  let page;
  try {
    page = await edge(browser, await mkdtemp(path.join(tmpdir(), 'evo-ai-review-')));
    const evaluate = expression => page.evaluate(expression);
    const click = selector => evaluate(`document.querySelector(${JSON.stringify(selector)}).click()`);
    const match = (selector, phrase) => until(phrase, () => evaluate(
      `document.querySelector(${JSON.stringify(selector)})?.innerText.includes(${JSON.stringify(phrase)})`), 8000);

    await page.send('Emulation.setDeviceMetricsOverride', { width: 375, height: 844, deviceScaleFactor: 1, mobile: true });
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'reduce' }] });
    await page.send('Page.navigate', { url: 'http://127.0.0.1:' + server.address().port });

    await match('.evo-v2-card', 'Score breakdown');
    await match('.evo-ai-review-card', 'Layered Modular Monolith');
    await match('.evo-ai-review-card', 'Break OrderService Cycle');

    // Verify AI Review card sits right below Score v2 card inside .overview-layout and renders zero literal "null"
    const layoutCheck = await evaluate(`(() => {
      const cards = [...document.querySelectorAll('#panel-overview .overview-layout > section')];
      const text = document.querySelector('.evo-ai-review-card').innerText;
      return {
        v2Idx: cards.findIndex(c => c.classList.contains('evo-v2-card')),
        aiIdx: cards.findIndex(c => c.classList.contains('evo-ai-review-card')),
        hasNull: /\\bnull\\b/.test(text),
        overflow: document.documentElement.scrollWidth > document.documentElement.clientWidth + 1
      };
    })()`);
    assert.equal(layoutCheck.aiIdx, layoutCheck.v2Idx + 1, `Expected AI card immediately after Score v2: ${JSON.stringify(layoutCheck)}`);
    assert.equal(layoutCheck.hasNull, false, 'Literal "null" must not render in AI Review card');
    assert.equal(layoutCheck.overflow, false, '375px mobile viewport must have zero horizontal overflow');
    assert.equal(await evaluate("document.querySelectorAll('.evo-ai-review-card svg').length"), 0, 'Summarize UI must not render SVG icons');
    assert.equal(await evaluate("document.querySelector('.evo-ai-review-card .evo-ai-title').innerText"), 'Summarize');
    assert.equal(await evaluate("Boolean(document.querySelector('.evo-ai-subtitle'))"), false, 'Subtitle must not render');
    assert.equal(await evaluate("document.querySelector('.evo-ai-review-card').innerText.includes('ADVISORY_UNVERIFIED')"), false, 'ADVISORY_UNVERIFIED badge must not render in UI');
    assert.equal(await evaluate("document.querySelector('.evo-ai-review-card').innerText.includes('mock-arch-model')"), false, 'Model name must not render in UI');
    assert.equal(await evaluate("document.querySelector('.evo-ai-review-card').innerText.includes('Corroborated by Maven')"), false, 'Confidence rationale must not render in UI');
    assert.equal(await evaluate("document.querySelector('.evo-ai-review-card').innerText.includes('inferredLayers=Layered')"), false, 'Metric code evidenceRef must not render in UI');

    // Toggle to VI
    await evaluate("[...document.querySelectorAll('.evo-ai-lang-btn')].find(b => b.textContent === 'VI').click()");
    await match('.evo-ai-review-card', 'Summarize');
    await match('.evo-ai-review-card', 'Tách vòng lặp OrderService');
    assert.ok(reviewRequests.some(r => r.language === 'vi'), 'Switching to VI must trigger VI review request');

    // Regenerate
    await evaluate("[...document.querySelectorAll('.evo-ai-actions-bar button')].find(b => b.textContent.includes('Đánh giá lại')).click()");
    await until('forceRefresh request', () => reviewRequests.some(r => r.forceRefresh === true), 5000);

    // Desktop 1440px + Light Theme overflow check
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
    await click('#theme-toggle');
    const desktopOverflow = await evaluate('document.documentElement.scrollWidth > document.documentElement.clientWidth + 1');
    assert.equal(desktopOverflow, false, '1440px desktop light theme must have zero horizontal overflow');

    // Ask AI handoff -> navigates to Architecture Chat with seeded prompt
    await click('.evo-ai-ask-btn');
    await until('Chat tab opened', () => evaluate("window.EvoApp?.state.tab === 'architecture-chat'"), 5000);
    await until('Seeded prompt populated', () => evaluate(
      "Boolean(document.querySelector('#panel-architecture-chat textarea')?.value.includes('OrderService'))"), 5000);

    console.log('PASS AI Architecture Review Edge check (375px + 1440px, Dark/Light, SSE, VI/EN toggle, Regenerate, Ask AI handoff, zero null/overflow).');
  } finally {
    await page?.close();
    server.closeAllConnections();
    server.close();
  }
}

main(process.argv.slice(2)).catch(error => { console.error(error.stack); process.exitCode = 1; });
