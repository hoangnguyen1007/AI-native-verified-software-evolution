/* Wave 3 Scientific Workbench Extensions — Pure Vanilla JS (UMD for Browser + Node test) */
(() => {
  'use strict';

  const SVG_NS = 'http://www.w3.org/2000/svg';

  const el = (tag, cls, ...children) => {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    for (const c of children) {
      if (c == null || c === false) continue;
      n.append(typeof c === 'string' || typeof c === 'number' || typeof c === 'boolean'
        ? document.createTextNode(String(c))
        : c);
    }
    return n;
  };

  const append = (parent, ...children) => {
    for (const c of children) {
      if (c != null && c !== false) parent.append(c);
    }
    return parent;
  };

  const svgEl = (tag, attrs = {}) => {
    const n = document.createElementNS(SVG_NS, tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (v != null) n.setAttribute(k, String(v));
    }
    return n;
  };

  function graphPath(graphId) {
    return encodeURIComponent(String(graphId ?? '')).replaceAll('%3A', ':');
  }

  function shortSha(sha) {
    const s = String(sha || '').trim();
    if (!s) return '—';
    return s.startsWith('sha256:') ? '#' + s.slice(7, 15) : s.slice(0, 14);
  }

  function csrfHeaders() {
    const tok = typeof window !== 'undefined' ? window.EvoGitHubAuth?.getCsrfToken?.() : '';
    return tok ? { 'X-Evo-CSRF': tok } : {};
  }

  async function apiJson(apiFn, path, body, signal, method) {
    if (typeof apiFn === 'function') {
      return apiFn(path, body, signal, method);
    }
    const resolvedMethod = method || (body === undefined ? 'GET' : 'POST');
    const resp = await fetch('/api/v1' + path, {
      method: resolvedMethod,
      credentials: 'same-origin',
      headers: {
        ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
        ...(resolvedMethod !== 'GET' ? csrfHeaders() : {})
      },
      ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
      signal
    });
    const text = await resp.text();
    const doc = text ? JSON.parse(text) : {};
    if (!resp.ok || doc.error) {
      throw new Error(doc.error?.message || doc.error?.code || ('HTTP ' + resp.status));
    }
    return doc.data ?? doc;
  }

  // -------------------------------------------------------------------------
  // Pure Helpers (Unit-testable under Node without DOM)
  // -------------------------------------------------------------------------

  function formatExposureLabel(region) {
    const truth = String(region?.truth || region?.classification || 'UNKNOWN').toUpperCase();
    const rawRatio = region?.mayExposureRatio;
    const hasRatio = typeof rawRatio === 'number' && Number.isFinite(rawRatio);
    const ratio = hasRatio ? Math.max(0, Math.min(1, rawRatio))
      : truth === 'MUST' ? 1 : truth === 'NEVER' ? 0 : null;
    const exactWorldsStr = region?.validWorldCountExact ? String(region.validWorldCountExact).trim() : '';
    const rawWorlds = region?.validWorldCount ?? region?.totalWorldCount ?? 0;
    const validWorlds = Number(rawWorlds);
    const exceedsSafeInt = exactWorldsStr.length > 15 && (!Number.isSafeInteger(validWorlds) || exactWorldsStr !== String(validWorlds));
    const worldsDisplay = exceedsSafeInt ? exactWorldsStr : String(validWorlds);
    const trueWorlds = Number.isFinite(Number(region?.trueWorldCount))
      ? Number(region.trueWorldCount)
      : (!exceedsSafeInt && ratio != null && validWorlds > 0 ? Math.round(ratio * validWorlds) : null);
    const ratioPct = ratio != null ? Number((ratio * 100).toFixed(1)) : null;
    let label = truth;
    if (truth === 'MAY' && ratioPct != null) {
      label = validWorlds > 0 && trueWorlds != null
        ? `MAY ${ratioPct.toFixed(1)}% — ${trueWorlds}/${validWorlds} valid worlds`
        : (exceedsSafeInt ? `MAY ${ratioPct.toFixed(1)}% (${worldsDisplay} valid worlds)` : `MAY ${ratioPct.toFixed(1)}%`);
    } else if (truth === 'MUST') {
      label = (exceedsSafeInt || validWorlds > 0) ? `MUST 100.0% — ${worldsDisplay}/${worldsDisplay} worlds` : 'MUST (All Valid Worlds)';
    } else if (truth === 'NEVER') {
      label = (exceedsSafeInt || validWorlds > 0) ? `NEVER 0.0% — 0/${worldsDisplay} worlds` : 'NEVER (UNSAT)';
    } else {
      label = 'UNKNOWN (Bounded Residual)';
    }
    const tone = truth === 'MUST' ? 'good' : truth === 'MAY' ? 'warn' : truth === 'NEVER' ? 'bad' : 'neutral';
    return {
      truth,
      ratioPct,
      validWorlds,
      validWorldsExact: exactWorldsStr || (Number.isFinite(validWorlds) ? String(validWorlds) : '0'),
      trueWorlds,
      label,
      tone,
      spelPbLowered: Boolean(region?.spelPbLowered)
    };
  }

  function summarizeProxyTraps(report) {
    const findings = Array.isArray(report?.findings) ? report.findings : [];
    const ruleCounts = { ...(report?.countsByRule || {}) };
    if (!Object.keys(ruleCounts).length && findings.length) {
      for (const f of findings) {
        const id = String(f.ruleId || 'unknown');
        ruleCounts[id] = (ruleCounts[id] || 0) + 1;
      }
    }
    return {
      proxyModeTruth: String(report?.proxyModeTruth || 'MAY_BOTH_MODES'),
      totalFindings: Number(report?.totalFindings ?? findings.length),
      ruleCounts,
      findings
    };
  }

  function summarizeCascadeReport(report) {
    const chains = Array.isArray(report?.cascadeChains) ? report.cascadeChains : [];
    const retryChains = Array.isArray(report?.retryStormChains) ? report.retryStormChains : [];
    const blast = report?.blastRadiusByService && typeof report.blastRadiusByService === 'object'
      ? report.blastRadiusByService
      : {};
    let maxMultiplier = 1;
    const failCloseServices = new Set();
    const failOpenServices = new Set();
    for (const c of chains) {
      const m = Number(c?.cumulativeRetryMultiplier || 1);
      if (Number.isFinite(m) && m > maxMultiplier) maxMultiplier = m;
      const verdict = String(c?.chainVerdict || '').toUpperCase();
      for (const svc of (c?.serviceChain || [])) {
        if (verdict === 'FAIL_CLOSE' || verdict === 'MIXED_PATHS') failCloseServices.add(svc);
        else if (verdict === 'FAIL_OPEN') failOpenServices.add(svc);
      }
    }
    const pairs = Array.isArray(report?.singleHopReport?.pairs) ? report.singleHopReport.pairs : [];
    for (const p of pairs) {
      const verdict = String(p?.aggregateVerdict || '').toUpperCase();
      if (verdict === 'FAIL_OPEN') {
        if (p.inboundService) failOpenServices.add(p.inboundService);
        if (p.outboundService) failOpenServices.add(p.outboundService);
      } else if (verdict === 'FAIL_CLOSE' || verdict === 'MIXED_PATHS') {
        if (p.inboundService) failCloseServices.add(p.inboundService);
        if (p.outboundService) failCloseServices.add(p.outboundService);
      }
    }
    return {
      maxObservedHops: Number(report?.maxObservedHops ?? 0),
      chainCount: chains.length,
      retryStormCount: retryChains.length,
      maxMultiplier,
      failCloseServices: [...failCloseServices],
      failOpenServices: [...failOpenServices],
      criticalChains: chains,
      retryChains,
      blastByService: blast
    };
  }

  function buildFourGateSummary(report) {
    const fg = report?.fourGateEvaluation || {};
    const build = report?.build || report?.sandbox || {};
    const tests = report?.tests || report?.sandbox || {};
    const springStatus = report?.springPreservationStatus || report?.springPreservation?.status || fg.springPreservation?.detail || '';
    const purity = report?.astPurity || {};
    const qmood = report?.qmoodDelta || {};
    const openRewriteVer = report?.provenance?.openRewriteVersion || purity.openRewriteVersion || null;
    const lstVerified = Boolean(report?.provenance?.openRewriteLstVerified ?? purity.openRewriteLstVerified ?? fg.astPurity?.openRewriteLstVerified);

    const g1 = fg.compileAndTests || {
      status: build.executed === false ? 'NOT_RUN' : (build.compiled && Number(tests.failed || 0) === 0 ? 'PASS' : 'FAIL'),
      passed: build.executed !== false && Boolean(build.compiled) && Number(tests.failed || 0) === 0,
      testsRun: tests.run ?? tests.testsRun ?? 0,
      testsFailed: tests.failed ?? tests.testsFailed ?? 0
    };
    const g2 = fg.springPreservation || {
      status: !springStatus ? 'NOT_EVALUATED' : (springStatus === 'DRIFT_DETECTED' ? 'FAIL' : 'PASS'),
      passed: Boolean(springStatus) && springStatus !== 'DRIFT_DETECTED',
      detail: springStatus || 'UNAVAILABLE'
    };
    const g3 = fg.astPurity || {
      status: purity.evaluated === false ? 'NOT_EVALUATED' : (purity.passed === false ? 'FAIL' : 'PASS'),
      passed: purity.passed !== false,
      openRewriteLstVerified: lstVerified
    };
    const g4 = fg.qmoodGuard || {
      status: qmood.evaluated ? (qmood.passed ? 'PASS' : 'FAIL') : 'NOT_EVALUATED',
      passed: Boolean(qmood.passed),
      understandabilityDeltaPercent: qmood.understandabilityDeltaPercent ?? 0
    };

    const rawDelta = Number(g4.understandabilityDeltaPercent ?? qmood.understandabilityDeltaPercent ?? 0);
    const deltaText = Number.isFinite(rawDelta) ? `${rawDelta >= 0 ? '+' : ''}${rawDelta.toFixed(2)}%` : '0.00%';

    return [
      {
        id: 'gate-1-compile-test',
        title: '1. Compile & Test + JaCoCo',
        status: String(g1.status || 'NOT_RUN'),
        tone: g1.status === 'PASS' ? 'pass' : g1.status === 'FAIL' ? 'fail' : 'warn',
        detail: `${Number(g1.testsRun || 0)} tests · ${Number(g1.testsFailed || 0)} failed`
      },
      {
        id: 'gate-2-spring',
        title: '2. Spring Preservation',
        status: String(g2.status || 'NOT_EVALUATED'),
        tone: g2.status === 'PASS' ? 'pass' : g2.status === 'FAIL' ? 'fail' : 'warn',
        detail: String(g2.detail || springStatus || 'No SAT drift')
      },
      {
        id: 'gate-3-ast-purity',
        title: '3. AST Purity Dual-Gate',
        status: String(g3.status || 'PASS'),
        tone: g3.status === 'PASS' ? 'pass' : g3.status === 'FAIL' ? 'fail' : 'warn',
        detail: (lstVerified ? 'OpenRewrite LST ✓' : 'Syntax AST check') + (openRewriteVer ? ` (${openRewriteVer})` : '')
      },
      {
        id: 'gate-4-qmood',
        title: '4. QMOOD Guard >= -2.0%',
        status: String(g4.status || 'NOT_EVALUATED'),
        tone: g4.status === 'PASS' ? 'pass' : g4.status === 'FAIL' ? 'fail' : 'warn',
        detail: `Understandability Δ ${deltaText}`
      }
    ];
  }

  function buildSnapshotGroups(jobs, setups = []) {
    const repoBySetup = new Map();
    for (const s of (Array.isArray(setups) ? setups : [])) {
      if (!s?.id) continue;
      const repoName = typeof s.repository === 'string' ? s.repository
        : (s.name || s.repository?.value || s.id);
      repoBySetup.set(s.id, repoName);
    }
    const groupsMap = new Map();
    const sorted = [...(Array.isArray(jobs) ? jobs : [])]
      .filter(j => j?.result?.graph)
      .sort((a, b) => String(b.submittedAt || '').localeCompare(String(a.submittedAt || '')));
    for (const job of sorted) {
      const setupId = job.setup || 'workspace';
      const repoLabel = repoBySetup.get(setupId) || job.repository || setupId;
      if (!groupsMap.has(repoLabel)) {
        groupsMap.set(repoLabel, { repository: repoLabel, setupId, items: [] });
      }
      const ts = job.submittedAt ? new Date(job.submittedAt).toISOString().replace('T', ' ').slice(0, 16) : 'snapshot';
      const rev = job.revision != null ? `r${job.revision}` : '';
      const rawScore = job.result?.scoreV2 ?? job.result?.score ?? job.result?.architectureScore;
      const scoreVal = rawScore != null ? `Score ${Number(rawScore).toFixed(1)}` : '';
      const cleanRepo = String(repoLabel || '').replace(/\.git$/i, '').replace(/\/+$/, '');
      const parts = cleanRepo.split('/').filter(Boolean);
      const shortRepo = parts.length >= 2 ? parts.slice(-2).join('/') : (parts[0] || setupId);
      groupsMap.get(repoLabel).items.push({
        jobId: job.id,
        setupId,
        repository: repoLabel,
        graph: job.result.graph,
        submittedAt: job.submittedAt || '',
        label: [shortRepo, ts, rev, shortSha(job.result.graph), scoreVal].filter(Boolean).join(' · ')
      });
    }
    return [...groupsMap.values()];
  }

  function extractTrendPoints(jobs) {
    const valid = [...(Array.isArray(jobs) ? jobs : [])]
      .filter(j => j?.result?.graph)
      .sort((a, b) => String(a.submittedAt || '').localeCompare(String(b.submittedAt || '')))
      .slice(-16);
    return valid.map((j, idx) => {
      const scoreRaw = j.result?.scoreV2 ?? j.result?.score ?? j.result?.architectureScore ?? j.score;
      const score = scoreRaw != null && Number.isFinite(Number(scoreRaw)) ? Number(scoreRaw) : null;
      const sccs = Number(j.result?.sccCount ?? j.result?.tangleCount ?? 0);
      const gaps = Number(j.result?.gapCount ?? j.result?.graphGapCount ?? 0);
      const ts = j.submittedAt ? String(j.submittedAt).slice(5, 16).replace('T', ' ') : `#${idx + 1}`;
      return {
        index: idx,
        graph: j.result.graph,
        dateLabel: ts,
        shortLabel: shortSha(j.result.graph),
        score,
        sccs: Number.isFinite(sccs) ? sccs : 0,
        gaps: Number.isFinite(gaps) ? gaps : 0
      };
    });
  }

  function computeTrendGeometry(points, width = 560, height = 160) {
    const padX = 28;
    const padY = 18;
    const innerW = Math.max(10, width - padX * 2);
    const innerH = Math.max(10, height - padY * 2);
    const n = Array.isArray(points) ? points.length : 0;
    const maxGaps = Math.max(1, ...((points || []).map(p => Math.max(p.gaps || 0, p.sccs || 0))));
    const gapCoords = [];
    const scoreCoords = [];
    for (let i = 0; i < n; i++) {
      const x = n <= 1 ? padX + innerW / 2 : padX + (i / (n - 1)) * innerW;
      const p = points[i];
      const gapY = padY + innerH - ((p.gaps || 0) / maxGaps) * innerH;
      gapCoords.push({ x: Number(x.toFixed(1)), y: Number(gapY.toFixed(1)), value: p.gaps || 0, label: p.dateLabel });
      if (p.score != null) {
        const sY = padY + innerH - (Math.max(0, Math.min(100, p.score)) / 100) * innerH;
        scoreCoords.push({ x: Number(x.toFixed(1)), y: Number(sY.toFixed(1)), value: p.score, label: p.dateLabel });
      }
    }
    return {
      width,
      height,
      maxGaps,
      gapPolyline: gapCoords.map(c => `${c.x},${c.y}`).join(' '),
      scorePolyline: scoreCoords.map(c => `${c.x},${c.y}`).join(' '),
      gapCoords,
      scoreCoords
    };
  }

  function buildComposeQueryPayload(form) {
    const sourceNode = { alias: (form?.nodeAlias || 'n').trim() || 'n' };
    if (form?.nodeKind) sourceNode.kind = String(form.nodeKind).trim();
    if (form?.namePattern) sourceNode.namePattern = String(form.namePattern).trim();
    if (form?.trustTier) sourceNode.trustTier = String(form.trustTier).trim();
    const matchNodes = [sourceNode];
    const matchEdges = [];
    if (form?.edgeKind || form?.targetKind) {
      const targetAlias = (form?.targetAlias || 't').trim() || 't';
      const targetNode = { alias: targetAlias };
      if (form?.targetKind) targetNode.kind = String(form.targetKind).trim();
      matchNodes.push(targetNode);
      const edge = {
        from: sourceNode.alias,
        to: targetAlias,
        minHops: Math.max(1, Math.min(4, Number(form?.minHops || 1))),
        maxHops: Math.max(1, Math.min(4, Number(form?.maxHops || 1)))
      };
      if (form?.edgeKind) edge.edgeKinds = [String(form.edgeKind).trim()];
      matchEdges.push(edge);
    }
    const filters = [];
    if (form?.filterField && form?.filterOp) {
      filters.push({
        alias: sourceNode.alias,
        field: String(form.filterField).trim(),
        op: String(form.filterOp).trim(),
        ...(form?.filterValue != null && form.filterValue !== '' ? { value: String(form.filterValue) } : {})
      });
    }
    return {
      matchNodes,
      ...(matchEdges.length ? { matchEdges } : {}),
      ...(filters.length ? { filters } : {}),
      limit: Math.max(1, Math.min(50, Number(form?.limit || 25)))
    };
  }

  function formatTacitQuarantineBadge(unit) {
    const conf = Number(unit?.confidence ?? 0);
    const stale = Boolean(unit?.staleEvidence);
    const kind = String(unit?.sourceKind || 'PASSIVE_GIT_ADR');
    return {
      label: `[ADVISORY_TACIT — UNVERIFIED · c=${conf.toFixed(2)}${stale ? ' · STALE_DECAY' : ''}]`,
      sourceKind: kind,
      stale,
      tone: stale ? 'warn' : conf >= 0.70 ? 'good' : 'neutral'
    };
  }

  // -------------------------------------------------------------------------
  // Upgrade #1: Spring Exposure Heatmap & Proxy Trap Inspector
  // -------------------------------------------------------------------------

  async function renderSpringEnhancements(container, env, apiFn, opts = {}) {
    if (!container || !env?.graph) return;
    const host = el('section', 'evo-w3-panel');
    host.append(el('p', 'small muted', 'Loading Projected #SAT exposure heatmap & AOP/CGLIB proxy trap detector…'));
    container.append(host);

    const openSourceJump = path => {
      if (!path) return;
      if (typeof opts.onOpenSource === 'function') {
        opts.onOpenSource(path.path, path.line || 1);
      } else {
        window.EvoBus?.emit?.('evo:source-open', {
          path: path.path,
          startLine: Math.max(1, (path.line || 1) - 10),
          endLine: (path.line || 1) + 40,
          highlightLine: path.line || 1
        });
      }
    };

    try {
      const [truthRes, trapRes] = await Promise.all([
        apiJson(apiFn, `/graphs/${graphPath(env.graph)}/queries/spring-truth-regions`,
          { ...(env.context ? { context: env.context } : {}), limit: 40 }, env.signal, 'POST').catch(() => null),
        apiJson(apiFn, `/graphs/${graphPath(env.graph)}/queries/spring-proxy-traps`,
          { ...(env.context ? { context: env.context } : {}), limit: 40 }, env.signal, 'POST').catch(() => null)
      ]);
      if (env.signal?.aborted) return;
      host.replaceChildren();

      // 1A: Conditional Exposure Heatmap (#SAT + SpEL PB)
      const truthHead = append(el('div', 'evo-w3-head'),
        el('h3', 'evo-w3-title', 'Conditional Truth Regions & Projected #SAT Exposure Heatmap'),
        append(el('div', 'evo-w3-badges'),
          el('span', 'badge good', `MUST ${truthRes?.summary?.mustCount ?? 0}`),
          el('span', 'badge warn', `MAY ${truthRes?.summary?.mayCount ?? 0}`),
          el('span', 'badge bad', `NEVER ${truthRes?.summary?.neverCount ?? 0}`),
          el('span', 'badge', `UNKNOWN ${truthRes?.summary?.unknownCount ?? 0}`),
          Number(truthRes?.summary?.spelPbLoweredCount || 0) > 0
            ? el('span', 'badge evo-pill-spel', `SpEL PB Lowered: ${truthRes.summary.spelPbLoweredCount}`)
            : null));
      host.append(truthHead);

      const regions = Array.isArray(truthRes?.regions) ? truthRes.regions : [];
      if (!regions.length) {
        host.append(el('p', 'small muted', 'No conditional truth regions emitted in the selected context.'));
      } else {
        for (const r of regions.slice(0, 12)) {
          const info = formatExposureLabel(r);
          const rowCls = info.truth === 'MUST' ? 'is-must' : info.truth === 'MAY' ? 'is-may' : info.truth === 'NEVER' ? 'is-never' : 'is-unknown';
          const row = el('article', 'evo-heatmap-row ' + rowCls);
          const top = append(el('div', 'evo-w3-head'),
            el('strong', '', r.predicate || r.factId || shortSha(r.identity)),
            append(el('div', 'evo-w3-badges'),
              el('span', 'badge ' + (info.tone === 'neutral' ? '' : info.tone), info.label),
              info.spelPbLowered ? el('span', 'badge evo-pill-spel', '2-Sided SpEL PB') : null));
          row.append(top);
          if (info.ratioPct != null) {
            const bar = el('div', 'evo-heatmap-bar');
            const fill = el('div', 'evo-heatmap-fill');
            fill.style.width = `${Math.max(2, Math.min(100, info.ratioPct))}%`;
            bar.append(fill);
            row.append(bar);
          }
          if (r.minimalWitness) {
            const witDetails = el('details');
            witDetails.append(el('summary', 'small muted', 'Minimal SAT Witness (' + String(r.minimalWitness.expected || 'TRUE') + ')'));
            witDetails.append(el('pre', 'small', JSON.stringify(r.minimalWitness.assignment || r.minimalWitness, null, 2)));
            row.append(witDetails);
          }
          host.append(row);
        }
      }

      // 1B: AOP / CGLIB / JDK Dynamic Proxy Trap Inspector
      const traps = summarizeProxyTraps(trapRes);
      const trapSection = el('div', 'evo-w3-panel');
      trapSection.append(append(el('div', 'evo-w3-head'),
        el('h3', 'evo-w3-title', 'Variability-Aware Spring Proxy Trap Inspector'),
        append(el('div', 'evo-w3-badges'),
          el('span', 'badge', 'ProxyModeTruth: ' + traps.proxyModeTruth),
          el('span', 'badge ' + (traps.totalFindings > 0 ? 'bad' : 'good'), `${traps.totalFindings} trap(s)`))));

      if (!traps.findings.length) {
        trapSection.append(el('p', 'small muted', 'No Spring AOP self-invocation bypass, CGLIB private/final trap, or JDK proxy type trap detected.'));
      } else {
        for (const f of traps.findings.slice(0, 15)) {
          const cardNode = el('article', 'evo-trap-item');
          const locLabel = f.sourceFile ? `${f.sourceFile}:${f.line || 1}` : (f.beanClassFqn || 'bean');
          const jumpBtn = f.sourceFile
            ? el('button', 'text-button small', locLabel)
            : el('span', 'small muted', locLabel);
          if (f.sourceFile) {
            jumpBtn.type = 'button';
            jumpBtn.addEventListener('click', () => openSourceJump({ path: f.sourceFile, line: f.line || 1 }));
          }
          cardNode.append(
            append(el('div', 'evo-w3-head'),
              el('strong', '', `${f.ruleId || 'proxy-trap'} · ${f.beanClassFqn || ''}.${f.targetMethod || ''}`),
              append(el('div', 'evo-w3-badges'), el('span', 'badge bad', f.severity || 'HIGH'), jumpBtn)),
            el('p', 'small', f.message || `Caller ${f.callerMethod || ''} -> ${f.targetMethod || ''}`),
            Array.isArray(f.triggers) && f.triggers.length
              ? el('span', 'small muted', 'Triggers: ' + f.triggers.join(', '))
              : null
          );
          trapSection.append(cardNode);
        }
      }
      host.append(trapSection);
    } catch (err) {
      if (!env.signal?.aborted) {
        host.replaceChildren(el('p', 'small muted', 'Wave 3 Spring panels unavailable: ' + err.message));
      }
    }
  }

  // -------------------------------------------------------------------------
  // Upgrade #2: Fail-Close Cascade & Retry Storm + Runtime Drift Drawer
  // -------------------------------------------------------------------------

  function renderGraphCascadeAndDriftDrawer(env, apiFn, overlayApi) {
    const details = el('details', 'evo-w3-drawer');
    details.append(el('summary', '', 'Fail-Close Cascade & Retry Storm Simulator + Runtime Drift Overlay (Quarantined)'));

    const controls = el('div', 'evo-compose-builder-row');
    const depthInput = el('input');
    depthInput.type = 'range';
    depthInput.min = '1';
    depthInput.max = '8';
    depthInput.value = '4';
    depthInput.setAttribute('aria-label', 'Max cascade hops');
    const depthReadout = el('span', 'badge', 'depth=4');
    depthInput.addEventListener('input', () => { depthReadout.textContent = 'depth=' + depthInput.value; });

    const seedInput = el('input');
    seedInput.type = 'search';
    seedInput.placeholder = 'Optional seed service filter';
    seedInput.setAttribute('aria-label', 'Seed service filter');

    const runCascadeBtn = el('button', 'button primary', 'Simulate Cascade');
    runCascadeBtn.type = 'button';
    const clearBtn = el('button', 'button subtle', 'Clear Overlays');
    clearBtn.type = 'button';

    const cascadeOut = el('div', 'small');
    runCascadeBtn.addEventListener('click', async () => {
      runCascadeBtn.disabled = true;
      cascadeOut.textContent = 'Analyzing transitive Fail-Close chains & retry storms…';
      try {
        const res = await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/queries/fail-close-cascade`, {
          maxHops: Number(depthInput.value || 4),
          ...(seedInput.value.trim() ? { seedService: seedInput.value.trim() } : {})
        }, env.signal, 'POST');
        const summary = summarizeCascadeReport(res);
        overlayApi?.applyCascadeHighlight?.(res);
        cascadeOut.replaceChildren(
          append(el('div', 'evo-w3-badges'),
            el('span', 'badge bad', `Fail-Close/Mixed chains: ${summary.chainCount}`),
            el('span', 'badge warn', `Retry Storms: ${summary.retryStormCount} (max ${summary.maxMultiplier}×)`),
            el('span', 'badge', `Max observed hops: ${summary.maxObservedHops}`),
            el('span', 'badge', `Single-hop Fail-Open services: ${summary.failOpenServices.length}`)),
          ...summary.criticalChains.slice(0, 6).map(c =>
            el('div', 'evo-w3-card', `${(c.serviceChain || []).join(' → ')} · ${c.chainVerdict} (${c.cumulativeRetryMultiplier || 1}×)`))
        );
      } catch (err) {
        cascadeOut.textContent = 'Cascade simulation unavailable: ' + err.message;
      } finally {
        runCascadeBtn.disabled = false;
      }
    });

    clearBtn.addEventListener('click', () => {
      overlayApi?.clearWave3Overlays?.();
      cascadeOut.textContent = 'Cleared graph overlays.';
    });

    controls.append(depthInput, depthReadout, seedInput, runCascadeBtn, clearBtn);

    // Runtime Drift panel
    const driftBox = el('div', 'evo-w3-panel');
    const formatSel = el('select');
    for (const [val, lbl] of [
      ['', 'Auto-detect format'],
      ['OTEL_SERVICE_MAP_JSON', 'OTel Service Map JSON'],
      ['ACTUATOR_JSON', 'Spring Actuator JSON'],
      ['PROMETHEUS_TEXT', 'Prometheus Metrics Text'],
      ['RIPPLE_CSV', 'Ripple post.csv (src,dst)']
    ]) {
      formatSel.append(new Option(lbl, val));
    }
    const payloadInput = el('textarea', 'evo-w3-textarea');
    payloadInput.placeholder = 'Paste OTel JSON, Spring Actuator JSON, Prometheus metrics, or Ripple src,dst CSV…';
    const driftBtn = el('button', 'button', 'Diff Runtime vs Static Graph');
    driftBtn.type = 'button';
    const driftOut = el('div');

    driftBtn.addEventListener('click', async () => {
      if (!payloadInput.value.trim()) {
        driftOut.replaceChildren(el('p', 'small muted', 'Paste exported telemetry first (read-only diff).'));
        return;
      }
      driftBtn.disabled = true;
      driftOut.replaceChildren(el('p', 'small muted', 'Computing quarantined static-vs-runtime drift…'));
      try {
        const res = await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/runtime-drift`, {
          payload: payloadInput.value,
          ...(formatSel.value ? { format: formatSel.value } : {})
        }, env.signal, 'POST');
        overlayApi?.applyRuntimeDriftOverlay?.(res);
        const counts = res.countsByClassification || {};
        driftOut.replaceChildren(
          el('div', 'evo-quarantine-banner',
            `QUARANTINED (${res.trust || 'RUNTIME_OBSERVED'} / ${res.canonicalTrustTier || 'ADVISORY_UNVERIFIED'} · canonicalLeakage=${res.canonicalLeakage ?? 0})`),
          append(el('div', 'evo-w3-badges'),
            el('span', 'badge', `Format: ${res.inputFormat}`),
            el('span', 'badge warn', `Shadow Runtime: ${counts.SHADOW_RUNTIME_DEPENDENCY ?? 0}`),
            el('span', 'badge', `Unexercised Static: ${counts.UNEXERCISED_STATIC_PATH ?? 0}`),
            el('span', 'badge good', `Concordant: ${counts.CONCORDANT_RUNTIME_EDGE ?? 0}`)),
          ...(res.findings || []).slice(0, 8).map(f =>
            el('div', 'evo-w3-card', `${f.classification}: ${f.source} → ${f.target}`))
        );
      } catch (err) {
        driftOut.replaceChildren(el('p', 'small muted', 'Runtime drift diff failed: ' + err.message));
      } finally {
        driftBtn.disabled = false;
      }
    });

    driftBox.append(
      append(el('div', 'evo-compose-builder-row'), formatSel, driftBtn),
      payloadInput,
      driftOut
    );

    details.append(controls, cascadeOut, driftBox);
    return details;
  }

  // -------------------------------------------------------------------------
  // Upgrade #3: 4-Gate Certification Grid & PreEditConfigGate Banner
  // -------------------------------------------------------------------------

  function renderFourGateGrid(report) {
    const gates = buildFourGateSummary(report);
    const grid = el('div', 'evo-4gate-grid');
    for (const g of gates) {
      const tile = el('article', `evo-4gate-tile is-${g.tone}`);
      tile.append(
        append(el('div', 'evo-w3-head'),
          el('strong', 'small', g.title),
          el('span', 'badge ' + (g.tone === 'pass' ? 'good' : g.tone === 'fail' ? 'bad' : 'warn'), g.status)),
        el('span', 'small muted', g.detail)
      );
      grid.append(tile);
    }
    return grid;
  }

  function renderPreEditConfigGateWidget(env, apiFn, defaultPrompt, initialGate) {
    const wrap = el('div', 'evo-w3-panel');
    const promptInput = el('input');
    promptInput.type = 'text';
    promptInput.value = defaultPrompt || '';
    promptInput.placeholder = 'Describe fix task to check PreEditConfigGate before code editing…';
    promptInput.setAttribute('aria-label', 'Pre-Edit Config Gate prompt');
    const runBtn = el('button', 'button subtle', 'Check Config-Only Resolution');
    runBtn.type = 'button';
    const bannerHost = el('div');

    const renderResult = res => {
      bannerHost.replaceChildren();
      if (!res) return;
      if (res.decision === 'CONFIG_ONLY_RESOLUTION' || res.blocksCodePatch) {
        const banner = el('div', 'evo-config-gate-banner');
        banner.append(
          append(el('div', 'evo-w3-badges'),
            el('strong', '', 'CONFIG_ONLY_RESOLUTION (Code Edit Blocked by PreEditConfigGate)'),
            el('span', 'badge warn', 'Edit Bias Prevented')),
          el('p', 'small', res.summary || 'Task resolves cleanly via existing configuration property/profile.'),
          res.recommendedAction ? el('p', 'small', 'Recommended config change: ' + res.recommendedAction) : null,
          ...(res.matches || []).slice(0, 4).map(m =>
            el('div', 'small muted', `${m.configKey} = ${m.currentValue || '—'} @ ${m.fileLine || m.filePath}`))
        );
        bannerHost.append(banner);
      } else {
        bannerHost.append(el('p', 'small muted', `PreEditConfigGate: ${res.decision || 'ALLOW_CODE_EDIT'} — ${res.summary || 'No config-only bypass matched.'}`));
      }
    };

    if (initialGate) renderResult(initialGate);

    runBtn.addEventListener('click', async () => {
      if (!promptInput.value.trim()) return;
      runBtn.disabled = true;
      bannerHost.replaceChildren(el('p', 'small muted', 'Checking configuration & Spring profiles…'));
      try {
        const res = await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/queries/pre-edit-config-gate`, {
          context: env.context,
          taskPrompt: promptInput.value.trim()
        }, env.signal, 'POST');
        renderResult(res);
      } catch (err) {
        bannerHost.replaceChildren(el('p', 'small muted', 'PreEditConfigGate unavailable: ' + err.message));
      } finally {
        runBtn.disabled = false;
      }
    });

    wrap.append(
      append(el('div', 'evo-compose-builder-row'), promptInput, runBtn),
      bannerHost
    );
    return wrap;
  }

  // -------------------------------------------------------------------------
  // Upgrade #4: Offline Pure-SVG Multi-Snapshot Trend Chart
  // -------------------------------------------------------------------------

  function renderArchitectureTrendCard(jobs, repoName = '') {
    const points = extractTrendPoints(jobs);
    const cardNode = el('section', 'evo-trend-card');
    const cleanRepo = String(repoName || '').trim().replace(/\.git$/i, '').replace(/\/+$/, '');
    const parts = cleanRepo.split('/').filter(Boolean);
    const shortRepo = parts.length >= 2 ? parts.slice(-2).join('/') : (parts[0] || cleanRepo);
    cardNode.append(
      append(el('div', 'evo-w3-head'),
        el('h3', 'evo-w3-title', 'Multi-Snapshot Architecture Trend (Offline SVG)'),
        el('span', 'badge', shortRepo ? `${shortRepo} · ${points.length} snapshot(s)` : `${points.length} snapshot(s)`))
    );
    if (!points.length) {
      cardNode.append(el('p', 'small muted', 'Run at least 2 analyses on this workspace to visualize Score v2 & CapabilityGap trajectories.'));
      return cardNode;
    }
    const geom = computeTrendGeometry(points, 560, 148);
    const svg = svgEl('svg', { viewBox: `0 0 ${geom.width} ${geom.height}`, class: 'evo-trend-svg', role: 'img', 'aria-label': 'Snapshot capability gaps and health score trend' });
    svg.append(svgEl('line', { x1: 28, y1: geom.height - 18, x2: geom.width - 28, y2: geom.height - 18, stroke: 'currentColor', 'stroke-opacity': '0.2' }));
    if (geom.gapCoords.length >= 2) {
      svg.append(svgEl('polyline', { fill: 'none', stroke: '#f59e0b', 'stroke-width': '2', points: geom.gapPolyline }));
    }
    if (geom.scoreCoords.length >= 2) {
      svg.append(svgEl('polyline', { fill: 'none', stroke: '#22c55e', 'stroke-width': '2.4', points: geom.scorePolyline }));
    }
    for (const pt of geom.gapCoords) {
      const c = svgEl('circle', { cx: pt.x, cy: pt.y, r: '3.5', fill: '#f59e0b' });
      c.append(svgEl('title'));
      c.firstChild.textContent = `${pt.label}: ${pt.value} gaps`;
      svg.append(c);
    }
    for (const pt of geom.scoreCoords) {
      const c = svgEl('circle', { cx: pt.x, cy: pt.y, r: '4', fill: '#22c55e' });
      c.append(svgEl('title'));
      c.firstChild.textContent = `${pt.label}: Score v2 ${pt.value}`;
      svg.append(c);
    }
    cardNode.append(svg,
      append(el('div', 'evo-w3-badges'),
        el('span', 'small muted', 'Green = Health Score v2 (0–100)'),
        el('span', 'small muted', `Amber = Capability Gaps (max ${geom.maxGaps})`)));
    return cardNode;
  }

  // -------------------------------------------------------------------------
  // Upgrade #5: Interactive GraphComposeQuery Builder & TacitMemoryStore Manager
  // -------------------------------------------------------------------------

  function renderComposeBuilderView(env, apiFn, onInspectEntity) {
    const root = el('section', 'evo-w3-panel');
    root.append(append(el('div', 'evo-w3-head'),
      el('h2', 'evo-w3-title', 'Interactive Compositional Graph Query Builder (GraphComposeQuery)'),
      el('span', 'badge', 'Pointer-Indexed · Bounded 1..4 Hops · Zero Cypher Drift')));

    const schemaLine = el('p', 'small muted', 'Loading live graph schema…');
    const kindSel = el('select');
    const targetKindSel = el('select');
    const edgeSel = el('select');
    for (const sel of [kindSel, targetKindSel, edgeSel]) sel.append(new Option('(Any)', ''));

    const patInput = el('input');
    patInput.type = 'search';
    patInput.placeholder = 'Optional name pattern (e.g. *Service*)';
    const hopsInput = el('input');
    hopsInput.type = 'number';
    hopsInput.min = '1';
    hopsInput.max = '4';
    hopsInput.value = '1';
    const runBtn = el('button', 'button primary', 'Execute Typed AST Query');
    runBtn.type = 'button';

    const previewPre = el('pre', 'evo-w3-textarea');
    const resultsBox = el('div');

    const syncJsonPreview = () => {
      const q = buildComposeQueryPayload({
        nodeAlias: 'n',
        nodeKind: kindSel.value,
        namePattern: patInput.value,
        targetAlias: 't',
        targetKind: targetKindSel.value,
        edgeKind: edgeSel.value,
        minHops: 1,
        maxHops: Number(hopsInput.value || 1),
        limit: 25
      });
      previewPre.textContent = JSON.stringify(q, null, 2);
      return q;
    };

    for (const ctl of [kindSel, targetKindSel, edgeSel, patInput, hopsInput]) {
      ctl.addEventListener('change', syncJsonPreview);
      ctl.addEventListener('input', syncJsonPreview);
    }

    apiJson(apiFn, `/graphs/${graphPath(env.graph)}/schema`, undefined, env.signal, 'GET')
      .then(schema => {
        const nk = Array.isArray(schema?.nodeKinds) ? schema.nodeKinds : [];
        const ek = Array.isArray(schema?.edgeKinds) ? schema.edgeKinds : [];
        for (const item of nk) {
          const k = typeof item === 'string' ? item : item.kind;
          if (!k) continue;
          kindSel.append(new Option(k, k));
          targetKindSel.append(new Option(k, k));
        }
        for (const item of ek) {
          const k = typeof item === 'string' ? item : item.kind;
          if (!k) continue;
          edgeSel.append(new Option(k, k));
        }
        schemaLine.textContent = `Loaded live schema: ${nk.length} node kinds, ${ek.length} edge kinds.`;
        syncJsonPreview();
      })
      .catch(err => { schemaLine.textContent = 'Schema unavailable: ' + err.message; syncJsonPreview(); });

    runBtn.addEventListener('click', async () => {
      const payload = syncJsonPreview();
      if (env.context) payload.context = env.context;
      runBtn.disabled = true;
      resultsBox.replaceChildren(el('p', 'small muted', 'Executing bounded BFS over canonical graph…'));
      try {
        const res = await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/queries/compose`, payload, env.signal, 'POST');
        const rows = Array.isArray(res?.rows) ? res.rows : (Array.isArray(res?.matches) ? res.matches : []);
        resultsBox.replaceChildren(
          el('p', 'small muted', `Matched ${rows.length} record(s) · truncated=${Boolean(res?.truncated)}`),
          ...rows.slice(0, 25).map(r => {
            const cardRow = el('div', 'evo-w3-card');
            const ptr = r.pointerRef || '';
            const labelText = r.fqn || r.id || JSON.stringify(r);
            const inspectBtn = r.id && typeof onInspectEntity === 'function'
              ? el('button', 'text-button small', 'Inspect Node')
              : null;
            if (inspectBtn) {
              inspectBtn.type = 'button';
              inspectBtn.addEventListener('click', () => onInspectEntity({ identity: r.id, kind: r.kind || 'TYPE' }));
            }
            cardRow.append(
              append(el('div', 'evo-w3-head'), el('strong', 'small', labelText), inspectBtn),
              el('span', 'small muted', `${r.kind || ''} · ${r.trustTier || ''} ${ptr ? '· ' + ptr : ''}`)
            );
            return cardRow;
          })
        );
      } catch (err) {
        resultsBox.replaceChildren(el('p', 'small muted', 'Compose query failed: ' + err.message));
      } finally {
        runBtn.disabled = false;
      }
    });

    syncJsonPreview();
    root.append(
      schemaLine,
      append(el('div', 'evo-compose-builder-row'),
        el('span', 'small muted', 'Node'), kindSel, patInput,
        el('span', 'small muted', 'Edge'), edgeSel,
        el('span', 'small muted', 'Target'), targetKindSel,
        el('span', 'small muted', 'Hops'), hopsInput, runBtn),
      append(el('details', 'evo-w3-drawer'), el('summary', '', 'Generated JSON AST'), previewPre),
      resultsBox
    );
    return root;
  }

  function renderTacitMemoryManagerView(env, apiFn) {
    const root = el('section', 'evo-w3-panel');
    root.append(
      append(el('div', 'evo-w3-head'),
        el('h2', 'evo-w3-title', 'Quarantined Procedural Tacit Memory Store (PRAXIS)'),
        el('span', 'badge warn', 'ADVISORY_TACIT · canonicalLeakage = 0')),
      el('div', 'evo-quarantine-banner',
        'Strictly quarantined inside dedicated SQLite storage (${EVO_STATE_DIR}/tacit-memory.db). Unverified free-form LLM guesses are rejected; passive ADR records are capped at c <= 0.65 (below 0.70 threshold) and never mutate canonical KnowledgeGraph digests, Leiden clusters, or Score v2.')
    );

    const statusLine = el('p', 'small muted', 'Loading quarantined tacit units…');
    const listBox = el('div');

    // Ingest Form
    const entIn = el('input'); entIn.placeholder = 'SKG Entity ID (e.g. com.acme.OrderService)';
    const trigIn = el('input'); trigIn.placeholder = 'Trigger phrase';
    const contIn = el('input'); contIn.placeholder = 'Actionable lesson / procedural rule (secrets auto-redacted)';
    const kindSel = el('select');
    kindSel.append(new Option('PASSIVE_GIT_ADR (c <= 0.65)', 'PASSIVE_GIT_ADR'),
      new Option('SANDBOX_DIFF_VERIFIED', 'SANDBOX_DIFF_VERIFIED'));
    const addBtn = el('button', 'button primary', 'Ingest Tacit Unit');
    addBtn.type = 'button';

    // Interaction-Triggered Probe (Eq. 9)
    const probeIn = el('input'); probeIn.placeholder = 'Entity ID or path for Eq.9 interaction probe';
    const probeBtn = el('button', 'button subtle', 'Test Interaction Injection (Eq. 9)');
    probeBtn.type = 'button';
    const probeOut = el('div');

    async function refreshList() {
      try {
        const res = await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/tacit-memory`, undefined, env.signal, 'GET');
        const units = Array.isArray(res?.units) ? res.units : [];
        statusLine.textContent = res?.enabled === false
          ? 'Persistent TacitMemoryStore is disabled on this server instance.'
          : `${units.length} quarantined tacit unit(s) · canonicalTrustTier=${res?.canonicalTrustTier || 'ADVISORY_UNVERIFIED'}`;
        listBox.replaceChildren();
        for (const u of units) {
          const b = formatTacitQuarantineBadge(u);
          const row = el('article', 'evo-tacit-row' + (b.stale ? ' is-stale' : ''));
          const passBtn = el('button', 'button subtle', 'Verify RESOLVED (β=0.8)');
          passBtn.type = 'button';
          passBtn.addEventListener('click', async () => {
            passBtn.disabled = true;
            try {
              await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/tacit-memory`,
                { action: 'verify', unitId: u.unitId, resolved: true }, env.signal, 'POST');
              await refreshList();
            } catch (err) {
              statusLine.textContent = 'Verify failed: ' + (err?.message || 'request error');
            } finally {
              passBtn.disabled = false;
            }
          });
          const delBtn = el('button', 'button subtle', 'Delete');
          delBtn.type = 'button';
          delBtn.addEventListener('click', async () => {
            delBtn.disabled = true;
            try {
              await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/tacit-memory/${encodeURIComponent(u.unitId)}`,
                undefined, env.signal, 'DELETE');
              await refreshList();
            } catch (err) {
              statusLine.textContent = 'Delete failed: ' + (err?.message || 'request error');
            } finally {
              delBtn.disabled = false;
            }
          });
          row.append(
            append(el('div', 'evo-w3-head'),
              el('strong', 'small', `${u.skgEntityId} · trigger: "${u.trigger}"`),
              el('span', 'badge ' + (b.tone === 'neutral' ? '' : b.tone), b.label)),
            el('p', 'small', u.content),
            append(el('div', 'evo-compose-builder-row'), passBtn, delBtn)
          );
          listBox.append(row);
        }
      } catch (err) {
        statusLine.textContent = 'Tacit memory unavailable: ' + err.message;
      }
    }

    addBtn.addEventListener('click', async () => {
      if (!entIn.value.trim() || !trigIn.value.trim() || !contIn.value.trim()) return;
      addBtn.disabled = true;
      try {
        await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/tacit-memory`, {
          action: 'ingest',
          skgEntityId: entIn.value.trim(),
          trigger: trigIn.value.trim(),
          content: contIn.value.trim(),
          sourceKind: kindSel.value,
          confidence: kindSel.value === 'SANDBOX_DIFF_VERIFIED' ? 0.80 : 0.65
        }, env.signal, 'POST');
        trigIn.value = '';
        contIn.value = '';
        await refreshList();
      } catch (err) {
        statusLine.textContent = 'Ingest failed: ' + err.message;
      } finally {
        addBtn.disabled = false;
      }
    });

    probeBtn.addEventListener('click', async () => {
      if (!probeIn.value.trim()) return;
      probeBtn.disabled = true;
      try {
        const res = await apiJson(apiFn, `/graphs/${graphPath(env.graph)}/queries/tacit-memory-interaction`, {
          entityIds: [probeIn.value.trim()]
        }, env.signal, 'POST');
        probeOut.replaceChildren(
          el('p', 'small muted', `Injected above threshold (${res.threshold ?? 0.70}): ${res.annotationCount ?? 0} annotation(s)`),
          res.compactSummary ? el('pre', 'evo-w3-textarea', res.compactSummary) : null
        );
      } catch (err) {
        probeOut.replaceChildren(el('p', 'small muted', 'Probe failed: ' + err.message));
      } finally {
        probeBtn.disabled = false;
      }
    });

    root.append(
      append(el('div', 'evo-compose-builder-row'), entIn, trigIn, contIn, kindSel, addBtn),
      statusLine,
      listBox,
      append(el('div', 'evo-compose-builder-row'), probeIn, probeBtn),
      probeOut
    );
    void refreshList();
    return root;
  }

  const api = Object.freeze({
    graphPath,
    formatExposureLabel,
    summarizeProxyTraps,
    summarizeCascadeReport,
    buildFourGateSummary,
    buildSnapshotGroups,
    extractTrendPoints,
    computeTrendGeometry,
    buildComposeQueryPayload,
    formatTacitQuarantineBadge,
    renderSpringEnhancements,
    renderGraphCascadeAndDriftDrawer,
    renderFourGateGrid,
    renderPreEditConfigGateWidget,
    renderArchitectureTrendCard,
    renderComposeBuilderView,
    renderTacitMemoryManagerView
  });

  if (typeof window !== 'undefined') window.EvoWave3 = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})();
