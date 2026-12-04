(() => {
  'use strict';
  const sessions = new Map();
  const prompts = {
    EXPLORE: 'What does this project do, what stack does it use, and how is it structured?',
    DESIGN: 'Which design changes are worth considering here? Explain the trade-offs and how to test them.',
    REPAIR: 'What is the smallest architecture change to address this finding, and how should I verify it?'
  };
  const taskTitles = {EXPLORE:'Understand the structure',DESIGN:'Review a design choice',REPAIR:'Plan a repair'};
  const make = (tag, cls, text) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text != null) node.textContent = String(text);
    return node;
  };
  const button = (text, action, style = 'button') => {
    const node = make('button',style,text);
    node.type = 'button';
    node.addEventListener('click',action);
    return node;
  };
  const label = (text, control) => {
    const node = make('label','architecture-chat-field');
    node.append(make('span','',text),control);
    return node;
  };

  const toolMeta = {
    search_symbols: { label: 'Search Symbols', tone: 'is-graph' },
    inspect_symbol: { label: 'Inspect Symbol', tone: 'is-graph' },
    inspect_symbol_details: { label: 'Symbol Details', tone: 'is-graph' },
    trace_path: { label: 'Trace Path', tone: 'is-graph' },
    analyze_impact: { label: 'Blast Radius', tone: 'is-graph' },
    impact_analysis: { label: 'Blast Radius', tone: 'is-graph' },
    get_architecture_insights: { label: 'Architecture Insights', tone: 'is-graph' },
    get_architecture_score: { label: 'Architecture Score v2', tone: 'is-graph' },
    architecture_brief: { label: 'Architecture Brief', tone: 'is-graph' },
    get_repo_map: { label: 'RepoMap (PPR)', tone: 'is-map' },
    inspect_advisory_links: { label: 'Advisory Links', tone: 'is-map' },
    list_findings: { label: 'Policy Findings', tone: 'is-spring' },
    inspect_spring_wiring: { label: 'Spring Wiring', tone: 'is-spring' },
    inspect_spring_conditions: { label: 'Spring Conditions', tone: 'is-spring' },
    inspect_connections: { label: 'Connections', tone: 'is-graph' },
    inspect_codeowners: { label: 'CODEOWNERS', tone: 'is-spring' },
    inspect_gaps: { label: 'Capability Gaps', tone: 'is-spring' },
    list_captured_files: { label: 'Captured Files', tone: 'is-source' },
    search_captured_source: { label: 'Search Source', tone: 'is-source' },
    read_captured_source: { label: 'Read Source', tone: 'is-source' },
    read_markdown_section: { label: 'Read Markdown Section', tone: 'is-source' }
  };
  let mermaidMarkerSeq = 0;
  function formatToolName(raw) {
    return toolMeta[raw]?.label || String(raw || 'tool').replaceAll('_', ' ');
  }
  function toolTone(raw) {
    return toolMeta[raw]?.tone || 'is-graph';
  }
  function formatCompactTokens(value) {
    const n = Math.max(0, Math.round(Number(value) || 0));
    if (n >= 1_000_000) return (n / 1_000_000).toFixed(1).replace(/\.0$/, '') + 'M';
    if (n >= 1_000) return (n / 1_000).toFixed(1).replace(/\.0$/, '') + 'k';
    return String(n);
  }
  function renderUsageBadge() {
    return null;
  }

  function appendCitationIds(parent, raw, onCite) {
    const segs = window.EvoModel?.parseCitations
      ? window.EvoModel.parseCitations(raw)
      : (() => {
          const inner = raw.slice(1, -1);
          const ids = [];
          for (const part of inner.split(',')) {
            const t = part.trim();
            const r = t.match(/^E(\d+)\s*[–-]\s*E?(\d+)$/i);
            if (r) {
              const a = Number(r[1]), b = Number(r[2]);
              for (let n = a; n <= b && n - a <= 25; n++) ids.push('E' + n);
            } else {
              const m = t.match(/^E?(\d+)$/i);
              if (m) ids.push('E' + Number(m[1]));
            }
          }
          return ids.length ? [{ type: 'citations', ids: [...new Set(ids)] }] : [{ type: 'text', value: raw }];
        })();
    for (const seg of segs) {
      if (seg.type !== 'citations') {
        parent.append(document.createTextNode(seg.value));
      }
      // Omit raw [E1]/[E2] citation pills from chat prose so answers read cleanly.
    }
  }

  function inlineMarkdown(parent, text, onCite) {
    const pattern = /(`[^`\n]+`|\*\*[^*\n]+\*\*|\*[^*\n]+\*|\[[^\]\n]+\]\(https?:\/\/[^\s)]+\)|\[E\d+(?:\s*(?:,|–|-)\s*E?\d+)*\])/g;
    let cursor = 0;
    for (const match of text.matchAll(pattern)) {
      parent.append(document.createTextNode(text.slice(cursor,match.index)));
      const value = match[0];
      if (/^\[E\d+(?:\s*(?:,|–|-)\s*E?\d+)*\]$/.test(value)) {
        appendCitationIds(parent, value, onCite);
      } else if (value.startsWith('[')) {
        const parts = value.match(/^\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)$/);
        const link = make('a','',parts[1]);
        link.href = parts[2];
        link.target = '_blank';
        link.rel = 'noopener noreferrer';
        parent.append(link);
      } else {
        const strong = value.startsWith('**');
        const element = make(value.startsWith('`') ? 'code' : strong ? 'strong' : 'em','',
          value.slice(strong ? 2 : 1,strong ? -2 : -1));
        parent.append(element);
      }
      cursor = match.index + value.length;
    }
    parent.append(document.createTextNode(text.slice(cursor)));
  }

  function svgEl(tag, attrs = {}) {
    const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
    for (const [k, v] of Object.entries(attrs)) el.setAttribute(k, String(v));
    return el;
  }

  function tryRenderMermaid(sourceText) {
    const lines = sourceText.split('\n').map(l => l.trim()).filter(l => l && !l.startsWith('%%'));
    if (!lines.length || !/^(?:graph|flowchart)\s+(TD|TB|LR|RL|BT)\b/i.test(lines[0])) return null;
    const dir = lines[0].match(/^(?:graph|flowchart)\s+(\w+)/i)[1].toUpperCase();
    const horizontal = dir === 'LR' || dir === 'RL';
    const nodes = new Map();
    const edges = [];
    const ensureNode = (rawId, rawLabel) => {
      const id = rawId.trim();
      if (!id) return;
      if (!nodes.has(id)) nodes.set(id, { id, label: (rawLabel || id).replace(/^["']|["']$/g, '').trim() });
      else if (rawLabel) nodes.get(id).label = rawLabel.replace(/^["']|["']$/g, '').trim();
    };
    const parseEndpoint = token => {
      const m = token.trim().match(/^([A-Za-z0-9_.:-]+)(?:\[\[?([^\]]+)\]\]?|\(([^)]+)\)|\{([^}]+)\})?$/);
      if (!m) return null;
      const lbl = m[2] || m[3] || m[4] || '';
      ensureNode(m[1], lbl);
      return m[1];
    };
    for (let i = 1; i < lines.length; i++) {
      const l = lines[i];
      if (/^(?:subgraph|end|classDef|class|style|linkStyle|click)\b/i.test(l)) continue;
      const e = l.match(/^(.+?)\s*(?:--+>|==+>|-.+->)\s*(?:\|([^|]+)\|)?\s*(.+?)$/);
      if (e) {
        const from = parseEndpoint(e[1]);
        const to = parseEndpoint(e[3]);
        if (from && to) edges.push({ from, to, label: (e[2] || '').trim() });
      } else {
        parseEndpoint(l);
      }
    }
    if (nodes.size < 2 || nodes.size > 24 || edges.length === 0) return null;

    // Topological / BFS layering
    const indeg = new Map([...nodes.keys()].map(id => [id, 0]));
    const adj = new Map([...nodes.keys()].map(id => [id, []]));
    edges.forEach(e => {
      adj.get(e.from)?.push(e.to);
      indeg.set(e.to, (indeg.get(e.to) || 0) + 1);
    });
    const layerOf = new Map();
    const q = [...indeg.entries()].filter(([, d]) => d === 0).map(([id]) => id);
    if (!q.length) q.push([...nodes.keys()][0]);
    q.forEach(id => layerOf.set(id, 0));
    while (q.length) {
      const cur = q.shift();
      const nextLayer = (layerOf.get(cur) || 0) + 1;
      for (const nxt of adj.get(cur) || []) {
        if (!layerOf.has(nxt) || (layerOf.get(nxt) < nextLayer && nextLayer < nodes.size)) {
          layerOf.set(nxt, nextLayer);
          q.push(nxt);
        }
      }
    }
    for (const id of nodes.keys()) if (!layerOf.has(id)) layerOf.set(id, 0);

    const layers = new Map();
    for (const [id, lay] of layerOf.entries()) {
      if (!layers.has(lay)) layers.set(lay, []);
      layers.get(lay).push(id);
    }
    const nodeW = 152, nodeH = 40, gapX = horizontal ? 64 : 26, gapY = horizontal ? 24 : 52;
    const pos = new Map();
    let maxW = 320, maxH = 160;
    const orderedLayers = [...layers.keys()].sort((a, b) => a - b);
    orderedLayers.forEach((lay, li) => {
      const col = layers.get(lay);
      col.forEach((id, idx) => {
        const x = horizontal ? 20 + li * (nodeW + gapX) : 20 + idx * (nodeW + gapX);
        const y = horizontal ? 20 + idx * (nodeH + gapY) : 20 + li * (nodeH + gapY);
        pos.set(id, { x, y });
        maxW = Math.max(maxW, x + nodeW + 24);
        maxH = Math.max(maxH, y + nodeH + 24);
      });
    });

    const wrap = make('div', 'architecture-chat-mermaid-shell');
    const svg = svgEl('svg', { viewBox: `0 0 ${maxW} ${maxH}`, class: 'architecture-chat-mermaid-svg', role: 'img', 'aria-label': 'Architecture flow diagram' });
    const markerId = 'evo-mermaid-arrow-' + (++mermaidMarkerSeq);
    const defs = svgEl('defs');
    const marker = svgEl('marker', { id: markerId, markerWidth: 8, markerHeight: 8, refX: 7, refY: 4, orient: 'auto' });
    marker.append(svgEl('path', { d: 'M0,0 L8,4 L0,8 Z', class: 'mermaid-arrow-head' }));
    defs.append(marker);
    svg.append(defs);

    edges.forEach(e => {
      const a = pos.get(e.from), b = pos.get(e.to);
      if (!a || !b) return;
      const x1 = horizontal ? a.x + nodeW : a.x + nodeW / 2;
      const y1 = horizontal ? a.y + nodeH / 2 : a.y + nodeH;
      const x2 = horizontal ? b.x : b.x + nodeW / 2;
      const y2 = horizontal ? b.y + nodeH / 2 : b.y;
      const cx = (x1 + x2) / 2, cy = (y1 + y2) / 2;
      const d = horizontal ? `M${x1},${y1} C${cx},${y1} ${cx},${y2} ${x2},${y2}` : `M${x1},${y1} C${x1},${cy} ${x2},${cy} ${x2},${y2}`;
      svg.append(svgEl('path', { d, class: 'mermaid-edge-path', 'marker-end': `url(#${markerId})` }));
      if (e.label) {
        const txt = svgEl('text', { x: cx, y: cy - 4, 'text-anchor': 'middle', class: 'mermaid-edge-label' });
        txt.textContent = e.label.slice(0, 22);
        svg.append(txt);
      }
    });

    for (const [id, info] of nodes.entries()) {
      const p = pos.get(id);
      const g = svgEl('g', { class: 'mermaid-node-group' });
      g.append(svgEl('rect', { x: p.x, y: p.y, width: nodeW, height: nodeH, rx: 8, class: 'mermaid-node-rect' }));
      const label = info.label.length > 21 ? info.label.slice(0, 20) + '…' : info.label;
      const t = svgEl('text', { x: p.x + nodeW / 2, y: p.y + nodeH / 2 + 4, 'text-anchor': 'middle', class: 'mermaid-node-label' });
      t.textContent = label;
      g.append(t);
      svg.append(g);
    }

    const src = make('details', 'architecture-chat-raw');
    src.append(make('summary', '', 'Mermaid source'), make('pre', '', sourceText));
    wrap.append(svg, src);
    return wrap;
  }

  function renderCodeBlock(container, lang, codeLines) {
    const rawCode = codeLines.join('\n');
    const cleanLang = (lang || '').trim();
    if (cleanLang.toLowerCase() === 'mermaid') {
      const diagram = tryRenderMermaid(rawCode);
      if (diagram) { container.append(diagram); return; }
    }
    const shell = make('div', 'architecture-chat-code-shell');
    const bar = make('div', 'architecture-chat-code-bar');
    bar.append(make('span', 'architecture-chat-code-lang', cleanLang || 'code'));
    const copyBtn = button('Copy', async () => {
      try {
        await navigator.clipboard?.writeText(rawCode);
        if (window.EvoCopyFx?.flash) window.EvoCopyFx.flash(copyBtn, 'Copied', 'Copy');
        else {
          copyBtn.textContent = 'Copied';
          setTimeout(() => { copyBtn.textContent = 'Copy'; }, 1400);
        }
      } catch (_) {
        copyBtn.textContent = 'Select manually';
      }
    }, 'architecture-chat-copy-code');
    bar.append(copyBtn);
    const pre = make('pre');
    const code = make('code');
    if (cleanLang.toLowerCase() === 'diff') {
      for (const l of codeLines) {
        const cls = l.startsWith('+') && !l.startsWith('+++') ? 'diff-line is-add'
          : l.startsWith('-') && !l.startsWith('---') ? 'diff-line is-del'
          : l.startsWith('@@') ? 'diff-line is-hunk' : 'diff-line';
        const span = make('span', cls, l || '\u00a0');
        code.append(span);
      }
    } else {
      code.textContent = rawCode;
    }
    pre.append(code);
    shell.append(bar, pre);
    container.append(shell);
  }

  function tableCells(line) {
    const row = line.trim().replace(/^\|/, '').replace(/(?<!\\)\|$/, '');
    if (!line.includes('|')) return [];
    return row.split(/(?<!\\)\|/).map(cell => cell.trim().replace(/\\\|/g,'|'));
  }

  function tableHeader(header, separator) {
    const cells = tableCells(header);
    const delimiters = tableCells(separator);
    return cells.length && cells.length === delimiters.length && delimiters.every(cell => /^:?-+:?$/.test(cell));
  }

  function appendTable(container, lines, index) {
    const header = tableCells(lines[index]);
    const alignments = tableCells(lines[index + 1]).map(cell => cell.endsWith(':')
      ? cell.startsWith(':') ? 'center' : 'right' : 'left');
    const wrapper = make('div','architecture-chat-table-scroll');
    wrapper.tabIndex = 0;
    wrapper.setAttribute('role','region');
    wrapper.setAttribute('aria-label','Markdown table');
    const table = make('table');
    const body = make('tbody');
    const addRow = (section, cells, heading, onCite) => {
      const row = make('tr');
      header.forEach((_,column) => {
        const cell = make(heading ? 'th' : 'td');
        if (heading) cell.scope = 'col';
        cell.style.textAlign = alignments[column];
        inlineMarkdown(cell,cells[column] || '',onCite);
        row.append(cell);
      });
      section.append(row);
    };
    const head = make('thead');
    addRow(head,header,true,container._onCite);
    let next = index + 2;
    while (next < lines.length && tableCells(lines[next]).length &&
        !/^\s*(?:#{1,6}\s|```|[-*+]\s|\d+\.\s|>)/.test(lines[next])) {
      addRow(body,tableCells(lines[next]),false,container._onCite);
      next++;
    }
    table.append(head,body);
    wrapper.append(table);
    container.append(wrapper);
    return next - 1;
  }

  function renderMarkdown(text, onCite) {
    const container = make('div','architecture-chat-markdown');
    container._onCite = onCite;
    const lines = text.replace(/\r\n?/g,'\n').split('\n');
    let paragraph = [], list = null, code = null, codeLines = [];
    const flush = () => {
      if (paragraph.length) {
        const node = make('p');
        inlineMarkdown(node,paragraph.join(' '),onCite);
        container.append(node);
        paragraph = [];
      }
    };
    for (let index = 0; index < lines.length; index++) {
      const line = lines[index];
      if (code !== null) {
        if (/^\s*```\s*$/.test(line)) {
          renderCodeBlock(container,code,codeLines);
          code = null; codeLines = [];
        } else codeLines.push(line);
        continue;
      }
      const fence = line.match(/^\s*```([^`]*)$/);
      if (fence) { flush(); list = null; code = fence[1]; continue; }
      if (index + 1 < lines.length && tableHeader(line,lines[index + 1])) {
        flush(); list = null; index = appendTable(container,lines,index); continue;
      }
      // Some providers put complete, pipe-delimited rows on a single line.
      if (line.trimStart().startsWith('|') && line.trimEnd().endsWith('|')) {
        const rows = line.trim().split(/(?<!\\)\|\s*\|/).map(row => row.trim());
        if (rows.length >= 3 && tableHeader(rows[0],rows[1]) &&
            rows.every(row => tableCells(row).length === tableCells(rows[0]).length)) {
          flush(); list = null; appendTable(container,rows,0); continue;
        }
      }
      if (/^\s{0,3}(?:-\s*){3,}$|^\s{0,3}(?:\*\s*){3,}$|^\s{0,3}(?:_\s*){3,}$/.test(line)) {
        flush(); list = null; container.append(make('hr')); continue;
      }
      const item = line.match(/^\s*(?:([-*+])\s+|(\d+)\.\s+)(.*)$/);
      if (item) {
        flush();
        const kind = item[1] ? 'ul' : 'ol';
        if (!list || list.tagName.toLowerCase() !== kind) { list = make(kind); container.append(list); }
        const li = make('li'); inlineMarkdown(li,item[3],onCite); list.append(li); continue;
      }
      list = null;
      const heading = line.match(/^\s{0,3}(#{1,6})\s+(.+)$/);
      if (heading) {
        flush(); const node = make('h' + Math.min(6,heading[1].length + 2));
        inlineMarkdown(node,heading[2],onCite); container.append(node); continue;
      }
      if (!line.trim()) { flush(); continue; }
      paragraph.push(line.trim());
    }
    flush();
    if (code !== null) renderCodeBlock(container,code,codeLines);
    delete container._onCite;
    return container;
  }

  async function builtInStreamChat(graphId, payload, signal, handlers) {
    const csrf = window.EvoGitHubAuth?.getCsrfToken?.();
    const response = await fetch('/api/v1/graphs/' + graphId + '/architecture-chat/stream', {
      method: 'POST',
      credentials: 'same-origin',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        ...(csrf ? { 'X-Evo-CSRF': csrf } : {})
      },
      body: JSON.stringify(payload),
      signal
    });
    if (!response.ok || !response.body) {
      let msg = 'Architecture chat request failed.';
      let code = null, supersededBy = null;
      try {
        const err = await response.json();
        msg = err?.error?.message || msg;
        code = err?.error?.code || null;
        supersededBy = err?.error?.supersededBy || err?.supersededBy || null;
      } catch (_) { }
      const e = new Error(msg);
      e.status = response.status;
      e.code = code;
      e.supersededBy = supersededBy;
      throw e;
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    let finalResult = null;
    const processBlock = block => {
      let eventName = 'message';
      const dataLines = [];
      for (const line of block.split('\n')) {
        if (line.startsWith('event:')) eventName = line.slice(6).trim();
        else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart());
      }
      if (!dataLines.length) return;
      let parsed;
      try { parsed = JSON.parse(dataLines.join('\n')); }
      catch (_) { return; }
      if (eventName === 'stage') handlers?.onStage?.(parsed.message || '');
      else if (eventName === 'tool') {
        const kind = window.EvoModel?.classifySseToolEvent
          ? window.EvoModel.classifySseToolEvent(parsed)
          : (parsed.phase === 'start' || parsed.status === 'running' ? 'start' : 'complete');
        if (kind === 'start') handlers?.onToolStart?.(parsed);
        else handlers?.onToolComplete?.(parsed);
      } else if (eventName === 'delta') handlers?.onDelta?.(parsed.text || '');
      else if (eventName === 'complete') finalResult = parsed.data ?? parsed;
      else if (eventName === 'error') throw new Error(parsed.error?.message || parsed.message || 'Architecture chat failed.');
    };
    try {
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true }).replace(/\r\n?/g, '\n');
        let sep;
        while ((sep = buffer.indexOf('\n\n')) >= 0) {
          const block = buffer.slice(0, sep);
          buffer = buffer.slice(sep + 2);
          processBlock(block);
        }
      }
      buffer += decoder.decode().replace(/\r\n?/g, '\n');
      if (buffer.trim()) processBlock(buffer.trim());
    } finally {
      reader.cancel().catch(() => {});
    }
    if (!finalResult) throw new Error('Architecture chat stream ended without a final response.');
    return finalResult;
  }

  function resolveCitationInfo(result, citeId) {
    const resolvedList = Array.isArray(result?.resolvedCitations) ? result.resolvedCitations : [];
    const evidenceRows = Array.isArray(result?.evidence) ? result.evidence : [];
    const resolved = resolvedList.find(c => c && c.id === citeId) || null;
    const row = evidenceRows.find(item => item && item.id === citeId) || null;
    const nodeIds = [];
    if (Array.isArray(resolved?.nodeIds)) {
      for (const nid of resolved.nodeIds) if (typeof nid === 'string' && nid.trim()) nodeIds.push(nid.trim());
    }
    if (!nodeIds.length && row?.data) {
      if (Array.isArray(row.data.nodeIds)) {
        for (const nid of row.data.nodeIds) if (typeof nid === 'string' && nid.trim()) nodeIds.push(nid.trim());
      }
      for (const candidate of [row.data.identity, row.data.symbolIdentity, row.data.source, row.data.target]) {
        if (typeof candidate === 'string' && candidate.trim() && !nodeIds.includes(candidate.trim())) {
          nodeIds.push(candidate.trim());
        }
      }
    }
    const path = resolved?.path || row?.data?.path || null;
    const startLine = resolved?.startLine ?? row?.data?.startLine ?? row?.data?.line ?? null;
    const endLine = resolved?.endLine ?? row?.data?.endLine ?? null;
    const trustTier = resolved?.trustTier || (window.EvoTrust ? window.EvoTrust.inferFromRecord(row || {}) : null);
    return {
      id: citeId,
      resolved,
      row,
      label: resolved?.label || row?.label || citeId,
      nodeIds: [...new Set(nodeIds)],
      path: typeof path === 'string' && path.trim() ? path.trim() : null,
      startLine: startLine != null && Number.isFinite(Number(startLine)) ? Number(startLine) : null,
      endLine: endLine != null && Number.isFinite(Number(endLine)) ? Number(endLine) : null,
      trustTier
    };
  }

  function isLegacyPlaceholderAnswer(answer) {
    const trimmed = typeof answer === 'string' ? answer.trim() : '';
    return !trimmed || /^Evidence retrieved \(\d+ items?\)\.?$/i.test(trimmed);
  }

  function hydrateServerTurns(rawTurns) {
    const turns = [];
    if (!Array.isArray(rawTurns)) return turns;
    let pendingUser = null;
    for (const item of rawTurns) {
      if (!item || typeof item !== 'object') continue;
      const role = String(item.role || '').toLowerCase();
      if (role === 'user') {
        pendingUser = String(item.content || '');
      } else if (role === 'assistant') {
        const answer = String(item.content || '');
        if (isLegacyPlaceholderAnswer(answer)) {
          pendingUser = null;
          continue;
        }
        const evidence = Array.isArray(item.evidence) ? item.evidence : [];
        const resolvedCitations = Array.isArray(item.resolvedCitations) ? item.resolvedCitations
          : (Array.isArray(item.citations) && item.citations.length && typeof item.citations[0] === 'object' ? item.citations : []);
        const citations = Array.isArray(item.citations)
          ? item.citations.map(c => (typeof c === 'string' ? c : c?.id)).filter(Boolean)
          : resolvedCitations.map(c => c.id).filter(Boolean);
        turns.push({
          question: pendingUser || '(Previous message)',
          result: {
            status: item.status || 'ADVICE',
            answer,
            evidence,
            evidenceIdentity: item.inputDigest || item.evidenceIdentity || '',
            citations,
            resolvedCitations,
            agentTrace: Array.isArray(item.toolTrace) ? item.toolTrace : [],
            promptCacheMetrics: item.promptCacheMetrics || null,
            model: item.modelId ? { model: item.modelId, usage: item.promptCacheMetrics || undefined } : null,
            turnId: item.turnId || null
          }
        });
        pendingUser = null;
      }
    }
    return turns;
  }

  window.mountEvoArchitectureChat = function mount(scope) {
    const apiFn = typeof scope.api === 'function' ? scope.api : window.EvoApp?.api;
    const streamFn = typeof scope.stream === 'function'
      ? scope.stream
      : (scope.streamEnabled ? (q, sig, handlers) => builtInStreamChat(scope.graph, q, sig, handlers) : null);
    const userScope = window.EvoGitHubAuth?.getUserId?.() || 'local';
    const key = JSON.stringify([userScope, scope.snapshot || scope.graph,scope.context,scope.finding]);
    const prefix = 'evo.chat.v1.' + encodeURIComponent(key) + '.';
    const activeKey = prefix + 'active';
    const defaults = () => ({
      turns:[],mode:scope.finding ? 'REPAIR' : 'EXPLORE',focus:'',draft:'',
      conversationId:null,
      agentic:Boolean(scope.agentEnabled),reviewerAgentic:false,
      includeSource:Boolean(scope.provider && !scope.provider.remote)
    });
    const newId = () => window.EvoModel?.safeRandomId ? window.EvoModel.safeRandomId()
      : (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function' ? crypto.randomUUID()
        : ('id-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10)));
    let active;
    try { active = sessionStorage.getItem(activeKey); } catch (_) { /* Use the in-memory session. */ }
    active ||= sessions.get(activeKey) || newId();
    let session;
    function loadSession(id) {
      const memory = sessions.get(prefix + id);
      if (memory) return memory;
      try {
        const saved = JSON.parse(localStorage.getItem(prefix + id));
        if (saved && Array.isArray(saved.turns) && ['EXPLORE','DESIGN','REPAIR'].includes(saved.mode)
            && typeof saved.focus === 'string' && typeof saved.draft === 'string') {
          const hadTurns = saved.turns.length > 0;
          saved.turns = saved.turns.filter(turn =>
            turn && typeof turn === 'object' && !isLegacyPlaceholderAnswer(turn.result?.answer));
          if (hadTurns && saved.turns.length === 0) saved.conversationId = null;
          return saved;
        }
      } catch (_) { /* A missing or unreadable record starts a new conversation. */ }
      return defaults();
    }
    session = loadSession(active);
    if (scope.seedMode && ['EXPLORE', 'DESIGN', 'REPAIR'].includes(scope.seedMode)) session.mode = scope.seedMode;
    if (scope.seedFocus) session.focus = String(scope.seedFocus).slice(0, 256);
    if (scope.seedPrompt) session.draft = String(scope.seedPrompt).slice(0, 2400);

    let serverThreadsAvailable = Boolean(apiFn && scope.graph);
    let serverThreads = [];

    const node = make('section','architecture-chat');
    const head = make('header','architecture-chat-header');
    const title = make('div','architecture-chat-header-main');
    title.append(make('h2','architecture-chat-title','Evo Assistant'));
    const fresh = button('New chat',reset);
    const history = make('select','architecture-chat-history');
    history.setAttribute('aria-label','Conversation history');
    history.hidden = true;
    const headerActions = make('div','architecture-chat-header-actions');
    const exportBtn = button('Export .md', exportConversation, 'button subtle');
    const deleteBtn = button('Delete', deleteConversation, 'button subtle');
    exportBtn.hidden = true;
    deleteBtn.hidden = true;
    headerActions.append(history, fresh, exportBtn, deleteBtn);
    head.append(title, headerActions);

    // Collapsible SQLite Persistent Threads Strip (hidden unless saved threads exist)
    const threadsDetails = make('details', 'architecture-chat-threads');
    threadsDetails.hidden = true;
    const threadsSummary = make('summary');
    const threadsCountBadge = make('span', 'architecture-chat-threads-count', '0 saved');
    threadsSummary.append(make('span', '', 'Saved threads'), threadsCountBadge);
    const threadsStrip = make('div', 'architecture-chat-threads-strip');
    threadsDetails.append(threadsSummary, threadsStrip);
    const pins = make('div','architecture-chat-pins');
    pins.hidden = !scope.finding;
    if (scope.finding) {
      pins.append(button(scope.findingLabel || 'Attached finding',scope.openFinding),
        button('Detach',scope.clearFinding,'button subtle'));
    }
    let preNotice = null;
    if (scope.preliminary) {
      preNotice = make('div','chat-preliminary-notice');
      preNotice.setAttribute('role','status');
      const tierLabel = scope.truthTier === 'PARTIAL_CONTEXTS' ? 'Partial module analysis' : 'Preliminary structure';
      preNotice.append(make('strong','',tierLabel + ' · '),
        document.createTextNode('Deep analysis is still finishing in the background.'));
    }

    const layout = make('div','architecture-chat-layout is-single-col');
    const conversation = make('div','architecture-chat-conversation');
    const log = make('div','architecture-chat-log');
    log.setAttribute('role','log');
    log.setAttribute('aria-label','Conversation');
    log.tabIndex = 0;
    const status = make('p','architecture-chat-status muted');
    status.setAttribute('role','status');
    const form = make('form','architecture-chat-form');
    const input = make('textarea');
    input.maxLength = 2400;
    input.rows = 2;
    input.required = true;
    input.setAttribute('aria-label','Question');
    input.placeholder = 'Ask anything about this repo, a class, file, or idea…';
    input.value = session.draft;
    input.addEventListener('input',() => { session.draft = input.value; save(); });
    if (scope.provider) {
      const modelState = make('span','architecture-chat-model-state','AI');
      modelState.dataset.probe = 'ok';
      title.append(modelState);
    }
    const repairAction = scope.finding && scope.openRepair ? button('Open repair workflow', async () => {
      repairAction.disabled = true;
      try { await scope.openRepair(); }
      catch (error) { if (!scope.signal.aborted) status.textContent = error.message; }
      finally { repairAction.disabled = false; }
    },'button subtle') : null;
    if (repairAction) pins.append(repairAction);
    const controls = make('div','architecture-chat-controls');
    const stop = button('Stop',() => pending?.abort(),'button subtle');
    stop.hidden = true;
    const submit = make('button','button primary','Send');
    submit.type = 'submit';
    const leftControls = make('div','architecture-chat-controls-left');
    const rightControls = make('div','architecture-chat-controls-right');
    rightControls.append(stop, submit);
    controls.append(leftControls, rightControls);
    const inputField = make('div','architecture-chat-field');
    inputField.append(input);
    form.append(inputField,controls);
    conversation.append(log,status,form);
    layout.append(conversation);
    node.append(head,pins,threadsDetails);
    if (preNotice) node.append(preNotice);
    node.append(layout);
    let pending = null;
    let unsubChatSeed = null;
    if (window.EvoBus) {
      unsubChatSeed = window.EvoBus.on('evo:chat-seed', payload => {
        if (scope.signal?.aborted || !payload) return;
        if (payload.mode && ['EXPLORE', 'DESIGN', 'REPAIR'].includes(payload.mode)) {
          session.mode = payload.mode;
        }
        if (typeof payload.focusNodeId === 'string' && payload.focusNodeId.trim()) {
          session.focus = payload.focusNodeId.trim().slice(0, 256);
        }
        if (typeof payload.prompt === 'string' && payload.prompt.trim()) {
          input.value = session.draft = payload.prompt.trim().slice(0, 2400);
        }
        save();
        status.textContent = 'Prompt seeded from architecture view.';
        input.focus();
      });
    }
    scope.signal?.addEventListener('abort', () => {
      unsubChatSeed?.();
    }, { once: true });

    function renderThreadsStrip() {
      if (!serverThreadsAvailable || !serverThreads.length) {
        threadsDetails.hidden = true;
        return;
      }
      threadsDetails.hidden = false;
      threadsCountBadge.textContent = `${serverThreads.length} saved`;
      threadsStrip.replaceChildren();
      threadsStrip.append(button('+ New chat', () => reset(), 'architecture-chat-thread-chip'));
      for (const item of serverThreads) {
        const cid = item.conversationId || item.id;
        const isCurrent = session.conversationId && session.conversationId === cid;
        const chip = make('button', 'architecture-chat-thread-chip' + (isCurrent ? ' is-active' : ''));
        chip.type = 'button';
        const titleSpan = make('span', 'architecture-chat-thread-title', item.title || 'Untitled thread');
        const ts = item.updatedAtMs || item.createdAtMs;
        const rel = ts && window.EvoModel?.formatRelativeTime ? window.EvoModel.formatRelativeTime(ts) : '';
        chip.append(titleSpan);
        if (rel) chip.append(make('span', 'architecture-chat-thread-meta', rel));
        chip.title = (item.title || cid) + (item.mode ? ' · ' + item.mode : '');
        chip.addEventListener('click', () => { void openServerThread(cid); });
        threadsStrip.append(chip);
      }
    }

    async function refreshServerThreads() {
      if (!serverThreadsAvailable || !apiFn || !scope.graph) return;
      try {
        const res = await apiFn('/graphs/' + scope.graph + '/conversations', undefined, scope.signal, 'GET', 10000);
        if (scope.signal?.aborted) return;
        serverThreads = Array.isArray(res?.conversations) ? res.conversations : [];
        renderThreadsStrip();
        refreshHistory();
      } catch (err) {
        if (scope.signal?.aborted) return;
        if (err?.status === 404 || err?.status === 405 || err?.status === 501 || err?.status === 503 || err?.status === 401 || err?.status === 403) {
          serverThreadsAvailable = false;
          threadsDetails.hidden = true;
        }
      }
    }

    async function openServerThread(conversationId) {
      if (pending || !serverThreadsAvailable || !apiFn || !conversationId) return;
      status.textContent = 'Loading saved conversation…';
      try {
        const res = await apiFn('/conversations/' + encodeURIComponent(conversationId), undefined, scope.signal, 'GET', 15000);
        if (scope.signal?.aborted) return;
        const conv = res?.conversation || {};
        if (conv.graphDigest !== scope.graph || conv.contextId !== scope.context
            || (conv.findingId || null) !== (scope.finding?.identity || null)) {
          status.textContent = 'This conversation belongs to a different snapshot, context, or finding.';
          return;
        }
        active = 'srv:' + conversationId;
        session = {
          ...defaults(),
          conversationId,
          title: conv.title || 'Saved conversation',
          mode: ['EXPLORE', 'DESIGN', 'REPAIR'].includes(conv.mode) ? conv.mode : defaults().mode,
          turns: hydrateServerTurns(res?.turns),
          updated: conv.updatedAtMs || Date.now()
        };
        syncSessionControls();
        save();
        renderThreadsStrip();
        renderConversation();
        status.textContent = 'Saved conversation loaded.';
      } catch (err) {
        if (!scope.signal?.aborted) status.textContent = err?.message || 'Could not load saved conversation.';
      }
    }

    async function ensureServerConversation(firstQuestion, abortSignal = scope.signal) {
      if (!serverThreadsAvailable || !apiFn || !scope.graph) return null;
      if (session.conversationId) return session.conversationId;
      try {
        const res = await apiFn('/graphs/' + scope.graph + '/conversations', {
          contextId: scope.context,
          snapshotDigest: scope.snapshot || scope.graph,
          mode: session.mode || 'EXPLORE',
          title: String(firstQuestion || 'Architecture conversation').slice(0, 80),
          ...(scope.finding?.identity ? { findingId: scope.finding.identity } : {})
        }, abortSignal, 'POST', 10000);
        const createdId = res?.conversation?.conversationId || res?.conversationId || null;
        if (createdId) {
          session.conversationId = createdId;
          save();
          return createdId;
        }
      } catch (err) {
        if (abortSignal?.aborted) throw err;
        if (err?.status === 404 || err?.status === 405 || err?.status === 501 || err?.status === 503) {
          serverThreadsAvailable = false;
          threadsDetails.hidden = true;
        }
      }
      return null;
    }

    function syncSessionControls() {
      input.value = session.draft;
    }

    function save() {
      sessions.set(prefix + active,session);
      sessions.set(activeKey,active);
      let stored = true;
      try {
        localStorage.setItem(prefix + active,JSON.stringify(session));
        sessionStorage.setItem(activeKey,active);
      } catch (_) {
        stored = false;
        status.textContent = 'Browser storage is unavailable or full. This conversation is only kept in this page.';
      }
      refreshHistory();
      return stored;
    }

    function refreshHistory() {
      const records = new Map();
      for (const [name,value] of sessions) if (name.startsWith(prefix) && name !== activeKey) records.set(name.slice(prefix.length),value);
      try {
        for (let i=0;i<localStorage.length;i++) {
          const name=localStorage.key(i);
          if (name?.startsWith(prefix)) {
            const id=name.slice(prefix.length);
            if (!records.has(id)) records.set(id,loadSession(id));
          }
        }
      } catch (_) { /* In-memory records are still selectable. */ }
      records.set(active,session);
      history.replaceChildren();
      const ordered = [...records.entries()].sort((a,b) => (b[1].updated || 0) - (a[1].updated || 0));
      for (const [id,value] of ordered) {
        const option=make('option','',value.title || value.turns?.[0]?.question?.slice(0,65) || 'Current chat');
        option.value=id;
        history.append(option);
      }
      for (const srv of serverThreads) {
        const cid = srv.conversationId || srv.id;
        if (!cid || records.has('srv:' + cid)) continue;
        const opt = make('option', '', '☁ ' + (srv.title || 'Saved thread'));
        opt.value = 'srv:' + cid;
        history.append(opt);
      }
      history.value=active;
      history.hidden = history.options.length <= 1;
    }

    history.addEventListener('change',() => {
      if (pending) return;
      if (history.value.startsWith('srv:')) {
        void openServerThread(history.value.slice(4));
        return;
      }
      active=history.value;
      session=loadSession(active);
      syncSessionControls();
      save();
      renderThreadsStrip();
      renderConversation();
      status.textContent='Conversation restored.';
    });

    function startQuestion(task, customText = null) {
      session.mode = task;
      input.value = session.draft = customText || prompts[task];
      save();
      input.focus();
    }

    function renderRecord(details,row) {
      const data = row.data || {};
      const summary = row.kind === 'SUMMARY' && data.counts?.[0];
      if (summary) {
        const counts = make('dl','architecture-chat-counts');
        for (const [kind,label] of [['MODULE','Modules'],['PACKAGE','Packages'],['TYPE','Types']]) {
          if (summary.nodeCounts?.[kind] !== undefined)
            counts.append(make('dt','',label),make('dd','',summary.nodeCounts[kind].toLocaleString()));
        }
        details.append(make('p','',(data.status || '') + ' · ' + Number(data.gapCount || 0).toLocaleString() + ' reported gaps'));
        if (counts.childElementCount) details.append(counts);
      }
      const rows = data.matches || data.modules || data.edges;
      if (rows) {
        const list = make('ul','architecture-chat-evidence-list');
        for (const item of rows) {
          const li = make('li');
          if (item?.path && typeof scope.openSource === 'function') {
            const loc = item.path + (item.line ? ':' + item.line : '');
            li.append(button(loc + (item.text ? ' — ' + String(item.text).slice(0, 72) : ''), () => scope.openSource({
              path: item.path,
              startLine: Math.max(1, Number(item.line || 1) - 10),
              endLine: Number(item.line || 1) + 40,
              highlightLine: item.line || 1
            }), 'text-button'));
          } else {
            li.textContent = item.name || item.label || item.target || item.path || '';
          }
          list.append(li);
        }
        details.append(list.childElementCount ? list : make('p','muted','No matching records in this sample.'));
      }
      if (row.kind === 'FINDING') {
        details.append(make('p','',(data.classification || '') + ' · ' + (data.status || '')));
        if (scope.openFinding) details.append(button('Open finding',scope.openFinding));
      }
      if (row.kind === 'SOURCE' && typeof scope.openSource === 'function') {
        const actionRow = make('div', 'architecture-chat-links');
        const labelText = data.path ? 'Open source (' + data.path + ')' : 'Open source evidence';
        actionRow.append(button(labelText, () => scope.openSource(data)));
        const ghEnt = window.EvoGitHubEnterprise;
        const permUrl = ghEnt?.permalinkFor?.(data.path, data.startLine || data.line, data.endLine, data.permalink);
        const permLink = ghEnt?.makePermalinkAnchor?.(permUrl, 'View on GitHub ↗', 'gh-permalink-link');
        if (permLink) actionRow.append(permLink);
        const owners = Array.isArray(data.owners) && data.owners.length
          ? data.owners
          : (data.path ? ghEnt?.ownersForPath?.(scope.graph, data.path) : []);
        const ownerPills = ghEnt?.makeOwnerPills?.(owners);
        if (ownerPills) actionRow.append(ownerPills);
        details.append(actionRow);
      }
      const raw = make('details','architecture-chat-raw');
      raw.append(make('summary','','Evidence data'),make('pre','',JSON.stringify(data,null,2)));
      details.append(raw);
    }

    function openSourceForCitation(citeInfo, fallbackRow) {
      const payload = {
        path: citeInfo?.path || fallbackRow?.path,
        startLine: citeInfo?.startLine ?? fallbackRow?.startLine ?? 1,
        endLine: citeInfo?.endLine ?? fallbackRow?.endLine ?? undefined,
        highlightLine: citeInfo?.startLine ?? fallbackRow?.highlightLine ?? fallbackRow?.startLine ?? 1
      };
      if (payload.path && window.EvoBus && window.EvoBus.listenerCount('evo:source-open') > 0) {
        window.EvoBus.emit('evo:source-open', payload);
        return;
      }
      if (typeof scope.openSource === 'function') {
        scope.openSource(payload.path ? payload : (fallbackRow || {}));
      }
    }

    function focusCanvasForCitation(citeInfo) {
      if (!citeInfo?.nodeIds?.length || !window.EvoBus) return false;
      window.EvoBus.emit('evo:canvas-focus', {
        nodeIds: citeInfo.nodeIds,
        path: citeInfo.path || undefined,
        startLine: citeInfo.startLine ?? undefined,
        endLine: citeInfo.endLine ?? undefined,
        highlightReason: 'chat-citation:' + citeInfo.id
      });
      return true;
    }

    function handleCitationClick(turn, citeId, resultOverride = null) {
      const result = resultOverride || turn?.result || {};
      const citeInfo = resolveCitationInfo(result, citeId);
      if (citeInfo.row || citeInfo.resolved) {
        renderEvidence(resultOverride ? { result: resultOverride } : turn, citeId);
      }
      if (citeInfo.nodeIds.length > 0) {
        focusCanvasForCitation(citeInfo);
        return;
      }
      if (citeInfo.path) {
        openSourceForCitation(citeInfo, citeInfo.row?.data);
      }
    }

    function renderEvidence() {
      layout.classList.add('is-single-col');
    }

    function appendTurn(turn) {
      const question = make('article','architecture-chat-message architecture-chat-user');
      question.append(make('h3','','You'),make('p','architecture-chat-copy',turn.question));
      const result = turn.result || {};
      const citations = Array.isArray(result.citations) ? result.citations : [];
      const reply = make('article','architecture-chat-message architecture-chat-assistant');
      if (result.status === 'OUT_OF_SCOPE') reply.classList.add('architecture-chat-redirect');
      const msgHead = make('div','architecture-chat-message-head');
      msgHead.append(make('h3','','Evo'));
      if (result.answer) {
        const copyReply = button('Copy', async () => {
          try {
            await navigator.clipboard?.writeText(result.answer);
            if (window.EvoCopyFx?.flash) window.EvoCopyFx.flash(copyReply, 'Copied', 'Copy');
            else {
              copyReply.textContent = 'Copied';
              setTimeout(() => { copyReply.textContent = 'Copy'; }, 1400);
            }
          } catch (_) { copyReply.textContent = 'Failed'; }
        }, 'architecture-chat-copy-msg');
        msgHead.append(copyReply);
      }
      const onCite = id => handleCitationClick(turn, id);
      reply.append(msgHead,
        renderMarkdown(result.answer || 'No matching details were found in this repository.', onCite));
      const references = make('div','architecture-chat-links');
      const seenPaths = new Set();
      const citedIds = [...new Set(citations)];
      const citeItems = [];
      for (const id of citedIds) {
        const citeInfo = resolveCitationInfo(result, id);
        if (!citeInfo.path && !citeInfo.nodeIds.length) continue;
        const dedupKey = citeInfo.path ? `${citeInfo.path}:${citeInfo.startLine || ''}` : citeInfo.nodeIds[0];
        if (seenPaths.has(dedupKey) || citeItems.length >= 12) continue;
        seenPaths.add(dedupKey);
        citeItems.push(citeInfo);
      }
      if (citeItems.length) {
        const drawer = make('div', 'architecture-chat-citations-drawer');
        drawer.hidden = true;
        const toggleBtn = button(`View citations (${citeItems.length})`, () => {
          const open = drawer.hidden;
          drawer.hidden = !open;
          toggleBtn.setAttribute('aria-expanded', String(open));
          toggleBtn.textContent = open ? `Hide citations (${citeItems.length})` : `View citations (${citeItems.length})`;
        }, 'architecture-chat-cite-pill-btn');
        toggleBtn.setAttribute('aria-expanded', 'false');
        for (const citeInfo of citeItems) {
          const row = make('div', 'architecture-chat-citation-row');
          if (citeInfo.path) {
            const baseName = citeInfo.path.split(/[\\/]/).pop() || citeInfo.path;
            const locLabel = baseName + (citeInfo.startLine ? ':' + citeInfo.startLine : '');
            const fileBtn = button(locLabel, () => openSourceForCitation(citeInfo, citeInfo.row?.data), 'architecture-chat-cite-pill-btn');
            fileBtn.title = citeInfo.path + (citeInfo.startLine ? ':' + citeInfo.startLine : '');
            row.append(fileBtn);
          } else {
            row.append(make('span', 'small mono', citeInfo.label || citeInfo.id));
          }
          if (typeof scope.openOnDependencyMap === 'function' && (citeInfo.nodeIds.length || citeInfo.path)) {
            row.append(button('Show on Dependency Map', () => scope.openOnDependencyMap(citeInfo), 'text-button small'));
          }
          drawer.append(row);
        }
        references.append(toggleBtn, drawer);
      }
      if (!scope.preliminary && result.status !== 'OUT_OF_SCOPE' && (scope.finding || citedIds.length > 0)) {
        if (scope.openRepair) references.append(button('Open repair workflow', () => scope.openRepair()));
        else if (scope.openRepairDraft) references.append(button('Draft a code change', () => scope.openRepairDraft(turn.question)));
      }
      if (references.childElementCount) reply.append(references);
      log.append(question,reply);
    }

    function renderConversation() {
      log.replaceChildren();
      const hasTurns = session.turns.length > 0;
      exportBtn.hidden = !hasTurns;
      deleteBtn.hidden = !hasTurns;
      if (!hasTurns) {
        const empty = make('article','architecture-chat-welcome');
        empty.append(make('h3','',scope.finding ? 'Finding assistant' : 'Ask anything about this codebase'),
          make('p','muted',scope.finding ? 'Ask about root cause, blast radius, or how to fix this safely.' :
            'Ask naturally about features, modules, files, classes, dependencies, or risks — in English or Vietnamese.'));
        const quickPrompts = scope.finding
          ? [
              ['Explain root cause & impact', 'REPAIR', 'Trace the root cause of this finding in captured source and estimate the blast radius of removing the offending dependency.'],
              ['Minimal safe fix', 'REPAIR', 'Outline the minimal code patch to resolve this finding without breaking callers, and list the tests to run in sandbox verification.']
            ]
          : [
              ['What does this repo do?', 'EXPLORE', prompts.EXPLORE],
              ['Main modules & entrypoints', 'EXPLORE', 'Summarize the main modules, controllers, and key entrypoints in this repository.'],
              ['Risks & hotspots', 'EXPLORE', 'Are there any high-risk hotspots, dependency cycles, or notable architecture issues?']
            ];
        const quickChips = make('div','architecture-chat-quick-chips');
        for (const [chipTitle, chipTask, chipPrompt] of quickPrompts) {
          quickChips.append(button(chipTitle, () => startQuestion(chipTask, chipPrompt), 'chip'));
        }
        empty.append(quickChips);
        log.append(empty);
      }
      session.turns.forEach(appendTurn);
      log.scrollTop = log.scrollHeight;
      renderEvidence(session.turns.at(-1));
    }

    function exportConversation() {
      const lines = ['# Architecture Chat', '', '- Context: `' + (scope.contextLabel || scope.context) + '`', '- Snapshot: `' + (scope.snapshot || scope.graph) + '`', ''];
      for (const t of session.turns) {
        lines.push('## Question', '', t.question, '', '## ' + (t.result?.status || 'Answer'), '', t.result?.answer || '(Evidence only)', '');
        if (t.review?.answer) lines.push('### Reviewer perspective', '', t.review.answer, '');
      }
      const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'architecture-chat-' + (scope.snapshot?.split(':').at(-1)?.slice(0, 8) || 'snapshot') + '.md';
      document.body.append(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      status.textContent = 'Conversation exported.';
    }

    async function deleteConversation() {
      if (pending) return;
      const deletingServerId = session.conversationId;
      if (deletingServerId && serverThreadsAvailable && apiFn) {
        try {
          await apiFn('/conversations/' + encodeURIComponent(deletingServerId), undefined, scope.signal, 'DELETE', 10000);
          serverThreads = serverThreads.filter(t => (t.conversationId || t.id) !== deletingServerId);
          renderThreadsStrip();
        } catch (_) { /* Local cleanup still proceeds cleanly. */ }
      }
      sessions.delete(prefix + active);
      try { localStorage.removeItem(prefix + active); } catch (_) {}
      const remaining = [];
      for (const [k] of sessions) if (k.startsWith(prefix) && k !== activeKey) remaining.push(k.slice(prefix.length));
      try {
        for (let i = 0; i < localStorage.length; i++) {
          const k = localStorage.key(i);
          if (k?.startsWith(prefix)) {
            const id = k.slice(prefix.length);
            if (!remaining.includes(id)) remaining.push(id);
          }
        }
      } catch (_) {}
      if (remaining.length) {
        active = remaining[0];
        session = loadSession(active);
        syncSessionControls();
        save();
        renderThreadsStrip();
        renderConversation();
        status.textContent = 'Conversation deleted.';
      } else {
        reset();
      }
    }

    function reset() {
      save();
      active = newId();
      session = defaults();
      session.updated = Date.now();
      syncSessionControls();
      save();
      renderThreadsStrip();
      status.textContent = 'New chat started.';
      renderConversation();
      input.focus();
    }

    form.addEventListener('submit',async event => {
      event.preventDefault();
      const question = input.value.trim();
      if (pending || !question) return;
      const evidenceOnly = !scope.provider;
      const messages = [];
      let historyBytes = new TextEncoder().encode(question).length;
      const prior = session.turns.filter(turn => turn.result.answer && turn.result.status !== 'OUT_OF_SCOPE').slice(-7);
      for (const turn of prior.reverse()) {
        const pair = [{role:'user',content:turn.question},{role:'assistant',content:shortHistory(turn.result.answer)}];
        const pairBytes = new TextEncoder().encode(JSON.stringify(pair)).length;
        if (historyBytes + pairBytes > 48_000) break;
        messages.unshift(...pair);
        historyBytes += pairBytes;
      }
      messages.push({role:'user',content:question});
      const useAgent = Boolean(!evidenceOnly && scope.agentEnabled);
      pending = new AbortController();
      const request = pending;
      const signal = AbortSignal.any([scope.signal,request.signal]);
      submit.disabled = fresh.disabled = true;
      history.disabled = true;
      input.readOnly = true;
      stop.hidden = false;
      status.textContent = evidenceOnly ? 'Searching codebase…' : 'Thinking…';
      let liveBox = null, liveBody = null, liveStage = null, liveStageLabel = null;
      let streamedText = '', rafScheduled = false;
      const ensureLiveBox = () => {
        if (liveBox) return;
        const emptyWelcome = log.querySelector('.architecture-chat-welcome');
        if (emptyWelcome) emptyWelcome.remove();
        const qEl = make('article','architecture-chat-message architecture-chat-user');
        qEl.append(make('h3','','You'),make('p','architecture-chat-copy',question));
        liveBox = make('article','architecture-chat-message architecture-chat-assistant u453-live-box');
        /* Lucian UX/UI Prompt #453 · MIT License (c) 2026 Seokwoooo · https://lucianlabs.dev/uxui-prompt/#453 */
        liveStage = make('h3','u453-live-head');
        const star = make('span','u453-ic');
        star.setAttribute('aria-hidden','true');
        const starSvg = svgEl('svg', { viewBox: '0 0 24 24' });
        starSvg.append(svgEl('path', { d: 'M12 1.6c.8 5.3 5.1 9.6 10.4 10.4-5.3.8-9.6 5.1-10.4 10.4C11.2 17.1 6.9 12.8 1.6 12 6.9 11.2 11.2 6.9 12 1.6Z' }));
        star.append(starSvg);
        liveStageLabel = make('span','u453-a','Thinking…');
        liveStage.append(star, liveStageLabel);
        liveBody = make('div','architecture-chat-markdown');
        liveBox.append(liveStage,liveBody);
        log.append(qEl,liveBox);
        log.scrollTop = log.scrollHeight;
      };
      const buildQuery = conversationId => ({
        context:scope.context,mode:session.mode || 'EXPLORE',messages,
        ...(conversationId ? {conversationId} : {}),
        ...(scope.job ? {job:scope.job} : {}),
        ...(session.focus?.trim() ? {focus:session.focus.trim()} : {}),
        ...(scope.finding ? {finding:scope.finding} : {}),
        ...(useAgent ? {agentic:true} : {}),
        ...(!evidenceOnly ? {includeSource:true} : {}),
        ...(evidenceOnly ? {evidenceOnly:true} : scope.provider?.remote ? {allowRemote:true} : {})
      });
      const dispatchChat = async activeQuery => {
        if (!evidenceOnly && typeof streamFn === 'function') {
          try {
            return await streamFn(activeQuery, signal, {
              onStage(msg) {
                ensureLiveBox();
                if (liveStageLabel) liveStageLabel.textContent = msg || 'Thinking…';
                else liveStage.textContent = msg || 'Thinking…';
                status.textContent = msg || 'Thinking…';
              },
              onToolStart() {
                ensureLiveBox();
                if (liveStageLabel) liveStageLabel.textContent = 'Checking codebase…';
              },
              onToolComplete() {
                ensureLiveBox();
                if (liveStageLabel) liveStageLabel.textContent = 'Writing reply…';
              },
              onDelta(chunk) {
                if (!chunk) return;
                ensureLiveBox();
                streamedText += chunk;
                if (!rafScheduled) {
                  rafScheduled = true;
                  requestAnimationFrame(() => {
                    rafScheduled = false;
                    if (liveBody) {
                      liveBody.textContent = streamedText;
                      log.scrollTop = log.scrollHeight;
                    }
                  });
                }
              }
            });
          } catch (streamErr) {
            if (signal.aborted || liveBox) throw streamErr;
            return await scope.send(activeQuery,signal);
          }
        }
        return await scope.send(activeQuery,signal);
      };
      try {
        let conversationId = await ensureServerConversation(question, signal);
        let query = buildQuery(conversationId);
        let result;
        try {
          result = await dispatchChat(query);
        } catch (sendErr) {
          if (!signal.aborted && sendErr?.code === 'CONVERSATION_NOT_FOUND' && conversationId) {
            session.conversationId = null;
            save();
            conversationId = await ensureServerConversation(question, signal);
            query = buildQuery(conversationId);
            result = await dispatchChat(query);
          } else {
            throw sendErr;
          }
        }
        if (signal.aborted) return;
        const pin = result?.pin;
        if (!pin || pin.graph !== scope.graph || pin.context !== scope.context || pin.snapshot !== scope.snapshot ||
            ['identity','bundle','report'].some(field => pin.finding?.[field] !== scope.finding?.[field]))
          throw new Error('The reply belongs to a different snapshot, context, or finding.');
        if (result.conversationId && typeof result.conversationId === 'string') {
          session.conversationId = result.conversationId;
        }
        const turn = {question,result};
        session.turns.push(turn);
        if (!session.title && typeof result.conversationTitle === 'string' && result.conversationTitle.trim())
          session.title = result.conversationTitle.trim().slice(0,100);
        session.updated = Date.now();
        input.value = session.draft = '';
        const stored = save();
        renderConversation();
        void refreshServerThreads();

        // Unlock controls immediately BEFORE setting status so input.readOnly is false the instant 'Reply received.' appears
        pending = null;
        if (!scope.signal.aborted) {
          submit.disabled = fresh.disabled = input.readOnly = false;
          history.disabled = false;
          stop.hidden = true;
        }
        if (stored) status.textContent = result.status === 'OUT_OF_SCOPE' ? 'Try a software or codebase question.' : 'Reply received.';
      } catch (error) {
        const stoppedByUser = request.signal.aborted;
        request.abort();
        if (!scope.signal.aborted) {
          if (liveBox) renderConversation();
          status.textContent = stoppedByUser
            ? 'Stopped waiting. The question is ready to retry.'
            : (error?.message || 'Could not complete the chat request. Please retry.');
        }
      } finally {
        pending = null;
        if (!scope.signal.aborted) {
          submit.disabled = fresh.disabled = input.readOnly = false;
          history.disabled = false;
          const restore = document.activeElement === stop;
          stop.hidden = true;
          if (restore) input.focus();
        }
      }
    });

    function shortHistory(answer) {
      if (answer.length <= 32000) return answer;
      return answer.slice(0,31980).replace(/[\uD800-\uDBFF]$/,'') + '\n[Reply excerpt]';
    }
    input.addEventListener('keydown',event => {
      if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
        event.preventDefault();
        if (!pending) form.requestSubmit(submit);
      }
    });
    save();
    renderConversation();
    void refreshServerThreads();
    return node;
  };

  function createView(env, host) {
    const { M, state, $, api, inspect, inspectFinding, inspectDiagnosis, inspectCapturedRepair, loadTab, openCapturedSourceModal, openChatRepairDraft } = host;
    const selected = state.chatFinding;
    const finding = selected?.graph === env.graph && selected.context === env.context ? selected : null;
    const findingRef = finding && { report: finding.report, identity: finding.item.identity, bundle: finding.item.bundleIdentity };
    const seedPrompt = state.chatSeedPrompt || '';
    const seedMode = state.chatSeedMode || '';
    const seedFocus = state.chatSeedFocus || '';
    state.chatSeedPrompt = '';
    state.chatSeedMode = '';
    state.chatSeedFocus = '';
    return window.mountEvoArchitectureChat({
      graph: env.graph, snapshot: env.snapshot, context: env.context, signal: env.signal, api,
      job: state.resultJob?.result?.graph === env.graph ? state.resultJob.id : undefined,
      contextLabel: $('context').selectedOptions[0]?.textContent || env.context,
      provider: state.capabilities.architectureChatProvider, finding: findingRef,
      findingLabel: finding?.item.result?.rule?.id || finding?.item.result?.kind,
      agentEnabled: Boolean(state.capabilities?.architectureAgentEnabled),
      truthTier: state.truthTier,
      preliminary: Boolean(M.isPreliminaryTier?.(state.truthTier)),
      previewMeta: state.previewMeta,
      seedPrompt, seedMode, seedFocus,
      send: (input, signal) => api('/graphs/' + env.graph + '/architecture-chat', input, signal, 'POST', 135000),
      streamEnabled: Boolean(state.capabilities?.architectureChatStreamEnabled),
      clearFinding: () => { state.chatFinding = null; return loadTab('architecture-chat'); },
      openFinding: finding && (() => inspectFinding(finding.item, finding.report, env)),
      openRepairDraft: state.capabilities?.adHocRepairEnabled && typeof openChatRepairDraft === 'function'
        ? question => openChatRepairDraft(env, question) : undefined,
      openRepair: finding && (async () => {
        const args = { identity: finding.item.identity, bundle: finding.item.bundleIdentity, context: env.context };
        const diagnosis = await api('/graphs/' + env.graph + '/reports/' + finding.report + '/diagnosis', { arguments: args }, env.signal);
        if (diagnosis.status !== 'CITATIONS_VALIDATED') return inspectDiagnosis(finding.item, finding.report, env, diagnosis);
        return inspectCapturedRepair(finding.item, finding.report, env, diagnosis);
      }),
      chooseFinding: () => loadTab('policy'),
      probeProvider: state.capabilities.architectureChatProvider
        ? signal => api('/ai/providers/probe', {}, signal, 'POST', 10000)
        : undefined,
      openSource: row => {
        if (row?.path) {
          const startLine = Math.max(1, Number(row.startLine || 1));
          const endLine = row.endLine ? Number(row.endLine) : startLine + 199;
          return openCapturedSourceModal(env.graph, row.path, startLine, endLine, row.highlightLine || startLine);
        }
        if (row?.context && row?.reference) {
          return inspect('Cited source evidence', 'SOURCE EVIDENCE', async signal => {
            const result = await api('/graphs/' + env.graph + '/queries/evidence', {
              request: { ...M.request(row.context), scope: 'ENTITY' }, arguments: { reference: row.reference }
            }, signal);
            const record = result.items.find(item => item.identity === row.reference);
            if (!record) throw new Error('This source evidence is unavailable in the selected snapshot.');
            return { citation: row, record };
          });
        }
        return inspect('Source evidence', 'SOURCE EVIDENCE', row || {});
      },
      openOnDependencyMap: citeInfo => {
        const seed = citeInfo?.nodeIds?.[0] || citeInfo?.path || citeInfo?.label;
        if (!seed) return;
        state.graphFocus = { seed, scope: 'TYPE', context: env.context };
        return loadTab('graph');
      }
    });
  }

  window.EvoArchitectureChat = Object.freeze({
    mount: window.mountEvoArchitectureChat,
    createView,
    resolveCitationInfo,
    hydrateServerTurns,
    builtInStreamChat
  });
})();
