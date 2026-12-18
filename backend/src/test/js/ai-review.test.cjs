'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const aiReview = require('../../main/resources/web/ai-review.js');

test('defaultLanguage honors explicit preference and falls back to navigator language', () => {
  assert.equal(aiReview.defaultLanguage('en-US', 'vi'), 'vi');
  assert.equal(aiReview.defaultLanguage('vi-VN', 'en'), 'en');
  assert.equal(aiReview.defaultLanguage('vi-VN', ''), 'vi');
  assert.equal(aiReview.defaultLanguage('en-GB', ''), 'en');
  assert.equal(aiReview.defaultLanguage('', ''), 'en');
});

test('statusMeta, confidenceTone, severityTone, and cacheKey return expected tokens', () => {
  assert.deepEqual(aiReview.statusMeta('LLM_REVIEW', 'en'), { kind: 'llm', badge: 'AI', tone: 'ai' });
  assert.deepEqual(aiReview.statusMeta('LOCAL_EVIDENCE_ONLY', 'vi'), { kind: 'local', badge: 'Tổng hợp cục bộ', tone: 'muted' });
  assert.deepEqual(aiReview.statusMeta('LLM_FALLBACK_LOCAL', 'en'), { kind: 'fallback', badge: 'Local', tone: 'warn' });
  assert.deepEqual(aiReview.statusMeta('PRELIMINARY_PENDING', 'vi'), { kind: 'pending', badge: 'Đang chờ', tone: 'muted' });

  assert.equal(aiReview.confidenceTone('HIGH'), 'good');
  assert.equal(aiReview.confidenceTone('MODERATE'), 'warn');
  assert.equal(aiReview.confidenceTone('LOW'), 'muted');

  assert.equal(aiReview.severityTone('CRITICAL'), 'danger');
  assert.equal(aiReview.severityTone('HIGH'), 'danger');
  assert.equal(aiReview.severityTone('MEDIUM'), 'warn');
  assert.equal(aiReview.severityTone('LOW'), 'muted');

  assert.equal(
    aiReview.cacheKey('sha256:aaa', 'snapshot:bbb', 'vi'),
    aiReview.cacheKey('sha256:aaa', 'snapshot:bbb', 'vi')
  );
  assert.notEqual(
    aiReview.cacheKey('sha256:aaa', 'snapshot:bbb', 'vi'),
    aiReview.cacheKey('sha256:aaa', 'snapshot:bbb', 'en')
  );
});

test('normalizeReviewPayload safely normalizes partial or malformed payloads without crashing', () => {
  const empty = aiReview.normalizeReviewPayload(null);
  assert.equal(empty.schema, 'architecture.ai-review:v1');
  assert.equal(empty.trustTier, 'ADVISORY_UNVERIFIED');
  assert.equal(empty.canonicalLeakage, 0);
  assert.equal(empty.review.classification.primaryStyle, 'Modular Architecture');
  assert.deepEqual(empty.review.strengths, []);
  assert.deepEqual(empty.review.keyRisks, []);
  assert.deepEqual(empty.review.prioritizedActions, []);

  const full = aiReview.normalizeReviewPayload({
    status: 'LLM_REVIEW',
    language: 'vi',
    cached: true,
    evidenceDigest: 'sha256:abc',
    evidenceHighlights: { analyzedFiles: 42, serviceCount: 3, tangleCount: 1, communityModularity: 0.52 },
    review: {
      architectureClassification: {
        primaryStyle: 'Microservices · Clean Architecture',
        deploymentTopology: 'Microservices',
        codeOrganization: 'Clean Architecture',
        integrationStyle: 'REST + Kafka',
        secondaryPatterns: ['API Gateway'],
        confidence: 'HIGH',
        confidenceRationale: 'Corroborated across services and layers.',
        classificationEvidence: ['3 services detected']
      },
      executiveSummary: 'Summary text',
      scoreInterpretation: 'Score explanation',
      strengths: [{ title: 'Cohesion', detail: 'High', evidenceRef: 'dim=0.8' }],
      keyRisks: [{ severity: 'HIGH', title: 'Cycle', impact: 'Lockstep deploy', evidenceRef: 'A <-> B' }],
      prioritizedActions: [{ priority: 'P1', title: 'Break cycle', rationale: 'Decouple', target: 'A -> B', effort: 'MEDIUM' }],
      techStackSummary: ['Java', 'Spring Boot'],
      caveats: ['Bounded sample']
    }
  });
  assert.equal(full.language, 'vi');
  assert.equal(full.cached, true);
  assert.equal(full.review.classification.primaryStyle, 'Microservices · Clean Architecture');
  assert.equal(full.review.strengths.length, 1);
  assert.equal(full.review.keyRisks.length, 1);
  assert.equal(full.review.prioritizedActions.length, 1);

  const followUp = aiReview.buildChatFollowUpPrompt(full, 'vi');
  assert.match(followUp, /Microservices/);
  const actionPrompt = aiReview.buildActionChatPrompt(full.review.prioritizedActions[0], 'en');
  assert.match(actionPrompt, /P1.*Break cycle.*A -> B/);
});

test('summarizeStreamProgress strips think traces and tracks phased JSON fields', () => {
  const thinkingOnly = aiReview.summarizeStreamProgress('<think>evaluating dependencies', 'vi');
  assert.match(thinkingOnly.stageLabel, /suy luận/i);
  assert.equal(thinkingOnly.detectedStyle, '');

  const withStyle = aiReview.summarizeStreamProgress(
    '<think>done</think>\n{"architectureClassification":{"primaryStyle":"Modular \\"Hex\\" Monolith"},"executiveSummary":"ok"}',
    'en'
  );
  assert.equal(withStyle.detectedStyle, 'Modular "Hex" Monolith');
  assert.match(withStyle.stageLabel, /executive overview/i);

  const actionsPhase = aiReview.summarizeStreamProgress('{"prioritizedActions":[{"priority":"P1"}]}', 'vi');
  assert.match(actionsPhase.stageLabel, /đề xuất cải thiện/i);
});

test('mount never renders literal null text when optional fields are omitted', async () => {
  function createFakeElement(tag) {
    const el = {
      tagName: String(tag).toUpperCase(),
      className: '',
      children: [],
      attributes: new Map(),
      dataset: {},
      style: {},
      listeners: new Map(),
      hidden: false,
      disabled: false,
      _text: null,
      get firstChild() { return el.children[0] || null; },
      get childElementCount() { return el.children.length; },
      get textContent() {
        const self = el._text != null ? el._text : '';
        return self + el.children.map(c => (typeof c === 'string' ? c : c.textContent)).join('');
      },
      set textContent(v) {
        el.children = [];
        el._text = v == null ? '' : String(v);
      },
      setAttribute(k, v) { el.attributes.set(k, String(v)); },
      addEventListener(type, fn) { el.listeners.set(type, fn); },
      append(...nodes) {
        for (const n of nodes) {
          el.children.push(n === null ? 'null' : n);
        }
      },
      replaceChildren(...nodes) {
        el.children = [];
        el._text = null;
        el.append(...nodes);
      }
    };
    return el;
  }

  const prevDoc = global.document;
  global.document = {
    createElement: tag => createFakeElement(tag),
    createElementNS: (_ns, tag) => createFakeElement(tag),
    createTextNode: txt => (txt === null ? 'null' : String(txt))
  };
  try {
    const host = createFakeElement('section');
    aiReview.mount(host, {
      graph: 'sha256:' + 'a'.repeat(64),
      context: 'ctx',
      api: async () => ({
        status: 'LLM_REVIEW',
        language: 'en',
        review: {
          architectureClassification: {
            primaryStyle: 'Modular Monolith',
            deploymentTopology: 'Modular Monolith',
            codeOrganization: 'Layered Architecture',
            integrationStyle: 'In-Process Calls',
            confidence: 'HIGH',
            confidenceRationale: 'Should stay hidden in pure editorial UI'
          },
          executiveSummary: 'Clean monolith.',
          scoreInterpretation: 'Should stay hidden too',
          strengths: [{ title: 'Clear packages', detail: '', evidenceRef: 'arch.coupling=100.0' }],
          keyRisks: [{ severity: 'LOW', title: 'Watch growth', impact: '', evidenceRef: 'arch.framework=40.0' }],
          prioritizedActions: [{ priority: 'P2', title: 'Add CI gate', rationale: '', target: '', effort: 'LOW' }]
        }
      }),
      cache: new Map(),
      streamEnabled: false,
      chatEnabled: false,
      viewerReadOnly: false,
      debounceMs: 0
    });
    await new Promise(resolve => setTimeout(resolve, 15));
    const rendered = host.textContent;
    assert.ok(rendered.includes('Summarize'));
    assert.ok(rendered.includes('Modular Monolith'));
    assert.equal(rendered.includes('null'), false, `Unexpected literal "null" in rendered output: ${rendered}`);
    assert.equal(rendered.includes('arch.coupling'), false, 'Raw metric codes must not render');
    assert.equal(rendered.includes('Should stay hidden'), false, 'Confidence rationale / score alignment must not render');

    const fallbackHost = createFakeElement('section');
    aiReview.mount(fallbackHost, {
      graph: 'sha256:' + 'b'.repeat(64),
      context: 'ctx',
      api: async () => ({ status: 'LOCAL_EVIDENCE_ONLY', language: 'vi', review: { outputFormat: 'LLM_UNAVAILABLE' } }),
      cache: new Map(),
      streamEnabled: false,
      chatEnabled: false,
      viewerReadOnly: false,
      debounceMs: 0
    });
    await new Promise(resolve => setTimeout(resolve, 15));
    assert.ok(fallbackHost.textContent.includes('AI summary is unavailable right now'));
  } finally {
    global.document = prevDoc;
  }
});
