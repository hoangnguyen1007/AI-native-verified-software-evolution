(() => {
  'use strict';

  const TABLEAU_10 = [
    '#4E79A7', '#F28E2B', '#E15759', '#76B7B2', '#59A14F',
    '#EDC948', '#B07AA1', '#FF9DA7', '#9C755F', '#BAB0AC'
  ];

  function escapeHtml(s) {
    return String(s ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function shortLabel(rawLabel, kind) {
    const text = String(rawLabel || '').trim();
    if (!text) return 'unknown';
    if (kind === 'PACKAGE' || kind === 'MODULE' || kind === 'COMMUNITY_SUPER_NODE') return text;
    const dot = text.lastIndexOf('.');
    if (dot >= 0 && dot + 1 < text.length && !text.includes(' ')) {
      return text.slice(dot + 1);
    }
    return text;
  }

  function inferCommunity(item, compoundLabels) {
    const props = item.properties || {};
    if (props.communityName) return String(props.communityName);
    if (item.communityName) return String(item.communityName);
    if (props.communityId != null) return 'Community ' + props.communityId;
    if (item.communityId != null) return 'Community ' + item.communityId;
    if (item.parent && compoundLabels.has(item.parent)) {
      return compoundLabels.get(item.parent);
    }
    if (item.parent) {
      return String(item.parent).replace(/^compound:(community|module|package):/, '');
    }
    const label = String(item.label || item.qualifiedName || item.id || '');
    const dot = label.lastIndexOf('.');
    if (dot > 0 && !label.includes(' ') && !label.startsWith('sha256:')) {
      const pkg = label.slice(0, dot);
      const parts = pkg.split('.');
      return parts.length > 3 ? parts.slice(-2).join('.') : pkg;
    }
    if (item.kind) return String(item.kind);
    return 'General';
  }

  function seedFermatPositions(nodes) {
    // Group by community first so Fermat spiral starts nodes in loose community sectors
    const ordered = [...nodes].sort((a, b) =>
      String(a.community_name).localeCompare(String(b.community_name))
      || b.degree - a.degree
      || String(a.id).localeCompare(String(b.id))
    );
    ordered.forEach((n, i) => {
      const angle = i * 2.399963229728653; // golden angle
      const radius = 34 * Math.sqrt(i + 1);
      if (!Number.isFinite(n.x) || !Number.isFinite(n.y)) {
        n.x = radius * Math.cos(angle);
        n.y = radius * Math.sin(angle);
      }
      n.vx = 0;
      n.vy = 0;
    });
  }

  function convexHull(pts) {
    const p = pts.slice().sort((a, b) => (a.x - b.x) || (a.y - b.y));
    if (p.length < 3) return p;
    const cross = (o, a, b) => (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
    const build = seq => {
      const out = [];
      for (const q of seq) {
        while (out.length >= 2 && cross(out[out.length - 2], out[out.length - 1], q) <= 0) out.pop();
        out.push(q);
      }
      out.pop();
      return out;
    };
    const hull = build(p).concat(build(p.slice().reverse()));
    return hull.length >= 3 ? hull : p;
  }

  function filterSearchMatches(nodes, query, limit = 20) {
    const q = String(query || '').toLowerCase().trim();
    if (!q) return [];
    const matches = [];
    for (const n of nodes) {
      if (String(n.label || '').toLowerCase().includes(q)
          || String(n.fullLabel || '').toLowerCase().includes(q)
          || String(n.community_name || '').toLowerCase().includes(q)) {
        matches.push(n);
      }
    }
    matches.sort((a, b) => {
      const aExact = a.label.toLowerCase().startsWith(q) ? 0 : 1;
      const bExact = b.label.toLowerCase().startsWith(q) ? 0 : 1;
      if (aExact !== bExact) return aExact - bExact;
      return b.degree - a.degree || a.label.localeCompare(b.label);
    });
    return matches.slice(0, limit);
  }

  function buildExplorerModel(raw) {
    const rawNodes = Array.isArray(raw?.nodes) ? raw.nodes
      : (Array.isArray(raw?.elements?.nodes) ? raw.elements.nodes.map(n => n?.data || n).filter(Boolean) : []);
    const rawEdges = Array.isArray(raw?.edges) ? raw.edges
      : (Array.isArray(raw?.elements?.edges) ? raw.elements.edges.map(e => e?.data || e).filter(Boolean) : []);

    const compoundLabels = new Map();
    const concreteRaw = [];
    for (const n of rawNodes) {
      if (!n || n.id == null) continue;
      const id = String(n.id);
      if (id.startsWith('compound:')) {
        compoundLabels.set(id, String(n.label || id.replace(/^compound:(community|module|package):/, '')));
      } else {
        concreteRaw.push(n);
      }
    }

    const nodeIds = new Set(concreteRaw.map(n => String(n.id)));
    const degreeMap = new Map();
    const cleanEdges = [];
    rawEdges.forEach((e, idx) => {
      if (!e || e.source == null || e.target == null) return;
      const src = String(e.source);
      const tgt = String(e.target);
      if (!nodeIds.has(src) || !nodeIds.has(tgt)) return;
      degreeMap.set(src, (degreeMap.get(src) || 0) + 1);
      degreeMap.set(tgt, (degreeMap.get(tgt) || 0) + 1);
      const classification = String(e.classification || e.properties?.classification || '').toUpperCase();
      cleanEdges.push({
        id: String(e.id || `edge:${src}->${tgt}:${idx}`),
        from: src,
        to: tgt,
        kind: String(e.kind || e.label || 'depends_on'),
        classification,
        dashes: classification === 'MAY' || classification === 'UNKNOWN',
        inCycle: Boolean(e.inCycle || e.isCycle),
        isBridge: Boolean(e.isBridge || e.properties?.isBridge),
        weight: Number(e.weight || 1),
        title: String(e.kind || e.label || classification || '')
      });
    });

    const commGroups = new Map();
    const prelimNodes = concreteRaw.map(n => {
      const id = String(n.id);
      const fullLabel = String(n.fullLabel || n.qualifiedName || n.label || id);
      const label = shortLabel(n.label || fullLabel, n.kind);
      const commName = inferCommunity(n, compoundLabels);
      const degree = degreeMap.get(id) || 0;
      const entry = {
        id,
        label,
        fullLabel,
        kind: String(n.kind || 'NODE'),
        origin: String(n.origin || ''),
        trustTier: String(n.trustTier || n.properties?.trustTier || ''),
        sourceFile: String(n.sourceFile || n.path || n.properties?.sourceFile || n.properties?.path || ''),
        community_name: commName,
        memberCount: n.properties?.memberCount ?? n.memberCount ?? null,
        inCycle: Boolean(n.inCycle || n.isCycle || n.isCycleParticipant),
        misplaced: Boolean(n.misplaced || n.properties?.misplaced),
        degree,
        radius: 8 + Math.min(22, Math.sqrt(degree) * 3.4),
        x: Number.isFinite(Number(n.x)) ? Number(n.x) : NaN,
        y: Number.isFinite(Number(n.y)) ? Number(n.y) : NaN,
        hidden: false
      };
      if (!commGroups.has(commName)) commGroups.set(commName, []);
      commGroups.get(commName).push(entry);
      return entry;
    });

    const sortedCommunities = [...commGroups.entries()].sort((a, b) =>
      b[1].length - a[1].length || a[0].localeCompare(b[0])
    );

    const legend = sortedCommunities.map(([name, members], idx) => {
      const cid = String(idx);
      const color = TABLEAU_10[idx % TABLEAU_10.length];
      for (const m of members) {
        m.community = cid;
        m.color = color;
      }
      return { cid, label: name, count: members.length, color };
    });

    seedFermatPositions(prelimNodes);
    return {
      nodes: prelimNodes,
      edges: cleanEdges,
      legend,
      metadata: raw?.metadata || {}
    };
  }

  function formatGraphPath(id) {
    return encodeURIComponent(String(id || '')).replaceAll('%3A', ':');
  }

  function applySpatialRepulsion(nodes, repulseK, maxStepDist = 680) {
    const count = Array.isArray(nodes) ? nodes.length : 0;
    if (count < 2) return;
    const applyPair = (a, b, maxD2) => {
      let dx = a.x - b.x;
      let dy = a.y - b.y;
      let dist2 = dx * dx + dy * dy;
      if (dist2 > maxD2) return;
      if (dist2 < 1) { dx = 0.7; dy = 0.7; dist2 = 1; }
      const dist = Math.sqrt(dist2);
      const minSep = (a.radius || 8) + (b.radius || 8) + 20;
      let force = repulseK / dist2;
      if (dist < minSep) {
        force += (minSep - dist) * 0.65;
      }
      const ux = dx / dist;
      const uy = dy / dist;
      a.fx = (a.fx || 0) + ux * force;
      a.fy = (a.fy || 0) + uy * force;
      b.fx = (b.fx || 0) - ux * force;
      b.fy = (b.fy || 0) - uy * force;
    };
    if (count <= 60) {
      const maxD2 = Number.isFinite(maxStepDist) ? maxStepDist * maxStepDist : Infinity;
      for (let i = 0; i < count; i++) {
        for (let j = i + 1; j < count; j++) {
          applyPair(nodes[i], nodes[j], maxD2);
        }
      }
      return;
    }
    const cellSize = 220;
    const effectiveMaxDist = Number.isFinite(maxStepDist) ? maxStepDist : 680;
    const maxD2 = effectiveMaxDist * effectiveMaxDist;
    const buckets = new Map();
    for (let i = 0; i < count; i++) {
      const n = nodes[i];
      const cx = Math.floor(n.x / cellSize);
      const cy = Math.floor(n.y / cellSize);
      const key = cx + ',' + cy;
      let list = buckets.get(key);
      if (!list) {
        list = [];
        buckets.set(key, list);
      }
      list.push(i);
    }
    const cellRange = Math.max(1, Math.min(3, Math.ceil(effectiveMaxDist / cellSize)));
    for (let i = 0; i < count; i++) {
      const a = nodes[i];
      const cx = Math.floor(a.x / cellSize);
      const cy = Math.floor(a.y / cellSize);
      for (let ox = -cellRange; ox <= cellRange; ox++) {
        for (let oy = -cellRange; oy <= cellRange; oy++) {
          const list = buckets.get((cx + ox) + ',' + (cy + oy));
          if (!list) continue;
          for (let k = 0; k < list.length; k++) {
            const j = list[k];
            if (j <= i) continue;
            applyPair(a, nodes[j], maxD2);
          }
        }
      }
    }
  }

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = {
      TABLEAU_10,
      escapeHtml,
      shortLabel,
      formatGraphPath,
      applySpatialRepulsion,
      buildExplorerModel,
      seedFermatPositions,
      convexHull,
      filterSearchMatches
    };
  }

  if (typeof document === 'undefined' || typeof window === 'undefined') {
    return;
  }

  // ── Browser Interactive Controller ─────────────────────────────────────────
  const THEME_KEY = 'evo-graph-theme';
  const themeMQ = window.matchMedia ? window.matchMedia('(prefers-color-scheme: light)') : null;

  function themePref() {
    try {
      const p = localStorage.getItem(THEME_KEY);
      if (p === 'light' || p === 'dark' || p === 'system') return p;
    } catch (_) {}
    return 'dark';
  }

  let palette = {
    bg: '#0f0f1a',
    nodeLabel: '#ffffff',
    edgeDefault: 'rgba(130, 145, 175, 0.32)',
    edgeHighlight: '#6fa3d8'
  };

  function refreshPalette() {
    const cs = getComputedStyle(document.documentElement);
    palette = {
      bg: cs.getPropertyValue('--bg').trim() || '#0f0f1a',
      nodeLabel: cs.getPropertyValue('--node-label').trim() || '#ffffff',
      edgeDefault: cs.getPropertyValue('--edge-default').trim() || 'rgba(130, 145, 175, 0.32)',
      edgeHighlight: cs.getPropertyValue('--edge-highlight').trim() || '#6fa3d8'
    };
  }

  function applyTheme(pref) {
    const resolved = pref === 'light'
      ? 'light'
      : (pref === 'system' && themeMQ && themeMQ.matches ? 'light' : 'dark');
    document.documentElement.setAttribute('data-theme', resolved);
    refreshPalette();
    document.querySelectorAll('[data-theme-choice]').forEach(btn => {
      btn.setAttribute('aria-pressed', String(btn.dataset.themeChoice === pref));
    });
  }

  document.querySelectorAll('[data-theme-choice]').forEach(btn => {
    btn.addEventListener('click', () => {
      const pref = btn.dataset.themeChoice || 'dark';
      try { localStorage.setItem(THEME_KEY, pref); } catch (_) {}
      applyTheme(pref);
      scheduleDraw();
    });
  });

  if (themeMQ) {
    const onScheme = () => { if (themePref() === 'system') { applyTheme('system'); scheduleDraw(); } };
    if (themeMQ.addEventListener) themeMQ.addEventListener('change', onScheme);
  }
  applyTheme(themePref());

  const params = new URLSearchParams(window.location.search);
  const storageKey = params.get('key');
  const queryGraphId = params.get('graph') || '';
  const queryContextId = params.get('context') || '';

  const canvas = document.getElementById('graph-canvas');
  const ctx = canvas.getContext('2d');
  const sidebarEl = document.getElementById('sidebar');
  const emptyStateEl = document.getElementById('empty-state');
  const emptyMsgEl = document.getElementById('empty-message');
  const titleEl = document.getElementById('graph-title');
  const statsEl = document.getElementById('stats');
  const infoContentEl = document.getElementById('info-content');
  const searchInput = document.getElementById('search');
  const searchResultsEl = document.getElementById('search-results');
  const legendEl = document.getElementById('legend');
  const selectAllCb = document.getElementById('select-all-cb');
  const physicsBtn = document.getElementById('toggle-physics');
  const sidebarBtn = document.getElementById('toggle-sidebar');
  const sourceModal = document.getElementById('source-modal');
  const sourceModalTitle = document.getElementById('source-modal-title');
  const sourceModalBody = document.getElementById('source-modal-body');

  document.getElementById('source-modal-close')?.addEventListener('click', () => sourceModal?.close());

  const tooltip = document.createElement('div');
  tooltip.className = 'graph-tooltip';
  document.body.appendChild(tooltip);

  let model = { nodes: [], edges: [], legend: [], metadata: {} };
  let nodeById = new Map();
  let adjMap = new Map();
  let graphId = queryGraphId;
  let contextId = queryContextId;
  const hiddenCommunities = new Set();

  // Camera & Interaction State
  const cam = { x: 0, y: 0, scale: 1 };
  let physicsEnabled = true;
  let physicsEnergy = 1;
  let physicsFrameCount = 0;
  let selectedNodeId = null;
  let selectedEdgeId = null;
  let hoveredNodeId = null;
  let draggedNodeId = null;
  let isPanning = false;
  let pointerMoved = false;
  let lastClientX = 0;
  let lastClientY = 0;
  let animTarget = null;
  let rafId = null;

  function themeVar(name, fallback) {
    return getComputedStyle(document.documentElement).getPropertyValue(name).trim() || fallback;
  }

  function resizeCanvas() {
    const rect = canvas.parentElement.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = Math.max(1, Math.floor(rect.width));
    const h = Math.max(1, Math.floor(rect.height));
    if (canvas.width !== Math.floor(w * dpr) || canvas.height !== Math.floor(h * dpr)) {
      canvas.width = Math.floor(w * dpr);
      canvas.height = Math.floor(h * dpr);
    }
    return { w, h, dpr };
  }

  function screenToWorld(sx, sy) {
    const rect = canvas.getBoundingClientRect();
    const cx = rect.width / 2;
    const cy = rect.height / 2;
    return {
      x: (sx - cx) / cam.scale + cam.x,
      y: (sy - cy) / cam.scale + cam.y
    };
  }

  function fitToView(padding = 60) {
    const visible = model.nodes.filter(n => !n.hidden);
    if (!visible.length) return;
    let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
    for (const n of visible) {
      const r = n.radius + 16;
      if (n.x - r < minX) minX = n.x - r;
      if (n.x + r > maxX) maxX = n.x + r;
      if (n.y - r < minY) minY = n.y - r;
      if (n.y + r > maxY) maxY = n.y + r;
    }
    const rect = canvas.getBoundingClientRect();
    const spanX = Math.max(80, maxX - minX);
    const spanY = Math.max(80, maxY - minY);
    const scaleX = Math.max(0.08, (rect.width - padding * 2) / spanX);
    const scaleY = Math.max(0.08, (rect.height - padding * 2) / spanY);
    cam.x = (minX + maxX) / 2;
    cam.y = (minY + maxY) / 2;
    cam.scale = Math.min(1.65, Math.max(0.08, Math.min(scaleX, scaleY)));
    animTarget = null;
    scheduleDraw();
  }

  function flyToNode(nodeId, targetScale = 1.45) {
    const n = nodeById.get(nodeId);
    if (!n || n.hidden) return;
    animTarget = {
      x: n.x,
      y: n.y,
      scale: Math.max(cam.scale, targetScale),
      startTime: performance.now(),
      fromX: cam.x,
      fromY: cam.y,
      fromScale: cam.scale
    };
    scheduleDraw();
  }

  function stepPhysics() {
    const nodes = model.nodes.filter(n => !n.hidden);
    const count = nodes.length;
    if (count < 2) {
      physicsEnabled = false;
      syncPhysicsBtn();
      return;
    }

    const repulseK = count > 400 ? 3200 : 5200;
    const gravityK = 0.018;
    const springLen = 118;
    const springK = 0.045;
    const damping = 0.72;

    for (let i = 0; i < count; i++) {
      const a = nodes[i];
      a.fx = -a.x * gravityK;
      a.fy = -a.y * gravityK;
    }

    // Repulsion via uniform spatial hash grid (O(N) average on large graphs)
    const maxStepDist = count > 450 ? 680 : 960;
    applySpatialRepulsion(nodes, repulseK, maxStepDist);

    // Spring attraction along visible edges (stronger intra-community)
    for (const e of model.edges) {
      const a = nodeById.get(e.from);
      const b = nodeById.get(e.to);
      if (!a || !b || a.hidden || b.hidden) continue;
      const dx = b.x - a.x;
      const dy = b.y - a.y;
      const dist = Math.sqrt(dx * dx + dy * dy) || 1;
      const targetLen = a.community === b.community ? springLen * 0.78 : springLen * 1.45;
      const pull = (dist - targetLen) * springK;
      const ux = dx / dist;
      const uy = dy / dist;
      a.fx += ux * pull;
      a.fy += uy * pull;
      b.fx -= ux * pull;
      b.fy -= uy * pull;
    }

    let totalV = 0;
    for (const n of nodes) {
      if (n.id === draggedNodeId) { n.vx = 0; n.vy = 0; continue; }
      n.vx = (n.vx + n.fx) * damping;
      n.vy = (n.vy + n.fy) * damping;
      const speed = Math.hypot(n.vx, n.vy);
      if (speed > 28) {
        n.vx = (n.vx / speed) * 28;
        n.vy = (n.vy / speed) * 28;
      }
      n.x += n.vx;
      n.y += n.vy;
      totalV += speed;
    }

    physicsFrameCount++;
    physicsEnergy = totalV / count;
    if (physicsFrameCount > 240 || (physicsFrameCount > 36 && physicsEnergy < 0.14)) {
      physicsEnabled = false;
      syncPhysicsBtn();
    }
  }

  function drawArrowhead(x, y, angle, size, color) {
    ctx.save();
    ctx.translate(x, y);
    ctx.rotate(angle);
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(-size, size * 0.48);
    ctx.lineTo(-size, -size * 0.48);
    ctx.closePath();
    ctx.fillStyle = color;
    ctx.fill();
    ctx.restore();
  }

  function draw() {
    rafId = null;
    const { w, h, dpr } = resizeCanvas();
    const bg = palette.bg;
    const nodeLabelColor = palette.nodeLabel;
    const defaultEdgeColor = palette.edgeDefault;
    const highlightEdgeColor = palette.edgeHighlight;

    if (animTarget) {
      const t = Math.min(1, (performance.now() - animTarget.startTime) / 280);
      const ease = 1 - Math.pow(1 - t, 3);
      cam.x = animTarget.fromX + (animTarget.x - animTarget.fromX) * ease;
      cam.y = animTarget.fromY + (animTarget.y - animTarget.fromY) * ease;
      cam.scale = animTarget.fromScale + (animTarget.scale - animTarget.fromScale) * ease;
      if (t >= 1) animTarget = null;
    }

    if (physicsEnabled) {
      stepPhysics();
    }

    ctx.save();
    ctx.scale(dpr, dpr);
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, w, h);

    ctx.translate(w / 2, h / 2);
    ctx.scale(cam.scale, cam.scale);
    ctx.translate(-cam.x, -cam.y);

    const activeNodeId = selectedNodeId || hoveredNodeId;
    const activeNeighbors = activeNodeId ? (adjMap.get(activeNodeId) || new Set()) : null;

    // 1. Community convex hulls (Graphify afterDrawing style)
    const commBuckets = new Map();
    for (const n of model.nodes) {
      if (n.hidden) continue;
      if (!commBuckets.has(n.community)) commBuckets.set(n.community, []);
      commBuckets.get(n.community).push(n);
    }
    for (const members of commBuckets.values()) {
      if (members.length < 3) continue;
      const cx = members.reduce((s, m) => s + m.x, 0) / members.length;
      const cy = members.reduce((s, m) => s + m.y, 0) / members.length;
      const hull = convexHull(members);
      if (hull.length < 3) continue;
      const expanded = hull.map(p => ({
        x: cx + (p.x - cx) * 1.18,
        y: cy + (p.y - cy) * 1.18
      }));
      const color = members[0].color;
      ctx.save();
      ctx.beginPath();
      ctx.moveTo(expanded[0].x, expanded[0].y);
      for (let i = 1; i < expanded.length; i++) ctx.lineTo(expanded[i].x, expanded[i].y);
      ctx.closePath();
      ctx.globalAlpha = 0.08;
      ctx.fillStyle = color;
      ctx.fill();
      ctx.globalAlpha = 0.24;
      ctx.strokeStyle = color;
      ctx.lineWidth = Math.max(1, 1.4 / cam.scale);
      ctx.stroke();
      ctx.restore();
    }

    // 2. Edges (curved continuous lines + directional arrowheads)
    for (const e of model.edges) {
      const a = nodeById.get(e.from);
      const b = nodeById.get(e.to);
      if (!a || !b || a.hidden || b.hidden) continue;

      const isIncident = activeNodeId
        ? (e.from === activeNodeId || e.to === activeNodeId)
        : (selectedEdgeId === e.id);
      const dimmed = Boolean(activeNodeId && !isIncident);

      let strokeColor = defaultEdgeColor;
      if (e.inCycle) strokeColor = 'rgba(239, 68, 68, 0.72)';
      else if (e.isBridge) strokeColor = 'rgba(6, 182, 212, 0.78)';
      else if (isIncident) strokeColor = highlightEdgeColor;

      ctx.save();
      ctx.globalAlpha = dimmed ? 0.14 : (isIncident ? 0.96 : 0.72);
      ctx.strokeStyle = strokeColor;
      ctx.lineWidth = (isIncident ? 2.2 : 1.15) / Math.max(0.45, Math.min(1.6, cam.scale));
      if (e.dashes) ctx.setLineDash([5, 4]);

      const dx = b.x - a.x;
      const dy = b.y - a.y;
      const dist = Math.hypot(dx, dy) || 1;
      const nx = -dy / dist;
      const ny = dx / dist;
      const curveOffset = Math.min(26, dist * 0.12);
      const ctrlX = (a.x + b.x) / 2 + nx * curveOffset;
      const ctrlY = (a.y + b.y) / 2 + ny * curveOffset;

      // Trim end cleanly at target node border
      const endAngle = Math.atan2(b.y - ctrlY, b.x - ctrlX);
      const tipX = b.x - Math.cos(endAngle) * (b.radius + 2);
      const tipY = b.y - Math.sin(endAngle) * (b.radius + 2);

      ctx.beginPath();
      ctx.moveTo(a.x, a.y);
      ctx.quadraticCurveTo(ctrlX, ctrlY, tipX, tipY);
      ctx.stroke();

      if (!dimmed && cam.scale > 0.28) {
        drawArrowhead(tipX, tipY, endAngle, Math.min(10, 7 / Math.max(0.55, cam.scale)), strokeColor);
      }
      ctx.restore();
    }

    // 3. Nodes (Graphify colored dots + white fill on selected/highlight)
    const showLabels = cam.scale >= 0.42 || model.nodes.length <= 90;
    const fontSize = Math.max(9.5, Math.min(13.5, 11.5 / Math.sqrt(Math.max(0.4, cam.scale))));
    ctx.font = `600 ${fontSize.toFixed(1)}px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif`;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'top';

    for (const n of model.nodes) {
      if (n.hidden) continue;
      const isSelected = n.id === selectedNodeId;
      const isHovered = n.id === hoveredNodeId;
      const isNeighbor = Boolean(activeNeighbors && activeNeighbors.has(n.id));
      const dimmed = Boolean(activeNodeId && !isSelected && !isHovered && !isNeighbor);

      ctx.save();
      ctx.globalAlpha = dimmed ? 0.22 : 1;

      if (isSelected || isHovered) {
        ctx.beginPath();
        ctx.arc(n.x, n.y, n.radius + 4, 0, Math.PI * 2);
        ctx.fillStyle = n.color;
        ctx.globalAlpha = dimmed ? 0.15 : 0.28;
        ctx.fill();
        ctx.globalAlpha = 1;
      }

      ctx.beginPath();
      ctx.arc(n.x, n.y, n.radius, 0, Math.PI * 2);
      ctx.fillStyle = isSelected ? '#ffffff' : n.color;
      ctx.fill();
      ctx.lineWidth = isSelected ? 2.5 : (n.inCycle ? 2.2 : 1.5);
      ctx.strokeStyle = isSelected ? n.color : (n.inCycle ? '#ef4444' : n.color);
      ctx.stroke();

      // Label rendering (always render for selected/hovered/neighbor or high-degree nodes when zoomed out; no shadowBlur)
      const renderLabel = isSelected || isHovered || isNeighbor || showLabels || n.degree >= 6;
      if (renderLabel) {
        const textY = n.y + n.radius + 4;
        if (isSelected || isHovered || cam.scale >= 0.6) {
          ctx.lineWidth = 3 / Math.max(0.5, Math.min(1.5, cam.scale));
          ctx.lineJoin = 'round';
          ctx.strokeStyle = bg;
          ctx.strokeText(n.label, n.x, textY);
        }
        ctx.fillStyle = nodeLabelColor;
        ctx.fillText(n.label, n.x, textY);
      }
      ctx.restore();
    }

    ctx.restore();

    if (physicsEnabled || animTarget) {
      scheduleDraw();
    }
  }

  function scheduleDraw() {
    if (rafId == null) {
      rafId = window.requestAnimationFrame(draw);
    }
  }

  function findNodeAt(sx, sy) {
    const pt = screenToWorld(sx, sy);
    const hitPad = 6 / Math.max(0.35, cam.scale);
    for (let i = model.nodes.length - 1; i >= 0; i--) {
      const n = model.nodes[i];
      if (n.hidden) continue;
      const d = Math.hypot(pt.x - n.x, pt.y - n.y);
      if (d <= n.radius + hitPad) return n;
    }
    return null;
  }

  function findEdgeAt(sx, sy) {
    const pt = screenToWorld(sx, sy);
    const tol = 8 / Math.max(0.35, cam.scale);
    for (const e of model.edges) {
      const a = nodeById.get(e.from);
      const b = nodeById.get(e.to);
      if (!a || !b || a.hidden || b.hidden) continue;
      const dx = b.x - a.x;
      const dy = b.y - a.y;
      const len2 = dx * dx + dy * dy;
      if (len2 < 1) continue;
      const t = Math.max(0, Math.min(1, ((pt.x - a.x) * dx + (pt.y - a.y) * dy) / len2));
      const px = a.x + t * dx;
      const py = a.y + t * dy;
      if (Math.hypot(pt.x - px, pt.y - py) <= tol) return e;
    }
    return null;
  }

  function showNodeInfo(nodeId) {
    const n = nodeById.get(nodeId);
    if (!n) return;
    selectedNodeId = nodeId;
    selectedEdgeId = null;

    const neighborIds = [...(adjMap.get(nodeId) || [])].filter(nid => {
      const nb = nodeById.get(nid);
      return nb && !nb.hidden;
    });
    const neighborItems = neighborIds.map(nid => {
      const nb = nodeById.get(nid);
      const color = nb ? nb.color : '#555';
      return `<span class="neighbor-link" style="border-left-color:${escapeHtml(color)}" data-nid="${escapeHtml(nid)}">${escapeHtml(nb ? nb.label : nid)}</span>`;
    }).join('');

    let html = `<div class="field"><b>${escapeHtml(n.fullLabel || n.label)}</b></div>`;
    html += `<div class="field">Type: ${escapeHtml(n.kind)}</div>`;
    html += `<div class="field">Community: ${escapeHtml(n.community_name)}</div>`;
    if (n.sourceFile) {
      html += `<div class="field">Source: ${escapeHtml(n.sourceFile)}</div>`;
    }
    if (n.trustTier) {
      html += `<div class="field">Trust: ${escapeHtml(n.trustTier)}</div>`;
    }
    if (n.memberCount != null) {
      html += `<div class="field">Members: ${escapeHtml(n.memberCount)}</div>`;
    }
    html += `<div class="field">Degree: ${n.degree}</div>`;
    if (n.sourceFile && graphId) {
      html += `<div class="info-actions"><button type="button" class="ctrl-btn" id="view-node-source">View Source</button></div>`;
    }
    if (neighborIds.length) {
      html += `<div class="field" style="margin-top:8px;color:var(--text-2);font-size:11px">Neighbors (${neighborIds.length})</div><div id="neighbors-list">${neighborItems}</div>`;
    }
    infoContentEl.innerHTML = html;
    scheduleDraw();
  }

  function showEdgeInfo(edge) {
    if (!edge) return;
    selectedNodeId = null;
    selectedEdgeId = edge.id;
    const src = nodeById.get(edge.from);
    const tgt = nodeById.get(edge.to);
    let html = `<div class="field"><b>Edge</b></div>`;
    html += `<div class="field">From: <span class="neighbor-link" style="border-left-color:${escapeHtml(src?.color || '#555')}" data-nid="${escapeHtml(edge.from)}">${escapeHtml(src?.label || edge.from)}</span></div>`;
    html += `<div class="field">To: <span class="neighbor-link" style="border-left-color:${escapeHtml(tgt?.color || '#555')}" data-nid="${escapeHtml(edge.to)}">${escapeHtml(tgt?.label || edge.to)}</span></div>`;
    html += `<div class="field">Relationship: ${escapeHtml(edge.kind)}</div>`;
    if (edge.classification) {
      html += `<div class="field">Classification: ${escapeHtml(edge.classification)}</div>`;
    }
    if (edge.inCycle) html += `<div class="field">Cycle: Participating in SCC</div>`;
    if (edge.isBridge) html += `<div class="field">Role: Architectural bridge</div>`;
    infoContentEl.innerHTML = html;
    scheduleDraw();
  }

  function clearSelection() {
    selectedNodeId = null;
    selectedEdgeId = null;
    infoContentEl.innerHTML = '<span class="empty">Click a node to inspect it</span>';
    scheduleDraw();
  }

  function focusNode(nodeId) {
    const n = nodeById.get(nodeId);
    if (!n) return;
    if (n.hidden) {
      hiddenCommunities.delete(n.community);
      for (const item of model.nodes) {
        if (item.community === n.community) item.hidden = false;
      }
      syncLegendCheckboxes();
      updateStats();
    }
    showNodeInfo(nodeId);
    flyToNode(nodeId, 1.45);
  }

  let cachedCsrfToken = '';
  async function explorerHeaders() {
    let csrf = cachedCsrfToken;
    if (!csrf) {
      try {
        csrf = window.opener?.EvoGitHubAuth?.getCsrfToken?.() || '';
      } catch (_) {}
    }
    if (!csrf) {
      try {
        const res = await fetch('/api/v1/auth/me', { credentials: 'same-origin' });
        if (res.ok) {
          const meJson = await res.json();
          csrf = meJson?.data?.csrfToken || '';
        }
      } catch (_) {}
    }
    if (csrf) cachedCsrfToken = csrf;
    return {
      'Content-Type': 'application/json',
      ...(csrf ? { 'X-Evo-CSRF': csrf } : {})
    };
  }

  async function openSourceModal(sourcePath) {
    if (!graphId || !sourcePath || !sourceModal) return;
    sourceModalTitle.textContent = sourcePath;
    sourceModalBody.textContent = 'Loading captured source…';
    sourceModal.showModal();
    try {
      const headers = await explorerHeaders();
      const res = await fetch('/api/v1/graphs/' + formatGraphPath(graphId) + '/captured-source', {
        method: 'POST',
        credentials: 'same-origin',
        headers,
        body: JSON.stringify({ path: sourcePath, startLine: 1, endLine: 260 })
      });
      const json = await res.json();
      if (!res.ok || json.error) {
        sourceModalBody.textContent = json.error?.message || 'Source is not available in this graph snapshot.';
        return;
      }
      if (json.data?.numberedSource) {
        sourceModalBody.textContent = json.data.numberedSource;
      } else {
        const lines = json.data?.lines || [];
        if (lines.length) {
          sourceModalBody.textContent = lines.map(l => `${String(l.line).padStart(4, ' ')}  ${l.text}`).join('\n');
        } else {
          sourceModalBody.textContent = json.data?.content || 'No source lines returned.';
        }
      }
    } catch (err) {
      sourceModalBody.textContent = err?.message || 'Could not load source file.';
    }
  }

  document.addEventListener('click', e => {
    const nb = e.target.closest?.('.neighbor-link');
    if (nb && nb.dataset.nid !== undefined) {
      focusNode(nb.dataset.nid);
      return;
    }
    if (e.target.id === 'view-node-source' && selectedNodeId) {
      const n = nodeById.get(selectedNodeId);
      if (n?.sourceFile) void openSourceModal(n.sourceFile);
      return;
    }
    if (!searchResultsEl.contains(e.target) && e.target !== searchInput) {
      searchResultsEl.style.display = 'none';
    }
  });

  // Search box
  searchInput.addEventListener('input', () => {
    const matches = filterSearchMatches(model.nodes, searchInput.value, 20);
    searchResultsEl.innerHTML = '';
    if (!matches.length) {
      searchResultsEl.style.display = 'none';
      return;
    }
    searchResultsEl.style.display = 'block';
    for (const n of matches) {
      const item = document.createElement('div');
      item.className = 'search-item';
      item.textContent = n.label;
      item.style.borderLeft = `3px solid ${n.color}`;
      item.addEventListener('click', () => {
        searchResultsEl.style.display = 'none';
        searchInput.value = '';
        focusNode(n.id);
      });
      searchResultsEl.appendChild(item);
    }
  });

  // Legend & Community Filtering
  function updateSelectAllState() {
    const total = model.legend.length;
    const hidden = hiddenCommunities.size;
    selectAllCb.checked = total > 0 && hidden === 0;
    selectAllCb.indeterminate = hidden > 0 && hidden < total;
  }

  function syncLegendCheckboxes() {
    document.querySelectorAll('.legend-item').forEach(row => {
      const cid = row.dataset.cid;
      const isHidden = hiddenCommunities.has(cid);
      row.classList.toggle('dimmed', isHidden);
      const cb = row.querySelector('.legend-cb');
      if (cb) cb.checked = !isHidden;
    });
    updateSelectAllState();
  }

  function toggleAllCommunities(hide) {
    model.legend.forEach(c => {
      if (hide) hiddenCommunities.add(c.cid);
      else hiddenCommunities.delete(c.cid);
    });
    model.nodes.forEach(n => { n.hidden = hide; });
    syncLegendCheckboxes();
    updateStats();
    scheduleDraw();
  }

  selectAllCb.addEventListener('change', () => {
    toggleAllCommunities(!selectAllCb.checked);
  });

  function buildLegend() {
    legendEl.innerHTML = '';
    for (const c of model.legend) {
      const item = document.createElement('div');
      item.className = 'legend-item';
      item.dataset.cid = c.cid;

      const cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.className = 'legend-cb';
      cb.checked = true;
      cb.addEventListener('change', e => {
        e.stopPropagation();
        if (cb.checked) {
          hiddenCommunities.delete(c.cid);
          item.classList.remove('dimmed');
        } else {
          hiddenCommunities.add(c.cid);
          item.classList.add('dimmed');
        }
        model.nodes.forEach(n => {
          if (n.community === c.cid) n.hidden = !cb.checked;
        });
        updateSelectAllState();
        updateStats();
        scheduleDraw();
      });

      const dot = document.createElement('div');
      dot.className = 'legend-dot';
      dot.style.background = c.color;

      const lbl = document.createElement('span');
      lbl.className = 'legend-label';
      lbl.textContent = c.label;

      const cnt = document.createElement('span');
      cnt.className = 'legend-count';
      cnt.textContent = String(c.count);

      item.append(cb, dot, lbl, cnt);
      item.addEventListener('click', e => {
        if (e.target === cb) return;
        cb.checked = !cb.checked;
        cb.dispatchEvent(new Event('change'));
      });
      legendEl.appendChild(item);
    }
    updateSelectAllState();
  }

  function updateStats() {
    const visNodes = model.nodes.filter(n => !n.hidden).length;
    const visEdges = model.edges.filter(e => {
      const a = nodeById.get(e.from);
      const b = nodeById.get(e.to);
      return a && b && !a.hidden && !b.hidden;
    }).length;
    const visComm = Math.max(0, model.legend.length - hiddenCommunities.size);
    statsEl.textContent = `${visNodes} nodes \u00b7 ${visEdges} edges \u00b7 ${visComm} communities`;
  }

  function syncPhysicsBtn() {
    physicsBtn.classList.toggle('is-active', physicsEnabled);
    physicsBtn.setAttribute('aria-pressed', String(physicsEnabled));
  }

  // Canvas Pointer Events (Pan, Drag Node, Pinch-Zoom, Click, Double-Click, Hover Tooltip)
  const activePointers = new Map();
  let pinchStartDist = 0;

  function pinchDistance() {
    const pts = [...activePointers.values()];
    if (pts.length < 2) return 0;
    return Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
  }

  function pinchCenter() {
    const pts = [...activePointers.values()];
    if (pts.length < 2) return null;
    return { x: (pts[0].x + pts[1].x) / 2, y: (pts[0].y + pts[1].y) / 2 };
  }

  canvas.addEventListener('pointerdown', e => {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    canvas.setPointerCapture?.(e.pointerId);
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    animTarget = null;

    if (activePointers.size === 2) {
      draggedNodeId = null;
      isPanning = false;
      pointerMoved = true;
      pinchStartDist = pinchDistance();
      return;
    }

    const rect = canvas.getBoundingClientRect();
    const sx = e.clientX - rect.left;
    const sy = e.clientY - rect.top;
    lastClientX = e.clientX;
    lastClientY = e.clientY;
    pointerMoved = false;
    const hit = findNodeAt(sx, sy);
    if (hit) {
      draggedNodeId = hit.id;
    } else {
      isPanning = true;
    }
    canvas.classList.add('is-dragging');
  });

  window.addEventListener('pointermove', e => {
    if (activePointers.has(e.pointerId)) {
      activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    }
    if (activePointers.size >= 2) {
      const nextDist = pinchDistance();
      const center = pinchCenter();
      if (pinchStartDist > 10 && nextDist > 10 && center) {
        const rect = canvas.getBoundingClientRect();
        const sx = center.x - rect.left;
        const sy = center.y - rect.top;
        const before = screenToWorld(sx, sy);
        cam.scale = Math.min(8, Math.max(0.08, cam.scale * (nextDist / pinchStartDist)));
        const after = screenToWorld(sx, sy);
        cam.x += before.x - after.x;
        cam.y += before.y - after.y;
        pinchStartDist = nextDist;
        scheduleDraw();
      }
      return;
    }

    const rect = canvas.getBoundingClientRect();
    const sx = e.clientX - rect.left;
    const sy = e.clientY - rect.top;

    if (draggedNodeId) {
      const n = nodeById.get(draggedNodeId);
      if (n) {
        const dx = (e.clientX - lastClientX) / cam.scale;
        const dy = (e.clientY - lastClientY) / cam.scale;
        if (Math.abs(e.clientX - lastClientX) > 1 || Math.abs(e.clientY - lastClientY) > 1) {
          pointerMoved = true;
        }
        n.x += dx;
        n.y += dy;
        n.vx = 0;
        n.vy = 0;
        scheduleDraw();
      }
      lastClientX = e.clientX;
      lastClientY = e.clientY;
      return;
    }

    if (isPanning) {
      const dx = e.clientX - lastClientX;
      const dy = e.clientY - lastClientY;
      if (Math.abs(dx) > 1 || Math.abs(dy) > 1) pointerMoved = true;
      cam.x -= dx / cam.scale;
      cam.y -= dy / cam.scale;
      lastClientX = e.clientX;
      lastClientY = e.clientY;
      scheduleDraw();
      return;
    }

    if (e.target !== canvas || e.pointerType === 'touch') {
      if (hoveredNodeId !== null) {
        hoveredNodeId = null;
        canvas.classList.remove('is-hovering');
        tooltip.style.visibility = 'hidden';
        scheduleDraw();
      }
      return;
    }

    const hit = findNodeAt(sx, sy);
    const nextHover = hit ? hit.id : null;
    if (nextHover !== hoveredNodeId) {
      hoveredNodeId = nextHover;
      canvas.classList.toggle('is-hovering', Boolean(hit));
      scheduleDraw();
    }
    if (hit) {
      tooltip.textContent = `${hit.fullLabel} (${hit.community_name} · deg ${hit.degree})`;
      tooltip.style.left = Math.min(window.innerWidth - 350, e.clientX + 14) + 'px';
      tooltip.style.top = Math.min(window.innerHeight - 60, e.clientY + 14) + 'px';
      tooltip.style.visibility = 'visible';
    } else {
      tooltip.style.visibility = 'hidden';
    }
  });

  function finishPointer(e, cancelled = false) {
    activePointers.delete(e.pointerId);
    if (activePointers.size < 2) {
      pinchStartDist = 0;
    }
    const wasDraggingNode = draggedNodeId;
    const wasPanning = isPanning;
    draggedNodeId = null;
    isPanning = false;
    canvas.classList.remove('is-dragging');
    if (cancelled || (!wasDraggingNode && !wasPanning)) return;
    if (!pointerMoved && e.target === canvas) {
      const rect = canvas.getBoundingClientRect();
      const sx = e.clientX - rect.left;
      const sy = e.clientY - rect.top;
      const hitNode = findNodeAt(sx, sy);
      if (hitNode) {
        showNodeInfo(hitNode.id);
        return;
      }
      const hitEdge = findEdgeAt(sx, sy);
      if (hitEdge) {
        showEdgeInfo(hitEdge);
        return;
      }
      clearSelection();
    }
  }

  window.addEventListener('pointerup', e => finishPointer(e, false));
  window.addEventListener('pointercancel', e => finishPointer(e, true));

  canvas.addEventListener('dblclick', e => {
    const rect = canvas.getBoundingClientRect();
    const hit = findNodeAt(e.clientX - rect.left, e.clientY - rect.top);
    if (hit) focusNode(hit.id);
  });

  canvas.addEventListener('wheel', e => {
    e.preventDefault();
    const rect = canvas.getBoundingClientRect();
    const sx = e.clientX - rect.left;
    const sy = e.clientY - rect.top;
    const before = screenToWorld(sx, sy);
    const factor = e.deltaY < 0 ? 1.14 : 1 / 1.14;
    cam.scale = Math.min(8, Math.max(0.08, cam.scale * factor));
    const after = screenToWorld(sx, sy);
    cam.x += before.x - after.x;
    cam.y += before.y - after.y;
    animTarget = null;
    scheduleDraw();
  }, { passive: false });

  // Toolbar Buttons
  document.getElementById('zoom-in').addEventListener('click', () => {
    cam.scale = Math.min(8, cam.scale * 1.25);
    scheduleDraw();
  });
  document.getElementById('zoom-out').addEventListener('click', () => {
    cam.scale = Math.max(0.08, cam.scale * 0.8);
    scheduleDraw();
  });
  document.getElementById('zoom-fit').addEventListener('click', () => fitToView(60));
  physicsBtn.addEventListener('click', () => {
    physicsEnabled = !physicsEnabled;
    if (physicsEnabled) physicsFrameCount = 0;
    syncPhysicsBtn();
    scheduleDraw();
  });
  document.getElementById('export-png').addEventListener('click', () => {
    const link = document.createElement('a');
    link.download = 'evo-graph-explorer.png';
    link.href = canvas.toDataURL('image/png');
    link.click();
  });
  sidebarBtn.addEventListener('click', () => {
    sidebarEl.hidden = !sidebarEl.hidden;
    sidebarBtn.setAttribute('aria-expanded', String(!sidebarEl.hidden));
    scheduleDraw();
  });

  window.addEventListener('resize', () => scheduleDraw());
  window.addEventListener('keydown', e => {
    if (document.activeElement === searchInput) {
      if (e.key === 'Escape') {
        searchResultsEl.style.display = 'none';
        searchInput.blur();
      }
      return;
    }
    if (e.key === '/') {
      e.preventDefault();
      searchInput.focus();
    } else if (e.key === '+' || e.key === '=') {
      cam.scale = Math.min(8, cam.scale * 1.2);
      scheduleDraw();
    } else if (e.key === '-') {
      cam.scale = Math.max(0.08, cam.scale * 0.82);
      scheduleDraw();
    } else if (e.key === 'f' || e.key === 'F' || e.key === '0') {
      fitToView(60);
    } else if (e.key === 'Escape') {
      if (sourceModal?.open) sourceModal.close();
      else clearSelection();
    }
  });

  function loadPayload(payload) {
    if (!payload || (!Array.isArray(payload.nodes) && !payload.elements)) {
      emptyStateEl.hidden = false;
      return;
    }
    graphId = payload.graphId || graphId;
    contextId = payload.contextId || contextId;
    const subtitleParts = [payload.repoName, payload.contextLabel, payload.scope].filter(Boolean);
    if (subtitleParts.length) {
      titleEl.textContent = subtitleParts.join(' · ');
      document.title = `Evo Graph · ${subtitleParts[0]}`;
    }

    model = buildExplorerModel(payload);
    nodeById = new Map(model.nodes.map(n => [n.id, n]));
    adjMap = new Map();
    for (const n of model.nodes) adjMap.set(n.id, new Set());
    for (const e of model.edges) {
      adjMap.get(e.from)?.add(e.to);
      adjMap.get(e.to)?.add(e.from);
    }

    if (!model.nodes.length) {
      emptyStateEl.hidden = false;
      emptyMsgEl.textContent = 'This graph projection has 0 nodes.';
      updateStats();
      return;
    }

    emptyStateEl.hidden = true;
    buildLegend();
    updateStats();

    // Run short synchronous warm-up so first paint is already well-spaced
    const warmup = model.nodes.length > 350 ? 25 : 65;
    physicsEnabled = true;
    physicsFrameCount = 0;
    for (let i = 0; i < warmup && physicsEnabled; i++) {
      stepPhysics();
    }
    fitToView(60);
    syncPhysicsBtn();
    scheduleDraw();
  }

  async function init() {
    if (storageKey) {
      try {
        const raw = localStorage.getItem('evo-graph-tab:' + storageKey);
        if (raw) {
          loadPayload(JSON.parse(raw));
          return;
        }
      } catch (_) {}
    }
    if (queryGraphId && queryContextId) {
      try {
        const headers = await explorerHeaders();
        const res = await fetch('/api/v1/graphs/' + formatGraphPath(queryGraphId) + '/visual-graph', {
          method: 'POST',
          credentials: 'same-origin',
          headers,
          body: JSON.stringify({ context: queryContextId, level: 'AUTO', cycleMode: 'SCC' })
        });
        const json = await res.json();
        if (res.ok && json.data) {
          loadPayload({
            graphId: queryGraphId,
            contextId: queryContextId,
            nodes: json.data.nodes,
            edges: json.data.edges,
            elements: json.data.elements,
            metadata: json.data.metadata
          });
          return;
        }
      } catch (_) {}
    }
    emptyStateEl.hidden = false;
  }

  void init();
})();
