/* Evo Summarize · Pure AI Architecture Classification & Executive Review
 * Pure DOM creation (textContent only, zero innerHTML with untrusted/LLM data).
 * Dual browser + Node CommonJS export for fast unit testing.
 */
(() => {
  'use strict';

  const LANG_STORAGE_KEY = 'evo.aiReview.lang';

  const LABELS = {
    en: {
      title: 'Summarize',
      detectedStyle: 'Architecture Style',
      topologyAxis: 'Deployment Topology',
      orgAxis: 'Code Organization',
      integrationAxis: 'Integration & Data',
      strengths: 'Strengths',
      risks: 'Risks & Trade-offs',
      actions: 'Priority Actions',
      askAi: 'Ask AI',
      discussInChat: 'Discuss in Chat',
      regenerate: 'Regenerate',
      cancel: 'Cancel',
      retryAi: 'Retry',
      approveRemote: 'Allow AI Summary',
      localBadge: 'Local summary',
      fallbackBadge: 'Local',
      pendingBadge: 'Pending',
      liveBadge: 'AI',
      confidencePrefix: 'Confidence · ',
      consentNoticeTitle: 'Approval required',
      consentNoticeBody: 'Approve sending this snapshot’s bounded structural summary (no secrets) to the configured AI provider.',
      pendingBody: 'Waiting for deep semantic analysis to finish before summarizing.',
      unavailableTitle: 'AI summary is unavailable right now',
      unavailableBody: 'Unable to reach the configured LLM provider. Check that the AI service is running, then retry.',
      viewerUnavailableBody: 'Read-only Viewer mode cannot invoke live AI generation.',
      loadingFallback: 'Summarizing architecture…',
      targetLabel: 'Target',
      noItems: 'No items reported.'
    },
    vi: {
      title: 'Summarize',
      detectedStyle: 'Kiến trúc Hệ thống',
      topologyAxis: 'Triển khai & Phân tách',
      orgAxis: 'Tổ chức Mã nguồn',
      integrationAxis: 'Tích hợp & Dữ liệu',
      strengths: 'Điểm mạnh nổi bật',
      risks: 'Rủi ro & Điểm cần lưu ý',
      actions: 'Đề xuất cải thiện ưu tiên',
      askAi: 'Hỏi AI',
      discussInChat: 'Thảo luận với AI',
      regenerate: 'Đánh giá lại',
      cancel: 'Hủy',
      retryAi: 'Thử lại',
      approveRemote: 'Cho phép tóm tắt AI',
      localBadge: 'Tổng hợp cục bộ',
      fallbackBadge: 'Cục bộ',
      pendingBadge: 'Đang chờ',
      liveBadge: 'AI',
      confidencePrefix: 'Độ tin cậy · ',
      consentNoticeTitle: 'Cần xác nhận gửi ngữ cảnh',
      consentNoticeBody: 'Cho phép gửi bản tóm tắt cấu trúc (đã lọc bí mật) của snapshot hiện tại tới AI.',
      pendingBody: 'Đang chờ phân tích ngữ nghĩa sâu hoàn tất để tóm tắt.',
      unavailableTitle: 'Chưa thể tạo bản tóm tắt AI',
      unavailableBody: 'Không nhận được phản hồi hợp lệ từ nhà cung cấp AI. Kiểm tra kết nối LLM rồi bấm Thử lại.',
      viewerUnavailableBody: 'Quyền Viewer chỉ đọc không kích hoạt gọi AI trực tiếp.',
      loadingFallback: 'Đang tóm tắt kiến trúc…',
      targetLabel: 'Phạm vi',
      noItems: 'Chưa có ghi nhận.'
    }
  };

  function defaultLanguage(navLang, saved) {
    if (saved === 'vi' || saved === 'en') return saved;
    const raw = String(navLang || '').toLowerCase();
    return raw.startsWith('vi') ? 'vi' : 'en';
  }

  function resolveStoredLanguage() {
    let saved = '';
    try { saved = localStorage.getItem(LANG_STORAGE_KEY) || ''; } catch (_) {}
    const navLang = typeof navigator !== 'undefined' ? (navigator.language || '') : '';
    return defaultLanguage(navLang, saved);
  }

  function saveLanguage(lang) {
    try { localStorage.setItem(LANG_STORAGE_KEY, lang); } catch (_) {}
  }

  function cacheKey(graph, context, language) {
    return JSON.stringify([graph || '', context || '', language === 'vi' ? 'vi' : 'en']);
  }

  function confidenceTone(confidence) {
    const c = String(confidence || '').toUpperCase();
    if (c === 'HIGH') return 'good';
    if (c === 'LOW') return 'muted';
    return 'warn';
  }

  function severityTone(severity) {
    const s = String(severity || '').toUpperCase();
    if (s === 'CRITICAL' || s === 'HIGH') return 'danger';
    if (s === 'LOW') return 'muted';
    return 'warn';
  }

  function statusMeta(status, lang = 'en') {
    const L = LABELS[lang === 'vi' ? 'vi' : 'en'];
    switch (String(status || '').toUpperCase()) {
      case 'LLM_REVIEW':
        return { kind: 'llm', badge: L.liveBadge, tone: 'ai' };
      case 'LLM_FALLBACK_LOCAL':
        return { kind: 'fallback', badge: L.fallbackBadge, tone: 'warn' };
      case 'PRELIMINARY_PENDING':
        return { kind: 'pending', badge: L.pendingBadge, tone: 'muted' };
      default:
        return { kind: 'local', badge: L.localBadge, tone: 'muted' };
    }
  }

  function normalizeReviewPayload(raw) {
    const data = raw && typeof raw === 'object' ? raw : {};
    const rev = data.review && typeof data.review === 'object' ? data.review : {};
    const cls = rev.architectureClassification && typeof rev.architectureClassification === 'object'
      ? rev.architectureClassification
      : {};

    return {
      schema: String(data.schema || 'architecture.ai-review:v1'),
      trustTier: String(data.trustTier || 'ADVISORY_UNVERIFIED'),
      canonicalLeakage: Number(data.canonicalLeakage ?? 0),
      status: String(data.status || 'LOCAL_EVIDENCE_ONLY'),
      language: data.language === 'vi' ? 'vi' : 'en',
      cached: Boolean(data.cached),
      fallbackReason: data.fallbackReason ? String(data.fallbackReason) : '',
      review: {
        classification: {
          primaryStyle: String(cls.primaryStyle || 'Modular Architecture'),
          deploymentTopology: String(cls.deploymentTopology || 'Unknown'),
          codeOrganization: String(cls.codeOrganization || 'Modular Architecture'),
          integrationStyle: String(cls.integrationStyle || 'In-Process Calls'),
          secondaryPatterns: Array.isArray(cls.secondaryPatterns) ? cls.secondaryPatterns.map(String).filter(Boolean) : [],
          confidence: String(cls.confidence || 'MODERATE'),
          classificationEvidence: Array.isArray(cls.classificationEvidence) ? cls.classificationEvidence.map(String).filter(Boolean) : []
        },
        executiveSummary: String(rev.executiveSummary || ''),
        strengths: Array.isArray(rev.strengths) ? rev.strengths : [],
        keyRisks: Array.isArray(rev.keyRisks) ? rev.keyRisks : [],
        prioritizedActions: Array.isArray(rev.prioritizedActions) ? rev.prioritizedActions : [],
        techStackSummary: Array.isArray(rev.techStackSummary) ? rev.techStackSummary.map(String).filter(Boolean) : [],
        outputFormat: String(rev.outputFormat || 'STRUCTURED_JSON')
      }
    };
  }

  function buildChatFollowUpPrompt(normalized, lang = 'en') {
    const cls = normalized.review.classification;
    if (lang === 'vi') {
      return `Dựa trên nhận xét kiến trúc (${cls.primaryStyle} — ${cls.deploymentTopology} / ${cls.codeOrganization}), hãy phân tích sâu hơn về các điểm nghẽn chính và lộ trình tái cấu trúc an toàn nhất cho hệ thống này.`;
    }
    return `Following up on the ${cls.primaryStyle} (${cls.deploymentTopology} / ${cls.codeOrganization}) architecture summary, explain the main structural bottlenecks and the safest refactoring sequence for this codebase.`;
  }

  function buildActionChatPrompt(action, lang = 'en') {
    const target = action?.target ? ` (${action.target})` : '';
    if (lang === 'vi') {
      return `Hãy lập kế hoạch chi tiết và cách kiểm chứng cho đề xuất ưu tiên ${action?.priority || 'P1'}: "${action?.title || ''}"${target}. Lý do: ${action?.rationale || ''}`;
    }
    return `Provide a step-by-step implementation and verification plan for ${action?.priority || 'P1'} action: "${action?.title || ''}"${target}. Context: ${action?.rationale || ''}`;
  }

  const make = (tag, cls, text) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text != null) node.textContent = String(text);
    return node;
  };

  const appendNodes = (parent, ...nodes) => {
    for (const node of nodes) {
      if (node != null && node !== false) parent.append(node);
    }
    return parent;
  };

  function stripThinkingTrace(rawText) {
    const text = String(rawText || '');
    const stripped = text.replace(/<think>[\s\S]*?<\/think>/gi, '');
    return stripped.replace(/<think>[\s\S]*$/i, '');
  }

  function summarizeStreamProgress(rawText, lang = 'en') {
    const vi = lang === 'vi';
    const raw = String(rawText || '');
    const visible = stripThinkingTrace(raw);
    let detectedStyle = '';
    const styleMatch = /"primaryStyle"\s*:\s*"((?:[^"\\]|\\.)+)"/.exec(visible);
    if (styleMatch) {
      try {
        detectedStyle = String(JSON.parse('"' + styleMatch[1] + '"')).trim();
      } catch (_) {}
    }

    let stageLabel;
    if (!visible.trim() && raw.trim()) {
      stageLabel = vi ? 'AI đang suy luận cấu trúc kiến trúc…' : 'AI is reasoning about architectural evidence…';
    } else if (/"prioritizedActions"\s*:/.test(visible)) {
      stageLabel = vi ? 'Đang hoàn thiện đề xuất cải thiện…' : 'Drafting priority actions…';
    } else if (/"keyRisks"\s*:/.test(visible)) {
      stageLabel = vi ? 'Đang tổng hợp rủi ro kiến trúc…' : 'Evaluating architectural risks…';
    } else if (/"strengths"\s*:/.test(visible)) {
      stageLabel = vi ? 'Đang đúc kết điểm mạnh hệ thống…' : 'Synthesizing architectural strengths…';
    } else if (/"executiveSummary"\s*:/.test(visible)) {
      stageLabel = vi ? 'Đang viết nhận xét tổng quan…' : 'Composing executive overview…';
    } else if (/"architectureClassification"\s*:/.test(visible)) {
      stageLabel = vi ? 'Đang xác định mô hình kiến trúc…' : 'Classifying architecture style…';
    } else {
      stageLabel = LABELS[vi ? 'vi' : 'en'].loadingFallback;
    }

    return {
      stageLabel,
      detectedStyle,
      charCount: raw.length
    };
  }

  async function streamReviewSse(graphId, payload, signal, csrfToken, handlers) {
    const headers = {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json'
    };
    if (csrfToken) headers['X-Evo-CSRF'] = csrfToken;

    const response = await fetch(`/api/v1/graphs/${graphId}/architecture-review/stream`, {
      method: 'POST',
      credentials: 'same-origin',
      headers,
      body: JSON.stringify(payload),
      signal
    });

    const contentType = String(response.headers.get('content-type') || '').toLowerCase();
    if (!response.ok || !contentType.includes('text/event-stream') || !response.body) {
      let errMsg = `HTTP ${response.status}`;
      let errCode = '';
      try {
        const parsed = await response.json();
        if (parsed?.error) {
          errCode = parsed.error.code || '';
          errMsg = parsed.error.message || errMsg;
        }
      } catch (_) {}
      throw Object.assign(new Error(errMsg), { code: errCode, status: response.status });
    }

    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    let completed = null;

    const dispatchBlock = block => {
      let eventName = 'message';
      const dataLines = [];
      for (const rawLine of block.split(/\r?\n/)) {
        if (!rawLine || rawLine.startsWith(':')) continue;
        if (rawLine.startsWith('event:')) eventName = rawLine.slice(6).trim();
        else if (rawLine.startsWith('data:')) dataLines.push(rawLine.slice(5).trimStart());
      }
      if (!dataLines.length) return;
      const json = JSON.parse(dataLines.join('\n'));
      if (eventName === 'stage') handlers?.onStage?.(json?.message || '');
      else if (eventName === 'delta') handlers?.onDelta?.(json?.text || '');
      else if (eventName === 'complete') completed = json?.data ?? json;
      else if (eventName === 'error') {
        throw Object.assign(new Error(json?.message || 'AI review failed'), { code: json?.code || '' });
      }
    };

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const parts = buffer.split(/\r?\n\r?\n/);
      buffer = parts.pop() || '';
      for (const part of parts) {
        if (part.trim()) dispatchBlock(part);
      }
    }
    if (buffer.trim()) dispatchBlock(buffer);
    if (!completed) throw new Error('Stream ended before completion');
    return completed;
  }

  function mount(hostNode, opts) {
    const {
      graph,
      context,
      job,
      signal,
      api,
      cache,
      provider,
      streamEnabled,
      chatEnabled,
      viewerReadOnly,
      openChat
    } = opts;

    let currentLang = resolveStoredLanguage();
    let activeAbort = null;
    let latestData = null;

    const shell = make('div', 'evo-ai-review-shell');
    hostNode.replaceChildren(shell);

    const buildHeader = (data, busy) => {
      const L = LABELS[currentLang];
      const header = make('div', 'evo-ai-header');

      const titleGroup = make('div', 'evo-ai-title-group');
      const titleRow = make('div', 'evo-ai-title-row');
      const accent = make('span', 'evo-ai-title-accent');
      accent.setAttribute('aria-hidden', 'true');
      const h2 = make('h2', 'evo-ai-title', L.title);
      titleRow.append(accent, h2);
      titleGroup.append(titleRow);

      const bar = make('div', 'evo-ai-actions-bar');
      const langSwitch = make('div', 'evo-ai-lang-switch');
      langSwitch.setAttribute('role', 'group');
      langSwitch.setAttribute('aria-label', 'Review language');

      for (const code of ['vi', 'en']) {
        const lBtn = make('button', 'evo-ai-lang-btn' + (currentLang === code ? ' is-active' : ''), code.toUpperCase());
        lBtn.type = 'button';
        lBtn.setAttribute('aria-pressed', String(currentLang === code));
        lBtn.disabled = busy;
        lBtn.addEventListener('click', () => {
          if (currentLang === code || busy) return;
          currentLang = code;
          saveLanguage(code);
          void runReview({ forceRefresh: false });
        });
        langSwitch.append(lBtn);
      }
      bar.append(langSwitch);

      if (!viewerReadOnly && !busy) {
        const regenBtn = make('button', 'button subtle', L.regenerate);
        regenBtn.type = 'button';
        regenBtn.addEventListener('click', () => void runReview({ forceRefresh: true }));
        bar.append(regenBtn);
      }

      if (chatEnabled && typeof openChat === 'function' && latestData && latestData.status === 'LLM_REVIEW') {
        const chatBtn = make('button', 'button', L.discussInChat);
        chatBtn.type = 'button';
        chatBtn.addEventListener('click', () => openChat(buildChatFollowUpPrompt(latestData, currentLang)));
        bar.append(chatBtn);
      }

      header.append(titleGroup, bar);
      return header;
    };

    const renderLoading = (stageText, streamText) => {
      const L = LABELS[currentLang];
      const header = buildHeader(null, true);
      const card = make('div', 'evo-ai-loading-card');
      card.setAttribute('aria-busy', 'true');
      card.append(make('div', 'evo-ai-progress-track'));

      const head = make('div', 'evo-ai-loading-head');
      const stageRow = make('div', 'evo-ai-stage-row');
      const dot = make('span', 'evo-ai-pulse-dot');
      dot.setAttribute('aria-hidden', 'true');
      const stageSpan = make('span', '', stageText || L.loadingFallback);
      stageRow.append(dot, stageSpan);

      const cancelBtn = make('button', 'button subtle', L.cancel);
      cancelBtn.type = 'button';
      cancelBtn.addEventListener('click', () => activeAbort?.abort());
      head.append(stageRow, cancelBtn);
      card.append(head);

      const skel = make('div', 'evo-ai-skeleton-hero');
      const skelLeft = make('div', 'evo-ai-skel-left');
      skelLeft.append(
        make('div', 'evo-ai-skel-line is-eyebrow'),
        make('div', 'evo-ai-skel-line is-headline'),
        make('div', 'evo-ai-skel-line is-body'),
        make('div', 'evo-ai-skel-line is-body-short')
      );
      const skelRight = make('div', 'evo-ai-skel-right');
      skelRight.append(
        make('div', 'evo-ai-skel-spec'),
        make('div', 'evo-ai-skel-spec'),
        make('div', 'evo-ai-skel-spec')
      );
      skel.append(skelLeft, skelRight);
      card.append(skel);

      const teaserWrap = make('div', 'evo-ai-live-teaser');
      teaserWrap.hidden = true;
      card.append(teaserWrap);

      const applyStream = raw => {
        const info = summarizeStreamProgress(raw, currentLang);
        if (raw) {
          stageSpan.textContent = info.stageLabel;
          if (info.detectedStyle) {
            teaserWrap.hidden = false;
            teaserWrap.replaceChildren(
              make('span', 'evo-ai-live-teaser-label', L.detectedStyle + ': '),
              make('strong', '', info.detectedStyle)
            );
          }
        }
      };

      if (streamText) applyStream(streamText);

      shell.replaceChildren(header, card);
      return {
        setStage(msg) { stageSpan.textContent = msg || L.loadingFallback; },
        setDelta(text) { applyStream(text); }
      };
    };

    const renderConsentPrompt = () => {
      const L = LABELS[currentLang];
      const header = buildHeader(null, false);
      const notice = make('div', 'evo-ai-notice');
      notice.dataset.tone = 'ai';
      const copy = make('div', 'evo-ai-notice-copy');
      copy.append(make('strong', '', L.consentNoticeTitle), make('span', '', L.consentNoticeBody));
      const approveBtn = make('button', 'button primary', L.approveRemote);
      approveBtn.type = 'button';
      approveBtn.addEventListener('click', () => void runReview({ allowRemoteOverride: true }));
      notice.append(copy, approveBtn);
      shell.replaceChildren(header, notice);
    };

    const renderUnavailableState = () => {
      const L = LABELS[currentLang];
      latestData = null;
      const box = make('div', 'evo-ai-empty-state');
      const copy = make('div', 'evo-ai-notice-copy');
      copy.append(
        make('strong', '', L.unavailableTitle),
        make('span', '', viewerReadOnly ? L.viewerUnavailableBody : L.unavailableBody)
      );
      box.append(copy);
      if (!viewerReadOnly) {
        const retryBtn = make('button', 'button primary', L.retryAi);
        retryBtn.type = 'button';
        retryBtn.addEventListener('click', () => void runReview({ forceRefresh: true }));
        box.append(retryBtn);
      }
      shell.replaceChildren(buildHeader(null, false), box);
    };

    const renderResult = raw => {
      const data = normalizeReviewPayload(raw);
      const L = LABELS[currentLang];
      const rev = data.review;
      const cls = rev.classification;

      if (data.status === 'PRELIMINARY_PENDING') {
        latestData = null;
        const pendingBox = make('div', 'evo-ai-notice');
        pendingBox.dataset.tone = 'ai';
        const copy = make('div', 'evo-ai-notice-copy');
        copy.append(make('strong', '', L.title), make('span', '', L.pendingBody));
        pendingBox.append(copy);
        shell.replaceChildren(buildHeader(data, false), pendingBox);
        return;
      }

      if (data.status !== 'LLM_REVIEW' || rev.outputFormat === 'LLM_UNAVAILABLE') {
        renderUnavailableState();
        return;
      }

      latestData = data;
      const children = [buildHeader(data, false)];

      // 1. Verdict Hero Banner (Asymmetric Split + 3-Axis Blueprint Rail)
      const hero = make('article', 'evo-ai-verdict-hero');
      const heroGrid = make('div', 'evo-ai-hero-split');

      const leftCol = make('div', 'evo-ai-hero-main');
      const headLine = make('div', 'evo-ai-hero-eyebrow-row');
      headLine.append(make('span', 'evo-ai-eyebrow', L.detectedStyle));
      const confTag = make('span', 'evo-ai-conf-tag');
      confTag.dataset.tone = confidenceTone(cls.confidence);
      const confDot = make('span', 'evo-ai-conf-dot');
      confDot.setAttribute('aria-hidden', 'true');
      confTag.append(confDot, `${L.confidencePrefix}${cls.confidence}`);
      headLine.append(confTag);

      const styleHeading = make('h3', 'evo-ai-primary-style', cls.primaryStyle);
      leftCol.append(headLine, styleHeading);

      if (rev.executiveSummary) {
        leftCol.append(make('p', 'evo-ai-summary-text', rev.executiveSummary));
      }

      if (cls.secondaryPatterns.length || rev.techStackSummary.length) {
        const chipRow = make('div', 'evo-ai-chip-row');
        for (const p of cls.secondaryPatterns) {
          chipRow.append(make('span', 'evo-ai-chip is-pattern', p));
        }
        for (const t of rev.techStackSummary) {
          chipRow.append(make('span', 'evo-ai-chip', t));
        }
        leftCol.append(chipRow);
      }

      const rightRail = make('div', 'evo-ai-spec-panel');
      for (const [idx, label, val] of [
        ['01', L.topologyAxis, cls.deploymentTopology],
        ['02', L.orgAxis, cls.codeOrganization],
        ['03', L.integrationAxis, cls.integrationStyle]
      ]) {
        const row = make('div', 'evo-ai-spec-row');
        const indexEl = make('span', 'evo-ai-spec-index', idx);
        const bodyWrap = make('div', 'evo-ai-spec-body');
        bodyWrap.append(make('span', 'evo-ai-spec-label', label), make('span', 'evo-ai-spec-value', val));
        row.append(indexEl, bodyWrap);
        rightRail.append(row);
      }

      heroGrid.append(leftCol, rightRail);
      hero.append(heroGrid);

      if (cls.classificationEvidence.length) {
        const proofStrip = make('ul', 'evo-ai-proof-list');
        for (const line of cls.classificationEvidence) {
          proofStrip.append(make('li', '', line));
        }
        hero.append(proofStrip);
      }
      children.push(hero);

      // 2. Strengths & Risks Bento Duo (Pure AI insights, zero raw metric IDs)
      if (rev.strengths.length || rev.keyRisks.length) {
        const bento = make('div', 'evo-ai-split');

        const strCard = make('section', 'evo-ai-col-card is-strengths');
        const strHead = make('div', 'evo-ai-col-head');
        strHead.append(make('span', 'evo-ai-col-dot is-good'), make('h3', 'evo-ai-col-title', L.strengths));
        if (rev.strengths.length > 0) {
          strHead.append(make('span', 'evo-ai-col-count', String(rev.strengths.length)));
        }
        strCard.append(strHead);
        if (rev.strengths.length) {
          const ul = make('ul', 'evo-ai-insight-list');
          for (const item of rev.strengths) {
            const li = make('li', 'evo-ai-insight-item');
            const head = make('div', 'evo-ai-item-head');
            head.append(make('span', 'evo-ai-item-title', item.title));
            appendNodes(li, head, item.detail ? make('p', 'evo-ai-item-body', item.detail) : null);
            ul.append(li);
          }
          strCard.append(ul);
        } else {
          strCard.append(make('p', 'small muted', L.noItems));
        }

        const riskCard = make('section', 'evo-ai-col-card is-risks');
        const riskHead = make('div', 'evo-ai-col-head');
        riskHead.append(make('span', 'evo-ai-col-dot is-warn'), make('h3', 'evo-ai-col-title', L.risks));
        if (rev.keyRisks.length > 0) {
          riskHead.append(make('span', 'evo-ai-col-count', String(rev.keyRisks.length)));
        }
        riskCard.append(riskHead);
        if (rev.keyRisks.length) {
          const ul = make('ul', 'evo-ai-insight-list');
          for (const item of rev.keyRisks) {
            const li = make('li', 'evo-ai-insight-item');
            const head = make('div', 'evo-ai-item-head');
            const sev = make('span', 'evo-ai-sev-pill', item.severity || 'MEDIUM');
            sev.dataset.tone = severityTone(item.severity);
            head.append(make('span', 'evo-ai-item-title', item.title), sev);
            const bodyCopy = item.impact || item.detail;
            appendNodes(li, head, bodyCopy ? make('p', 'evo-ai-item-body', bodyCopy) : null);
            ul.append(li);
          }
          riskCard.append(ul);
        } else {
          riskCard.append(make('p', 'small muted', L.noItems));
        }

        bento.append(strCard, riskCard);
        children.push(bento);
      }

      // 3. Priority Actions Roadmap Grid
      if (rev.prioritizedActions.length) {
        const actionsBox = make('section', 'evo-ai-actions-box');
        actionsBox.append(make('h3', 'evo-ai-col-title', L.actions));
        const grid = make('div', 'evo-ai-roadmap-grid');
        for (const act of rev.prioritizedActions) {
          const card = make('article', 'evo-ai-action-card');
          card.dataset.prio = act.priority || 'P2';

          const top = make('div', 'evo-ai-action-card-top');
          const prio = make('span', 'evo-ai-prio-pill', act.priority || 'P2');
          prio.dataset.prio = act.priority || 'P2';
          top.append(prio);
          if (act.effort) {
            top.append(make('span', 'evo-ai-effort-tag', act.effort));
          }

          card.append(top, make('h4', 'evo-ai-item-title', act.title));
          if (act.rationale) {
            card.append(make('p', 'evo-ai-item-body', act.rationale));
          }

          const footer = make('div', 'evo-ai-action-footer');
          if (act.target) {
            footer.append(make('code', 'evo-ai-target-code', act.target));
          }
          if (chatEnabled && typeof openChat === 'function') {
            const askBtn = make('button', 'button subtle evo-ai-ask-btn', L.askAi + ' →');
            askBtn.type = 'button';
            askBtn.addEventListener('click', () => openChat(buildActionChatPrompt(act, currentLang)));
            footer.append(askBtn);
          }
          if (footer.childElementCount) card.append(footer);
          grid.append(card);
        }
        actionsBox.append(grid);
        children.push(actionsBox);
      }

      shell.replaceChildren(...children);
    };

    async function runReview({ forceRefresh = false, allowRemoteOverride = false } = {}) {
      if (signal?.aborted) return;
      const key = cacheKey(graph, context, currentLang);
      if (!forceRefresh && !allowRemoteOverride && cache?.has(key)) {
        renderResult(cache.get(key));
        return;
      }

      if (viewerReadOnly) {
        renderUnavailableState();
        return;
      }

      activeAbort?.abort();
      const localController = new AbortController();
      activeAbort = localController;
      const combinedSignal = signal ? AbortSignal.any([signal, localController.signal]) : localController.signal;

      const allowRemote = Boolean(allowRemoteOverride || provider?.remote);
      const payload = {
        ...(context ? { context } : {}),
        language: currentLang,
        allowRemote,
        forceRefresh: Boolean(forceRefresh),
        ...(job ? { job } : {})
      };

      const ui = renderLoading(LABELS[currentLang].loadingFallback, '');
      let rawStream = '';

      try {
        let resultData;
        if (streamEnabled && typeof ReadableStream !== 'undefined' && typeof fetch === 'function') {
          try {
            const csrf = typeof window !== 'undefined' ? window.EvoGitHubAuth?.getCsrfToken?.() : null;
            resultData = await streamReviewSse(graph, payload, combinedSignal, csrf, {
              onStage(msg) { ui.setStage(msg); },
              onDelta(chunk) {
                rawStream += chunk;
                ui.setDelta(rawStream);
              }
            });
          } catch (streamErr) {
            if (combinedSignal.aborted || streamErr?.code === 'CHAT_CONSENT_REQUIRED') throw streamErr;
            resultData = await api(`/graphs/${graph}/architecture-review`, payload, combinedSignal, 'POST', 135000);
          }
        } else {
          resultData = await api(`/graphs/${graph}/architecture-review`, payload, combinedSignal, 'POST', 135000);
        }

        if (combinedSignal.aborted) return;
        if (resultData?.status === 'LLM_REVIEW') {
          cache?.set(key, resultData);
        }
        renderResult(resultData);
      } catch (err) {
        if (signal?.aborted) return;
        if (localController.signal.aborted) {
          if (latestData) renderResult(latestData);
          else renderUnavailableState();
          return;
        }
        if (err?.code === 'CHAT_CONSENT_REQUIRED') {
          renderConsentPrompt();
          return;
        }
        renderUnavailableState();
      }
    }

    const startDelayMs = typeof opts.debounceMs === 'number' ? Math.max(0, opts.debounceMs) : 180;
    if (startDelayMs > 0) {
      const timer = setTimeout(() => {
        if (!signal?.aborted) void runReview({ forceRefresh: false });
      }, startDelayMs);
      signal?.addEventListener('abort', () => clearTimeout(timer), { once: true });
    } else {
      void runReview({ forceRefresh: false });
    }
  }

  const exported = Object.freeze({
    defaultLanguage,
    cacheKey,
    confidenceTone,
    severityTone,
    statusMeta,
    summarizeStreamProgress,
    normalizeReviewPayload,
    buildChatFollowUpPrompt,
    buildActionChatPrompt,
    mount
  });

  if (typeof window !== 'undefined') {
    window.EvoAiReview = exported;
  }
  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exported;
  }
})();
