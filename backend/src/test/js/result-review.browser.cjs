'use strict';

const assert = require('node:assert/strict');
const {createServer} = require('node:http');
const {mkdtemp, readFile} = require('node:fs/promises');
const {tmpdir} = require('node:os');
const path = require('node:path');
const {edge, until, key} = require('./m9-edge.cjs');

async function main([browser]) {
  assert.ok(browser, 'Usage: node result-review.browser.cjs <edge-exe>');
  const web = path.resolve(__dirname, '../../main/resources/web');
  const mime = {'.html': 'text/html', '.css': 'text/css', '.js': 'text/javascript', '.svg': 'image/svg+xml'};
  const sha = digit => 'sha256:' + digit.repeat(64);
  const repo = 'repo:' + sha('1');
  const scope = 'analysis:' + sha('2');
  const report = sha('3');
  const reason = 'SYNTAX_FAST_SEMANTIC_SKIPPED';
  const job = (number, partial = false) => {
    const date = new Date(number * 86400000).toISOString();
    const snapshot = 'snapshot:' + sha(String(number));
    return {
      id: 'run-' + number, setup: 'example', state: partial ? 'PARTIAL' : 'SUCCEEDED', stage: 'FINISHED',
      revision: 2, submittedAt: date, finishedAt: date, elapsedMillis: 100, events: [],
      result: {graph: sha(String(number)), snapshot, contexts: [snapshot, scope], gapCount: partial ? 52 : 0,
        completion: partial ? 'PARTIAL' : 'COMPLETE', reports: partial ? [report] : []}
    };
  };
  const jobs = [job(6, true), job(5), job(4)];
  const latest = jobs[0];
  const gapReads = [];
  let failReasons = true;
  const gap = {reasonCode: reason, subject: {kind: 'REPOSITORY', key: repo}};
  const server = createServer(async (req, res) => {
    const route = new URL(req.url, 'http://127.0.0.1').pathname;
    const respond = (data, status = 200) => {
      res.writeHead(status, {'Content-Type': 'application/json'});
      res.end(JSON.stringify({data}));
    };
    try {
      if (!route.startsWith('/api/')) {
        const asset = route === '/' ? '/index.html' : route;
        const file = path.join(web, asset.slice(1));
        res.setHeader('Content-Type', mime[path.extname(file)] || 'application/octet-stream');
        res.end(await readFile(file));
      } else if (route === '/api/v1') {
        respond({analysisJobsEnabled: true, analysisCoverageEnabled: true, architectureScoreV2Enabled: true,
          evolutionEnabled: true, analysisModes: ['FULL', 'FAST_ARCHITECTURE']});
      } else if (route.endsWith('/setups')) respond({items: [{id: 'example', repository: repo}]});
      else if (route.endsWith('/history')) respond({items: jobs});
      else if (route.endsWith('/coverage')) {
        if (failReasons) {
          failReasons = false;
          respond(null, 503);
        } else respond({totalGaps: 52, counted: 52, ledgerTotal: 52, topReasons: [{reason, count: 1}]});
      } else if (route.endsWith('/analysis/jobs/run-6/gaps')) {
        let raw = '';
        for await (const chunk of req) raw += chunk;
        const page = JSON.parse(raw);
        gapReads.push(page);
        respond(page.cursor
          ? {items: [gap, {...gap, reasonCode: 'MISSING_POM'}], total: 52}
          : {items: Array.from({length: 50}, () => gap), total: 52, continuation: 'next-page'});
      } else if (route.endsWith('/queries/provenance')) {
        respond({items: [{family: 'analysis.manifest', metadata: {modulePath: 'core', sourceSet: 'MAIN'}}]});
      } else if (route.endsWith('/reports/' + report + '/findings')) {
        respond({items: [{identity: 'recorded-finding', result: {
          rule: {name: 'Dependency cycle', severity: 'ERROR'}, classification: 'MUST'
        }}], exactTotal: 1, status: 'COMPLETE'});
      } else if (route.endsWith('/reports/' + report)) {
        respond({identity: report, context: scope, status: 'PARTIAL', findingCount: 1, ruleCount: 1, hasAssessment: true});
      } else if (route.endsWith('/reports/' + report + '/assessment')) {
        respond({score: 79, status: 'PARTIAL', dimensions: []});
      } else if (route.endsWith('/architecture-score')) {
        respond({score: 81, status: 'COMPLETE', scopeMode: 'WHOLE_REPOSITORY', dimensions: [
          {id: 'coupling', displayName: 'Coupling', status: 'COMPLETE', score: 81}
        ]});
      } else if (route === '/api/v1/graphs/' + latest.result.graph) {
        respond({snapshot: latest.result.snapshot, contexts: latest.result.contexts.map(identity => ({identity})), reports: [report]});
      } else respond(null, 404);
    } catch (_) {
      if (!res.headersSent) respond(null, 404);
      else res.end();
    }
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));

  let page;
  try {
    page = await edge(browser, await mkdtemp(path.join(tmpdir(), 'evo-result-review-')));
    const evaluate = expression => page.evaluate(expression);
    const click = selector => evaluate(`document.querySelector(${JSON.stringify(selector)}).click()`);
    const match = (selector, phrase) => until(phrase, () => evaluate(
      `document.querySelector(${JSON.stringify(selector)})?.innerText.includes(${JSON.stringify(phrase)})`), 5000);
    await page.send('Emulation.setDeviceMetricsOverride', {width: 375, height: 844, deviceScaleFactor: 1, mobile: true});
    await page.send('Emulation.setEmulatedMedia', {features: [{name: 'prefers-reduced-motion', value: 'reduce'}]});
    await page.send('Page.navigate', {url: 'http://127.0.0.1:' + server.address().port});
    await match('.workbench-next', '1 finding to review');
    await match('.workbench-next', 'Found in another scope.');
    assert.doesNotMatch(await evaluate("document.querySelector('.workbench-next').innerText"), /Analysis is incomplete|Some checks are incomplete|Analysis limits|See what was missed/i);
    assert.equal(await evaluate("document.querySelector('#view-coverage').hidden"), true);
    await match('.evo-v2-card', 'Score breakdown');
    assert.equal(await evaluate("document.querySelector('.evo-v2-card details').open"), false);
    assert.equal(await evaluate("document.querySelectorAll('.workbench-next .primary').length"), 1);
    assert.deepEqual(gapReads, []);

    await evaluate("document.querySelector('.workbench-next .primary').focus()");
    await key(page, 'Enter', 13, '\r');
    await match('#panel-policy', 'Dependency cycle');
    assert.equal(await evaluate("document.querySelector('#context').value"), scope);
    assert.equal(await evaluate("document.activeElement.id"), 'panel-policy');
    assert.equal(await evaluate("document.querySelectorAll('.rs-finding-item-wrap button').length"), 1);
    assert.equal(await evaluate("document.querySelector('.repair-workspace').open"), false);
    await click('[data-finding-id]');
    await match('#inspector', 'Propose a code change');
    await evaluate("[...document.querySelectorAll('#inspector-body button')].find(button => button.textContent === 'Propose a code change').click()");
    await match('.repair-workspace', 'Diagnose');
    assert.equal(await evaluate("document.querySelector('.repair-workspace').open"), true);

    await evaluate("[...document.querySelectorAll('#panel-policy button')].find(button => button.textContent === 'Configure rules').click()");
    await match('#panel-rules', 'Architecture rules');
    assert.ok(await evaluate("document.querySelector('#snapshot-policy-editor').open"));
    assert.equal(await evaluate("document.activeElement.tagName"), 'TEXTAREA');

    await page.send('Emulation.setDeviceMetricsOverride', {width: 1440, height: 900, deviceScaleFactor: 1, mobile: false});
    await click('#theme-toggle');
    assert.ok(await evaluate('document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1'));
    await evaluate("document.querySelectorAll('#history .history-row')[1].click()");
    await click('#tab-overview');
    await match('.workbench-next', 'Architecture analysis ready');
    assert.equal(await evaluate("document.querySelector('#view-coverage').hidden"), true);
    await click('#run-options summary');
    await click('#job-compare-prev');
    const selection = JSON.parse(await evaluate("JSON.stringify(Object.fromEntries(new URLSearchParams(location.hash.split('?')[1])))"));
    assert.equal(selection.left, jobs[2].result.graph);
    assert.equal(selection.right, jobs[1].result.graph);
    console.log('PASS result review in Edge at 375px and 1440px, both themes: scoped finding, repair disclosure, limit retry and paging, and earlier-run comparison.');
  } catch (error) {
    if (page) {
      const view = await page.evaluate(`({
        run: window.EvoApp?.state.job?.id,
        tab: window.EvoApp?.state.tab,
        notice: document.querySelector('#notice')?.textContent,
        overview: document.querySelector('#panel-overview')?.innerText
      })`).catch(() => null);
      if (view) console.error(view);
    }
    throw error;
  } finally {
    await page?.close();
    server.closeAllConnections();
    server.close();
  }
}

main(process.argv.slice(2)).catch(error => { console.error(error.stack); process.exitCode = 1; });
