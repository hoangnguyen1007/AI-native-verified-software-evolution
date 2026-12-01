'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

function createMockEnvironment(initialLocalStorage = {}, initialSessionStorage = {}) {
  const localMap = new Map(Object.entries(initialLocalStorage));
  const sessionMap = new Map(Object.entries(initialSessionStorage));

  const createStorage = map => ({
    get length() { return map.size; },
    key(index) { return [...map.keys()][index] ?? null; },
    getItem(k) { return map.has(k) ? map.get(k) : null; },
    setItem(k, v) { map.set(String(k), String(v)); },
    removeItem(k) { map.delete(k); }
  });

  function makeClassList(el) {
    const tokens = new Set();
    return {
      add(...items) {
        for (const item of items) {
          for (const part of String(item).split(/\s+/).filter(Boolean)) tokens.add(part);
        }
        el._className = [...tokens].join(' ');
      },
      remove(...items) {
        for (const item of items) tokens.delete(item);
        el._className = [...tokens].join(' ');
      },
      contains(item) { return tokens.has(item); },
      _reset(raw) {
        tokens.clear();
        for (const part of String(raw || '').split(/\s+/).filter(Boolean)) tokens.add(part);
        el._className = [...tokens].join(' ');
      }
    };
  }

  function createNode(tagName) {
    const listeners = new Map();
    const children = [];
    const attrs = new Map();
    const el = {
      tagName: String(tagName).toUpperCase(),
      children,
      dataset: {},
      style: {},
      hidden: false,
      disabled: false,
      readOnly: false,
      checked: false,
      required: false,
      value: '',
      _className: '',
      _textContent: '',
      options: children,
      get className() { return this._className; },
      set className(val) { this.classList._reset(val); },
      get childElementCount() { return this.children.length; },
      get isConnected() { return true; },
      setAttribute(name, val) { attrs.set(name, String(val)); },
      getAttribute(name) { return attrs.has(name) ? attrs.get(name) : null; },
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      async dispatchEvent(event) {
        for (const fn of listeners.get(event.type) || []) {
          await fn(event);
        }
      },
      append(...nodes) {
        for (const n of nodes) {
          if (n && typeof n === 'object') {
            n.parentNode = this;
            this.children.push(n);
          } else if (n != null) {
            this.children.push({ tagName: '#TEXT', textContent: String(n), children: [], parentNode: this });
          }
        }
      },
      replaceChildren(...nodes) {
        this.children.length = 0;
        this.append(...nodes);
      },
      remove() {
        if (this.parentNode && Array.isArray(this.parentNode.children)) {
          const idx = this.parentNode.children.indexOf(this);
          if (idx >= 0) this.parentNode.children.splice(idx, 1);
        }
      },
      focus() {},
      requestSubmit() {
        return this.dispatchEvent({ type: 'submit', preventDefault() {} });
      },
      querySelector(selector) {
        return this.querySelectorAll(selector)[0] || null;
      },
      querySelectorAll(selector) {
        const out = [];
        const walk = node => {
          for (const child of node.children || []) {
            if (matchesSelector(child, selector)) out.push(child);
            walk(child);
          }
        };
        walk(this);
        return out;
      },
      get textContent() {
        if (!this.children.length) return this._textContent;
        return this._textContent + this.children.map(c => c.textContent || '').join('');
      },
      set textContent(val) {
        this.children.length = 0;
        this._textContent = val == null ? '' : String(val);
      }
    };
    el.classList = makeClassList(el);
    return el;
  }

  function matchesSelector(el, selector) {
    if (!el || el.tagName === '#TEXT') return false;
    if (selector.startsWith('.')) {
      const cls = selector.slice(1);
      return el.classList?.contains(cls);
    }
    if (selector === 'button[type=submit]') {
      return el.tagName === 'BUTTON' && el.type === 'submit';
    }
    return el.tagName.toLowerCase() === selector.toLowerCase();
  }

  const document = {
    activeElement: null,
    createElement: tag => createNode(tag),
    createElementNS: (_ns, tag) => createNode(tag),
    createTextNode: text => ({ tagName: '#TEXT', textContent: String(text), children: [] })
  };

  let seq = 0;
  const windowObj = {
    document,
    localStorage: createStorage(localMap),
    sessionStorage: createStorage(sessionMap),
    EvoModel: {
      parseCitations: raw => [{ type: 'text', value: raw }],
      formatRelativeTime: () => 'just now'
    }
  };
  windowObj.window = windowObj;

  const sandbox = {
    window: windowObj,
    document,
    localStorage: windowObj.localStorage,
    sessionStorage: windowObj.sessionStorage,
    TextEncoder,
    TextDecoder,
    AbortController,
    AbortSignal,
    URL,
    Blob,
    crypto: { randomUUID: () => '00000000-0000-4000-8000-' + String(++seq).padStart(12, '0') },
    requestAnimationFrame: cb => setTimeout(cb, 0),
    setTimeout,
    clearTimeout,
    console
  };

  const source = fs.readFileSync(
    path.resolve(__dirname, '../../main/resources/web/architecture-chat.js'),
    'utf8'
  );
  vm.runInNewContext(source, sandbox, { filename: 'architecture-chat.js' });
  return { chat: windowObj.EvoArchitectureChat, localMap, sessionMap };
}

test('hydrateServerTurns skips legacy Evidence retrieved placeholders and preserves real answers', () => {
  const { chat } = createMockEnvironment();
  const turns = chat.hydrateServerTurns([
    { role: 'user', content: 'Old question' },
    { role: 'assistant', content: 'Evidence retrieved (9 items).' },
    { role: 'user', content: 'New question' },
    { role: 'assistant', content: '## Snapshot Overview\nModules look clean.', status: 'EVIDENCE_ONLY' }
  ]);
  assert.equal(turns.length, 1);
  assert.equal(turns[0].question, 'New question');
  assert.match(turns[0].result.answer, /Snapshot Overview/);
});

test('loadSession strips stale empty cached turns and clears orphaned conversationId', () => {
  const scopeKey = encodeURIComponent(JSON.stringify(['local', 'snapshot:s1', 'snapshot:s1', undefined]));
  const prefix = 'evo.chat.v1.' + scopeKey + '.';
  const sessionId = 'saved-1';
  const { chat } = createMockEnvironment(
    {
      [prefix + sessionId]: JSON.stringify({
        turns: [{
          question: 'Old question',
          result: {
            status: 'EVIDENCE_ONLY',
            answer: null,
            resolvedCitations: [{ id: 'E1', path: 'src/Sample.java' }],
            limitations: ['Analysis status is PARTIAL. Missing relationships can change conclusions.']
          }
        }],
        mode: 'EXPLORE',
        focus: '',
        draft: '',
        conversationId: 'conv_stale'
      })
    },
    { [prefix + 'active']: sessionId }
  );

  const ac = new AbortController();
  const root = chat.mount({
    graph: 'sha256:' + 'a'.repeat(64),
    snapshot: 'snapshot:s1',
    context: 'snapshot:s1',
    signal: ac.signal,
    send: async () => ({})
  });

  assert.equal(root.querySelectorAll('.architecture-chat-message').length, 0);
  assert.ok(root.querySelector('.architecture-chat-welcome'));
  assert.equal(root.textContent.includes('No architectural details could be matched'), false);
  ac.abort();
});

test('chat submit surfaces actual API errors instead of falsely reporting Stopped waiting', async () => {
  const { chat } = createMockEnvironment();
  const ac = new AbortController();
  const root = chat.mount({
    graph: 'sha256:' + 'a'.repeat(64),
    snapshot: 'snapshot:s1',
    context: 'snapshot:s1',
    signal: ac.signal,
    send: async () => {
      throw new Error('Server error (502): upstream gateway failure');
    }
  });

  const textarea = root.querySelector('textarea');
  const form = root.querySelector('form');
  const status = root.querySelector('.architecture-chat-status');
  textarea.value = 'Summarize module boundaries';
  await form.dispatchEvent({ type: 'submit', preventDefault() {} });

  assert.equal(status.textContent, 'Server error (502): upstream gateway failure');
  assert.equal(textarea.readOnly, false);
  ac.abort();
});

test('chat submit reports Stopped waiting only when user clicks Stop, and recovers from CONVERSATION_NOT_FOUND', async () => {
  const graph = 'sha256:' + 'b'.repeat(64);
  const scopeKey = encodeURIComponent(JSON.stringify(['local', 'snapshot:s2', 'snapshot:s2', undefined]));
  const prefix = 'evo.chat.v1.' + scopeKey + '.';
  const sessionId = 'saved-2';
  const { chat } = createMockEnvironment(
    {
      [prefix + sessionId]: JSON.stringify({
        turns: [{
          question: 'Previous real question',
          result: { status: 'EVIDENCE_ONLY', answer: '## Real prior answer', citations: [], limitations: [] }
        }],
        mode: 'EXPLORE',
        focus: '',
        draft: '',
        conversationId: 'conv_missing_on_server'
      })
    },
    { [prefix + 'active']: sessionId }
  );

  const ac = new AbortController();
  let phase = 'abort-test';
  let repairDraft;
  const root = chat.mount({
    graph,
    snapshot: 'snapshot:s2',
    context: 'snapshot:s2',
    signal: ac.signal,
    openRepairDraft: question => { repairDraft = question; },
    api: async (route, _body, _sig, method) => {
      if (method === 'GET' && route.endsWith('/conversations')) return { conversations: [] };
      if (method === 'POST' && route.endsWith('/conversations')) return { conversation: { conversationId: 'conv_fresh' } };
      return {};
    },
    send: async (query, signal) => {
      if (phase === 'abort-test') {
        return new Promise((_resolve, reject) => {
          signal.addEventListener('abort', () => reject(new Error('Aborted')), { once: true });
        });
      }
      if (query.conversationId === 'conv_missing_on_server') {
        throw Object.assign(new Error('Conversation not found'), { code: 'CONVERSATION_NOT_FOUND', status: 404 });
      }
      return {
        status: 'EVIDENCE_ONLY',
        pin: { graph, snapshot: 'snapshot:s2', context: 'snapshot:s2', finding: null },
        conversationId: query.conversationId,
        answer: '## Recovered Answer\nSuccessfully re-created conversation.',
        citations: ['E1'],
        evidence: [{ id: 'E1', kind: 'SUMMARY', data: { path: 'src/Sample.java', startLine: 10 } }],
        resolvedCitations: [{ id: 'E1', path: 'src/Sample.java', startLine: 10 }],
        agentTrace: [{ step: 1, tool: 'search_symbols', summary: 'found Sample', durationMs: 12 }],
        limitations: [
          'Analysis status is PARTIAL. Missing relationships can change conclusions.',
          'This model suggestion has no validated grounding for the full answer.'
        ]
      };
    }
  });

  const textarea = root.querySelector('textarea');
  const form = root.querySelector('form');
  const status = root.querySelector('.architecture-chat-status');
  const stopBtn = root.querySelectorAll('button').find(b => b.textContent === 'Stop');

  textarea.value = 'Cancel me';
  const pendingSubmit = form.dispatchEvent({ type: 'submit', preventDefault() {} });
  await new Promise(resolve => setTimeout(resolve, 10));
  await stopBtn.dispatchEvent({ type: 'click' });
  await pendingSubmit;
  assert.equal(status.textContent, 'Stopped waiting. The question is ready to retry.');

  phase = 'recover-test';
  textarea.value = 'Retry with recovered conversation';
  await form.dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(status.textContent, 'Reply received.');
  assert.ok(root.textContent.includes('Recovered Answer'));
  for (const forbidden of [
    'Analysis status is PARTIAL',
    'This model suggestion has no validated grounding',
    'Unverified model suggestion',
    'Independent review',
    'Share source with model',
    'Reviewer code tools',
    'Focus symbol',
    'Investigation steps'
  ]) {
    assert.equal(root.textContent.includes(forbidden), false, 'Unexpected debug text: ' + forbidden);
  }
  assert.equal(repairDraft, undefined);
  const draftButton = root.querySelectorAll('button').find(b => b.textContent === 'Draft a code change');
  await draftButton.dispatchEvent({ type: 'click' });
  assert.equal(repairDraft, 'Retry with recovered conversation');
  ac.abort();
});
