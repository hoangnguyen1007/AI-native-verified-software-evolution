/* Evo Architecture Workbench · First-Run Interactive Spotlight Onboarding Tour
 * Pure Vanilla JS · Zero external dependencies · Strict CSP ('self') compliant.
 * Auto-runs once per browser/device (localStorage + cookie), replayable anytime via "?" or Ctrl+K.
 */
(() => {
  'use strict';

  const STORAGE_KEY = 'evo_onboarding_tour_v1';
  const LANG_KEY = 'evo_onboarding_tour_lang';
  const SVG_NS = 'http://www.w3.org/2000/svg';
  const VIEWPORT_PAD = 12;
  const SPOTLIGHT_PAD = 8;

  const $ = id => document.getElementById(id);
  const reducedMotion = () => Boolean(window.matchMedia?.('(prefers-reduced-motion: reduce)').matches);
  const isMobile = () => Boolean(window.matchMedia?.('(max-width: 760px)').matches);

  const COPY = {
    en: {
      stepOf: (n, total) => `Step ${n} of ${total}`,
      skip: 'Skip',
      back: 'Back',
      next: 'Next',
      done: 'Done',
      closeLabel: 'Close quick guide',
      tabLegendTitle: 'Tabs at a glance',
      replayTip: 'Replay anytime via ? in the top bar or Ctrl+K.'
    },
    vi: {
      stepOf: (n, total) => `Bước ${n} / ${total}`,
      skip: 'Bỏ qua',
      back: 'Quay lại',
      next: 'Tiếp theo',
      done: 'Xong',
      closeLabel: 'Đóng hướng dẫn nhanh',
      tabLegendTitle: 'Tác dụng từng tab',
      replayTip: 'Xem lại bất cứ lúc nào qua nút ? trên thanh trên cùng hoặc Ctrl+K.'
    }
  };

  const STEPS = [
    {
      id: 'connect',
      targets: ['#sidebar .btn-connect-repo'],
      fallbackTargets: ['#welcome [data-action="connect"]'],
      needsSidebar: true,
      preferredSide: 'right',
      title: {
        en: 'Connect a repository',
        vi: 'Kết nối repository'
      },
      segments: {
        en: [
          { text: 'Paste a public GitHub URL (' },
          { code: 'owner/repo' },
          { text: ') or sign in with a GitHub account/token to add a project.' }
        ],
        vi: [
          { text: 'Dán link GitHub công khai (' },
          { code: 'owner/repo' },
          { text: ') hoặc đăng nhập bằng tài khoản/token GitHub để thêm dự án.' }
        ]
      }
    },
    {
      id: 'run',
      targets: ['#run-controls'],
      fallbackTargets: [],
      needsSidebar: false,
      preferredSide: 'bottom',
      previewChips: [
        { label: 'Run analysis', primary: true },
        { label: 'Options ▾', primary: false }
      ],
      title: {
        en: 'Run analysis',
        vi: 'Chạy phân tích'
      },
      segments: {
        en: [
          { text: 'Click ' },
          { strong: 'Run analysis' },
          { text: ' at the top right to scan and verify the architecture. Open ' },
          { strong: 'Options' },
          { text: ' to adjust scan depth or DFD export.' }
        ],
        vi: [
          { text: 'Bấm ' },
          { strong: 'Run analysis' },
          { text: ' ở góc trên phải để quét và kiểm chứng kiến trúc. Mở ' },
          { strong: 'Options' },
          { text: ' để đổi mức quét hoặc xuất DFD.' }
        ]
      }
    },
    {
      id: 'browse',
      targets: ['#sidebar .sidebar-section:not(.history-section)', '#sidebar .history-section'],
      fallbackTargets: ['#sidebar .sidebar-inner'],
      needsSidebar: true,
      preferredSide: 'right',
      title: {
        en: 'Repos & recent runs',
        vi: 'Chọn repo & xem kết quả'
      },
      segments: {
        en: [
          { text: 'Switch repositories or click any ' },
          { strong: 'Recent run' },
          { text: ' here to reopen its snapshot anytime. Once open, use ' },
          { strong: 'Scope' },
          { text: ' above the tabs to filter by module.' }
        ],
        vi: [
          { text: 'Chuyển đổi repo hoặc bấm vào bất kỳ ' },
          { strong: 'Recent run' },
          { text: ' nào tại đây để mở lại kết quả. Khi đã mở, dùng ' },
          { strong: 'Scope' },
          { text: ' phía trên tab để lọc theo module.' }
        ]
      }
    },
    {
      id: 'tabs',
      targets: ['#tabs'],
      fallbackTargets: [],
      needsSidebar: false,
      preferredSide: 'bottom',
      previewChips: [
        { label: 'Overview', primary: true },
        { label: 'Architecture', primary: false },
        { label: 'Review', primary: false },
        { label: 'Chat', primary: false }
      ],
      title: {
        en: 'What each tab does',
        vi: 'Tác dụng từng tab'
      },
      segments: {
        en: [{ text: 'After analysis finishes, explore results across these tabs:' }],
        vi: [{ text: 'Sau khi phân tích xong, xem toàn bộ kết quả qua các tab sau:' }]
      },
      tabLegend: [
        {
          tab: 'Overview',
          en: 'Health score, summary metrics & top priorities',
          vi: 'Điểm sức khỏe kiến trúc, chỉ số tổng quan & ưu tiên chính'
        },
        {
          tab: 'Architecture',
          en: 'Dependency map, Structure tree & Connections',
          vi: 'Sơ đồ phụ thuộc, cây cấu trúc & kết nối'
        },
        {
          tab: 'Review',
          en: 'Findings, AI repair proposals, Metrics & Change impact',
          vi: 'Phát hiện lỗi, gợi ý sửa AI, chỉ số & tác động thay đổi'
        },
        {
          tab: 'Chat',
          en: 'Evidence-grounded AI architecture Q&A',
          vi: 'Hỏi đáp AI dựa trên bằng chứng mã nguồn'
        },
        {
          tab: 'Compare',
          optional: true,
          en: 'Diff architecture changes across runs or PRs (2+ runs)',
          vi: 'So sánh thay đổi kiến trúc giữa các lần chạy / PR (từ 2 lần chạy)'
        }
      ]
    },
    {
      id: 'architecture',
      targets: ['#open-graph-new-tab'],
      fallbackTargets: ['#panel-graph .graph-stage-controls', '#tab-graph'],
      needsSidebar: false,
      needsTab: 'graph',
      preferredSide: 'left',
      previewChips: [
        { label: 'Architecture', primary: false },
        { label: 'Dependency map', primary: false },
        { label: '↗ New tab', primary: true }
      ],
      title: {
        en: 'Architecture map & New tab',
        vi: 'Bản đồ kiến trúc & mở New tab'
      },
      segments: {
        en: [
          { text: 'Inside ' },
          { strong: 'Architecture' },
          { text: ', explore the interactive ' },
          { strong: 'Dependency map' },
          { text: ' (plus Structure, Connections & Spring wiring). Click ' },
          { strong: 'New tab' },
          { text: ' to open the full-screen ' },
          { strong: 'Dark Graph Explorer' },
          { text: ' with physics layout, communities, node search, source preview, and PNG export.' }
        ],
        vi: [
          { text: 'Trong tab ' },
          { strong: 'Architecture' },
          { text: ', xem ' },
          { strong: 'Dependency map' },
          { text: ' tương tác (cùng Structure, Connections & Spring wiring). Bấm ' },
          { strong: 'New tab' },
          { text: ' để mở toàn màn hình ' },
          { strong: 'Dark Graph Explorer' },
          { text: ' hỗ trợ physics layout, phân cụm community, tìm node, xem mã nguồn và xuất ảnh PNG.' }
        ]
      },
      showReplayTip: true
    }
  ];

  let completedInMemory = false;
  let lang = loadInitialLang();
  let active = false;
  let currentIndex = 0;
  let autoTimer = null;
  let autoObserver = null;
  let autoPollTimer = null;
  let rafTicking = false;
  let repositionTimer = null;
  let targetWaitTimer = null;
  let sidebarSnapshot = null;
  let tabSnapshot = null;
  let previousFocus = null;

  let overlayEl = null;
  let cutoutEl = null;
  let ringEl = null;
  let badgeEl = null;
  let cardEl = null;

  function loadInitialLang() {
    try {
      const saved = localStorage.getItem(LANG_KEY);
      if (saved === 'vi' || saved === 'en') return saved;
    } catch (_) {}
    return 'en';
  }

  function saveLang(nextLang) {
    lang = nextLang === 'vi' ? 'vi' : 'en';
    try {
      localStorage.setItem(LANG_KEY, lang);
    } catch (_) {}
  }

  function readCookieCompleted() {
    try {
      return document.cookie.split(';').some(part => part.trim() === `${STORAGE_KEY}=1`);
    } catch (_) {
      return false;
    }
  }

  function hasCompleted() {
    if (completedInMemory) return true;
    try {
      if (localStorage.getItem(STORAGE_KEY) === '1') {
        completedInMemory = true;
        return true;
      }
    } catch (_) {}
    if (readCookieCompleted()) {
      completedInMemory = true;
      return true;
    }
    return false;
  }

  function markCompleted() {
    completedInMemory = true;
    try {
      localStorage.setItem(STORAGE_KEY, '1');
    } catch (_) {}
    try {
      const secure = window.location?.protocol === 'https:' ? '; Secure' : '';
      document.cookie = `${STORAGE_KEY}=1; Max-Age=31536000; Path=/; SameSite=Lax${secure}`;
    } catch (_) {}
  }

  function reset() {
    completedInMemory = false;
    try {
      localStorage.removeItem(STORAGE_KEY);
    } catch (_) {}
    try {
      document.cookie = `${STORAGE_KEY}=; Max-Age=0; Path=/; SameSite=Lax`;
    } catch (_) {}
  }

  function isBlockedForAutoStart() {
    if (document.body.classList.contains('auth-gate-active')) return true;
    if ($('welcome-auth-gate')) return true;
    if (document.querySelector('dialog[open]')) return true;
    const tool = $('workbench-tool');
    if (tool && !tool.hidden) return true;
    return false;
  }

  function isWorkspaceOnline() {
    if (window.EvoApp?.state?.online === true) return true;
    const dot = $('connection-dot');
    return Boolean(dot && dot.classList.contains('online'));
  }

  function isElementVisible(el) {
    if (!el || !el.isConnected) return false;
    if (el.hidden) return false;
    const style = window.getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') return false;
    const rect = el.getBoundingClientRect();
    return rect.width > 1 && rect.height > 1;
  }

  function resolveTargets(step) {
    const pick = list => {
      const els = [];
      for (const sel of list || []) {
        const el = document.querySelector(sel);
        if (isElementVisible(el)) els.push(el);
      }
      return els;
    };
    let els = pick(step.targets);
    if (!els.length && step.fallbackTargets?.length) {
      els = pick(step.fallbackTargets);
    }
    if (!els.length) return { elements: [], rect: null };

    let left = Infinity;
    let top = Infinity;
    let right = -Infinity;
    let bottom = -Infinity;
    for (const el of els) {
      const r = el.getBoundingClientRect();
      left = Math.min(left, r.left);
      top = Math.min(top, r.top);
      right = Math.max(right, r.right);
      bottom = Math.max(bottom, r.bottom);
    }
    const clampedLeft = Math.max(4, left);
    const clampedTop = Math.max(4, top);
    const clampedRight = Math.min(window.innerWidth - 4, right);
    const clampedBottom = Math.min(window.innerHeight - 4, bottom);
    const width = Math.max(0, clampedRight - clampedLeft);
    const height = Math.max(0, clampedBottom - clampedTop);
    if (width < 4 || height < 4) return { elements: [], rect: null };

    return {
      elements: els,
      rect: {
        left: clampedLeft,
        top: clampedTop,
        right: clampedRight,
        bottom: clampedBottom,
        width,
        height
      }
    };
  }

  function syncSidebarAria() {
    const shell = document.querySelector('.app-shell');
    const toggle = $('sidebar-toggle');
    const sidebar = $('sidebar');
    if (!shell || !toggle || !sidebar) return;
    const expanded = isMobile()
      ? shell.classList.contains('mobile-sidebar-open')
      : !shell.classList.contains('sidebar-collapsed');
    toggle.setAttribute('aria-expanded', String(expanded));
    sidebar.inert = !expanded;
  }

  function ensureSidebarForStep(needsSidebar) {
    const shell = document.querySelector('.app-shell');
    if (!shell) return false;
    if (needsSidebar) {
      if (!sidebarSnapshot) {
        sidebarSnapshot = {
          wasCollapsed: shell.classList.contains('sidebar-collapsed'),
          wasMobileOpen: shell.classList.contains('mobile-sidebar-open'),
          wasRail: window.EvoSidebar?.isRail ? Boolean(window.EvoSidebar.isRail()) : shell.classList.contains('sidebar-rail')
        };
      }
      let changed = false;
      if (isMobile()) {
        if (!shell.classList.contains('mobile-sidebar-open')) {
          shell.classList.add('mobile-sidebar-open');
          changed = true;
        }
      } else {
        if (shell.classList.contains('sidebar-collapsed')) {
          shell.classList.remove('sidebar-collapsed');
          changed = true;
        }
        if (shell.classList.contains('sidebar-rail') || window.EvoSidebar?.isRail?.()) {
          if (window.EvoSidebar?.setRail) window.EvoSidebar.setRail(false, false);
          else shell.classList.remove('sidebar-rail');
          changed = true;
        }
      }
      if (changed) syncSidebarAria();
      return changed;
    }
    return restoreSidebarState();
  }

  function restoreSidebarState() {
    if (!sidebarSnapshot) return false;
    const shell = document.querySelector('.app-shell');
    if (!shell) {
      sidebarSnapshot = null;
      return false;
    }
    const { wasCollapsed, wasMobileOpen, wasRail } = sidebarSnapshot;
    sidebarSnapshot = null;
    let changed = false;
    if (shell.classList.contains('sidebar-collapsed') !== wasCollapsed) {
      shell.classList.toggle('sidebar-collapsed', wasCollapsed);
      changed = true;
    }
    if (shell.classList.contains('mobile-sidebar-open') !== wasMobileOpen) {
      shell.classList.toggle('mobile-sidebar-open', wasMobileOpen);
      changed = true;
    }
    if (!isMobile()) {
      const currentlyRail = window.EvoSidebar?.isRail ? Boolean(window.EvoSidebar.isRail()) : shell.classList.contains('sidebar-rail');
      if (currentlyRail !== Boolean(wasRail)) {
        if (window.EvoSidebar?.setRail) window.EvoSidebar.setRail(Boolean(wasRail), false);
        else shell.classList.toggle('sidebar-rail', Boolean(wasRail));
        changed = true;
      }
    }
    if (changed) syncSidebarAria();
    return changed;
  }

  function clearTargetWait() {
    if (targetWaitTimer) {
      clearInterval(targetWaitTimer);
      targetWaitTimer = null;
    }
  }

  function canSwitchTab() {
    const ws = $('analysis-workspace');
    return Boolean(ws && !ws.hidden && window.EvoApp?.state?.graph && typeof window.EvoApp?.loadTab === 'function');
  }

  function restoreTabState() {
    if (tabSnapshot === null) return false;
    const prevTab = tabSnapshot;
    tabSnapshot = null;
    if (canSwitchTab() && window.EvoApp.state.tab !== prevTab) {
      Promise.resolve(window.EvoApp.loadTab(prevTab)).catch(() => {});
      return true;
    }
    return false;
  }

  function ensureTabForStep(needsTab) {
    if (needsTab) {
      if (!canSwitchTab()) return false;
      if (window.EvoApp.state.tab !== needsTab) {
        if (tabSnapshot === null) tabSnapshot = window.EvoApp.state.tab || 'overview';
        Promise.resolve(window.EvoApp.loadTab(needsTab)).catch(() => {});
        return true;
      }
      return false;
    }
    return restoreTabState();
  }

  function buildRichSegments(parent, segments) {
    parent.textContent = '';
    for (const seg of segments || []) {
      if (seg.strong) {
        const b = document.createElement('strong');
        b.textContent = seg.strong;
        parent.append(b);
      } else if (seg.code) {
        const c = document.createElement('code');
        c.textContent = seg.code;
        parent.append(c);
      } else if (seg.text) {
        parent.append(document.createTextNode(seg.text));
      }
    }
  }

  function createSvgOverlay() {
    const wrap = document.createElement('div');
    wrap.className = 'evo-tour-overlay';
    wrap.setAttribute('aria-hidden', 'true');

    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('class', 'evo-tour-svg');
    svg.setAttribute('width', '100%');
    svg.setAttribute('height', '100%');

    const defs = document.createElementNS(SVG_NS, 'defs');
    const mask = document.createElementNS(SVG_NS, 'mask');
    mask.setAttribute('id', 'evo-tour-mask');

    const maskBg = document.createElementNS(SVG_NS, 'rect');
    maskBg.setAttribute('x', '0');
    maskBg.setAttribute('y', '0');
    maskBg.setAttribute('width', '100%');
    maskBg.setAttribute('height', '100%');
    maskBg.setAttribute('fill', 'white');

    const hole = document.createElementNS(SVG_NS, 'rect');
    hole.setAttribute('id', 'evo-tour-cutout');
    hole.setAttribute('x', '0');
    hole.setAttribute('y', '0');
    hole.setAttribute('width', '0');
    hole.setAttribute('height', '0');
    hole.setAttribute('rx', '12');
    hole.setAttribute('fill', 'black');

    mask.append(maskBg, hole);
    defs.append(mask);

    const backdrop = document.createElementNS(SVG_NS, 'rect');
    backdrop.setAttribute('class', 'evo-tour-backdrop');
    backdrop.setAttribute('x', '0');
    backdrop.setAttribute('y', '0');
    backdrop.setAttribute('width', '100%');
    backdrop.setAttribute('height', '100%');
    backdrop.setAttribute('mask', 'url(#evo-tour-mask)');

    backdrop.addEventListener('click', () => stop(true));

    svg.append(defs, backdrop);
    wrap.append(svg);

    cutoutEl = hole;
    return wrap;
  }

  function ensureDom() {
    if (overlayEl) return;

    overlayEl = createSvgOverlay();

    ringEl = document.createElement('div');
    ringEl.className = 'evo-tour-ring';
    ringEl.setAttribute('aria-hidden', 'true');

    badgeEl = document.createElement('span');
    badgeEl.className = 'evo-tour-badge';
    badgeEl.textContent = '1';
    ringEl.append(badgeEl);

    cardEl = document.createElement('div');
    cardEl.className = 'evo-tour-card';
    cardEl.setAttribute('role', 'dialog');
    cardEl.setAttribute('aria-modal', 'true');
    cardEl.setAttribute('aria-labelledby', 'evo-tour-title');
    cardEl.setAttribute('aria-describedby', 'evo-tour-desc');
    cardEl.tabIndex = -1;

    document.body.append(overlayEl, ringEl, cardEl);
  }

  function renderCard(step, index, hasTarget) {
    const t = COPY[lang] || COPY.en;
    const total = STEPS.length;
    cardEl.textContent = '';

    // Header
    const head = document.createElement('div');
    head.className = 'evo-tour-head';

    const headLeft = document.createElement('div');
    headLeft.className = 'evo-tour-head-left';
    const pill = document.createElement('span');
    pill.className = 'evo-tour-step-pill';
    pill.textContent = t.stepOf(index + 1, total);
    headLeft.append(pill);

    const headActions = document.createElement('div');
    headActions.className = 'evo-tour-head-actions';

    const langGroup = document.createElement('div');
    langGroup.className = 'evo-tour-lang';
    langGroup.setAttribute('role', 'group');
    langGroup.setAttribute('aria-label', 'Language');

    for (const code of ['en', 'vi']) {
      const lb = document.createElement('button');
      lb.type = 'button';
      lb.textContent = code.toUpperCase();
      lb.setAttribute('aria-pressed', String(lang === code));
      lb.addEventListener('click', () => {
        if (lang === code) return;
        saveLang(code);
        showStep(currentIndex, { skipScroll: true });
      });
      langGroup.append(lb);
    }

    const closeBtn = document.createElement('button');
    closeBtn.type = 'button';
    closeBtn.className = 'evo-tour-close';
    closeBtn.setAttribute('aria-label', t.closeLabel);
    closeBtn.textContent = '×';
    closeBtn.addEventListener('click', () => stop(true));

    headActions.append(langGroup, closeBtn);
    head.append(headLeft, headActions);
    cardEl.append(head);

    // Title + Description
    const title = document.createElement('h3');
    title.id = 'evo-tour-title';
    title.className = 'evo-tour-title';
    title.textContent = step.title[lang] || step.title.en;
    cardEl.append(title);

    const desc = document.createElement('p');
    desc.id = 'evo-tour-desc';
    desc.className = 'evo-tour-desc';
    let segs = step.segments[lang] || step.segments.en;
    if (step.id === 'run' && !hasTarget) {
      segs = lang === 'vi'
        ? [
            { text: 'Sau khi chọn repo, nút ' },
            { strong: 'Run analysis' },
            { text: ' và ' },
            { strong: 'Options' },
            { text: ' sẽ hiện ở góc trên phải để quét kiến trúc hoặc đổi mức quét.' }
          ]
        : [
            { text: 'Once you select a repository, ' },
            { strong: 'Run analysis' },
            { text: ' and ' },
            { strong: 'Options' },
            { text: ' appear at the top right to scan or adjust depth and DFD export.' }
          ];
    } else if (step.id === 'architecture' && !hasTarget) {
      segs = lang === 'vi'
        ? [
            { text: 'Sau khi mở kết quả phân tích, vào ' },
            { strong: 'Architecture → Dependency map' },
            { text: ' rồi bấm ' },
            { strong: 'New tab' },
            { text: ' để mở toàn màn hình ' },
            { strong: 'Dark Graph Explorer' },
            { text: ' với physics layout, phân cụm community, xem mã nguồn và xuất ảnh PNG.' }
          ]
        : [
            { text: 'Once an analysis opens, go to ' },
            { strong: 'Architecture → Dependency map' },
            { text: ' and click ' },
            { strong: 'New tab' },
            { text: ' to launch the full-screen ' },
            { strong: 'Dark Graph Explorer' },
            { text: ' with physics layout, communities, source preview, and PNG export.' }
          ];
    }
    const visibleTabs = hasTarget && step.id === 'tabs'
      ? new Set([...document.querySelectorAll('#tabs [role="tab"]:not([hidden])')].map(n => n.textContent.trim()))
      : null;
    const activeLegend = Array.isArray(step.tabLegend)
      ? (visibleTabs && visibleTabs.size
          ? step.tabLegend.filter(row => visibleTabs.has(row.tab))
          : step.tabLegend)
      : [];
    if (step.id === 'tabs' && activeLegend.length) {
      segs = lang === 'vi'
        ? [{ text: `Sau khi phân tích xong, xem toàn bộ kết quả qua ${activeLegend.length} tab sau:` }]
        : [{ text: `After analysis finishes, explore results across these ${activeLegend.length} tabs:` }];
    }
    buildRichSegments(desc, segs);
    cardEl.append(desc);

    // Preview chips if target is currently hidden on empty workspace
    if (!hasTarget && Array.isArray(step.previewChips) && step.previewChips.length) {
      const strip = document.createElement('div');
      strip.className = 'evo-tour-preview-chips';
      strip.setAttribute('aria-hidden', 'true');
      for (const chip of step.previewChips) {
        const c = document.createElement('span');
        c.className = 'evo-tour-chip' + (chip.primary ? ' is-primary' : '');
        c.textContent = chip.label;
        strip.append(c);
      }
      cardEl.append(strip);
    }

    // Tab legend in Step 4 (dynamically reflects visible tabs when workspace is open)
    if (activeLegend.length) {
      const list = document.createElement('ul');
      list.className = 'evo-tour-tab-legend';
      list.setAttribute('aria-label', t.tabLegendTitle);
      for (const row of activeLegend) {
        const li = document.createElement('li');
        const tag = document.createElement('span');
        tag.className = 'evo-tour-tab-tag';
        tag.textContent = row.tab;
        const text = document.createElement('span');
        text.textContent = row[lang] || row.en;
        li.append(tag, text);
        list.append(li);
      }
      cardEl.append(list);
    }

    if (step.showReplayTip) {
      const tip = document.createElement('p');
      tip.className = 'evo-tour-tip-note';
      tip.textContent = t.replayTip;
      cardEl.append(tip);
    }

    // Footer
    const foot = document.createElement('div');
    foot.className = 'evo-tour-foot';

    const dots = document.createElement('div');
    dots.className = 'evo-tour-dots';
    dots.setAttribute('aria-label', 'Tour progress');
    STEPS.forEach((_, idx) => {
      const dot = document.createElement('button');
      dot.type = 'button';
      dot.className = 'evo-tour-dot' + (idx === index ? ' is-active' : '');
      dot.setAttribute('aria-label', t.stepOf(idx + 1, total));
      dot.setAttribute('aria-current', idx === index ? 'step' : 'false');
      dot.addEventListener('click', () => goTo(idx));
      dots.append(dot);
    });

    const actions = document.createElement('div');
    actions.className = 'evo-tour-actions';

    if (index < total - 1) {
      const skipBtn = document.createElement('button');
      skipBtn.type = 'button';
      skipBtn.className = 'evo-tour-btn is-ghost';
      skipBtn.textContent = t.skip;
      skipBtn.addEventListener('click', () => stop(true));
      actions.append(skipBtn);
    }

    if (index > 0) {
      const backBtn = document.createElement('button');
      backBtn.type = 'button';
      backBtn.className = 'evo-tour-btn';
      backBtn.textContent = t.back;
      backBtn.addEventListener('click', prev);
      actions.append(backBtn);
    }

    const nextBtn = document.createElement('button');
    nextBtn.type = 'button';
    nextBtn.className = 'evo-tour-btn is-primary';
    nextBtn.textContent = index === total - 1 ? t.done : t.next;
    nextBtn.addEventListener('click', () => {
      if (index === total - 1) stop(true);
      else next();
    });
    actions.append(nextBtn);

    foot.append(dots, actions);
    cardEl.append(foot);
  }

  function applySpotlightAndPosition(step, index, rect) {
    const vw = window.innerWidth;
    const vh = window.innerHeight;

    if (rect) {
      const x = Math.max(4, rect.left - SPOTLIGHT_PAD);
      const y = Math.max(4, rect.top - SPOTLIGHT_PAD);
      const w = Math.min(vw - x - 4, rect.width + SPOTLIGHT_PAD * 2);
      const h = Math.min(vh - y - 4, rect.height + SPOTLIGHT_PAD * 2);

      cutoutEl.setAttribute('x', x.toFixed(1));
      cutoutEl.setAttribute('y', y.toFixed(1));
      cutoutEl.setAttribute('width', w.toFixed(1));
      cutoutEl.setAttribute('height', h.toFixed(1));

      ringEl.style.left = `${x.toFixed(1)}px`;
      ringEl.style.top = `${y.toFixed(1)}px`;
      ringEl.style.width = `${w.toFixed(1)}px`;
      ringEl.style.height = `${h.toFixed(1)}px`;
      badgeEl.textContent = String(index + 1);
      ringEl.classList.add('is-visible');

      positionCardNearRect({ left: x, top: y, right: x + w, bottom: y + h, width: w, height: h }, step.preferredSide);
    } else {
      cutoutEl.setAttribute('x', String(Math.round(vw / 2)));
      cutoutEl.setAttribute('y', String(Math.round(vh / 2)));
      cutoutEl.setAttribute('width', '0');
      cutoutEl.setAttribute('height', '0');
      ringEl.classList.remove('is-visible');

      // Centered fallback when target element is hidden on an empty workspace
      const cardRect = cardEl.getBoundingClientRect();
      const left = Math.max(VIEWPORT_PAD, (vw - cardRect.width) / 2);
      const top = Math.max(VIEWPORT_PAD, (vh - cardRect.height) / 2);
      cardEl.style.left = `${Math.round(left)}px`;
      cardEl.style.top = `${Math.round(top)}px`;
    }
  }

  function positionCardNearRect(targetRect, preferredSide) {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const cardRect = cardEl.getBoundingClientRect();
    const cw = cardRect.width || 360;
    const ch = cardRect.height || 220;
    const gap = 14;

    const fitsRight = targetRect.right + gap + cw + VIEWPORT_PAD <= vw;
    const fitsLeft = targetRect.left - gap - cw - VIEWPORT_PAD >= 0;
    const fitsBottom = targetRect.bottom + gap + ch + VIEWPORT_PAD <= vh;
    const fitsTop = targetRect.top - gap - ch - VIEWPORT_PAD >= 0;

    let side = preferredSide || 'bottom';
    const order = side === 'right'
      ? ['right', 'bottom', 'top', 'left']
      : side === 'left'
        ? ['left', 'bottom', 'top', 'right']
        : side === 'top'
          ? ['top', 'bottom', 'right', 'left']
          : ['bottom', 'top', 'right', 'left'];

    const fitMap = { right: fitsRight, left: fitsLeft, bottom: fitsBottom, top: fitsTop };
    const chosen = order.find(s => fitMap[s]) || null;

    let left;
    let top;

    if (chosen === 'right') {
      left = targetRect.right + gap;
      top = targetRect.top;
    } else if (chosen === 'left') {
      left = targetRect.left - cw - gap;
      top = targetRect.top;
    } else if (chosen === 'top') {
      left = targetRect.left;
      top = targetRect.top - ch - gap;
    } else if (chosen === 'bottom') {
      left = targetRect.left + targetRect.width - cw;
      if (left < targetRect.left && targetRect.left + cw + VIEWPORT_PAD <= vw) {
        left = targetRect.left;
      }
      top = targetRect.bottom + gap;
    } else {
      left = (vw - cw) / 2;
      top = (vh - ch) / 2;
    }

    left = Math.max(VIEWPORT_PAD, Math.min(vw - cw - VIEWPORT_PAD, left));
    top = Math.max(VIEWPORT_PAD, Math.min(vh - ch - VIEWPORT_PAD, top));

    cardEl.style.left = `${Math.round(left)}px`;
    cardEl.style.top = `${Math.round(top)}px`;
  }

  function showStep(index, opts = {}) {
    if (!active) return;
    currentIndex = Math.max(0, Math.min(STEPS.length - 1, index));
    const step = STEPS[currentIndex];
    const stepIdx = currentIndex;

    clearTargetWait();
    const sidebarChanged = ensureSidebarForStep(Boolean(step.needsSidebar));
    ensureTabForStep(step.needsTab || null);
    clearTimeout(repositionTimer);

    const hasPrimaryTarget = () => (step.targets || []).some(sel => isElementVisible(document.querySelector(sel)));

    const finalize = (innerOpts = opts) => {
      if (!active || currentIndex !== stepIdx) return;
      const { elements, rect } = resolveTargets(step);
      if (elements[0] && !innerOpts.skipScroll) {
        try {
          elements[0].scrollIntoView({
            behavior: reducedMotion() ? 'auto' : 'smooth',
            block: 'nearest',
            inline: 'nearest'
          });
        } catch (_) {}
      }

      renderCard(step, currentIndex, Boolean(rect));
      const refreshed = resolveTargets(step).rect;
      applySpotlightAndPosition(step, currentIndex, refreshed);

      overlayEl.classList.add('is-open');
      cardEl.classList.add('is-open');

      if (!innerOpts.skipFocus) {
        const primary = cardEl.querySelector('.evo-tour-btn.is-primary');
        if (primary) primary.focus({ preventScroll: true });
        else cardEl.focus({ preventScroll: true });
      }
    };

    const startAndTrack = () => {
      finalize(opts);
      if (step.needsTab && canSwitchTab() && !hasPrimaryTarget()) {
        let attempts = 0;
        targetWaitTimer = setInterval(() => {
          attempts++;
          if (!active || currentIndex !== stepIdx || attempts > 30) {
            clearTargetWait();
            return;
          }
          if (hasPrimaryTarget()) {
            clearTargetWait();
            finalize({ skipFocus: true, skipScroll: true });
          }
        }, 100);
      }
    };

    if (sidebarChanged) {
      repositionTimer = setTimeout(startAndTrack, reducedMotion() ? 20 : 220);
    } else {
      startAndTrack();
    }
  }

  function handleViewportChange() {
    if (!active || rafTicking) return;
    rafTicking = true;
    requestAnimationFrame(() => {
      rafTicking = false;
      if (!active) return;
      const step = STEPS[currentIndex];
      const { rect } = resolveTargets(step);
      applySpotlightAndPosition(step, currentIndex, rect);
    });
  }

  function handleKeyDown(e) {
    if (!active) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      stop(true);
      return;
    }
    if (e.key === 'ArrowRight') {
      e.preventDefault();
      if (currentIndex < STEPS.length - 1) next();
      else stop(true);
      return;
    }
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      if (currentIndex > 0) prev();
      return;
    }
    if (e.key === 'Tab' && cardEl) {
      const focusable = [...cardEl.querySelectorAll('button:not(:disabled), [tabindex]:not([tabindex="-1"])')];
      if (!focusable.length) {
        e.preventDefault();
        cardEl.focus();
        return;
      }
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      if (e.shiftKey) {
        if (document.activeElement === first || !cardEl.contains(document.activeElement)) {
          e.preventDefault();
          last.focus();
        }
      } else if (document.activeElement === last || !cardEl.contains(document.activeElement)) {
        e.preventDefault();
        first.focus();
      }
    }
  }

  function handlePageHide() {
    if (active) markCompleted();
  }

  function start(opts = {}) {
    const force = Boolean(opts.force);
    if (active) return true;
    if (document.body.classList.contains('auth-gate-active') || $('welcome-auth-gate')) return false;
    if (!force && (hasCompleted() || isBlockedForAutoStart())) return false;

    clearAutoLaunchWatchers();
    previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    ensureDom();

    active = true;
    currentIndex = 0;

    window.addEventListener('resize', handleViewportChange);
    window.addEventListener('scroll', handleViewportChange, { passive: true, capture: true });
    document.addEventListener('keydown', handleKeyDown, true);
    window.addEventListener('pagehide', handlePageHide);

    showStep(0);
    return true;
  }

  function stop(completed = true) {
    if (!active) return;
    active = false;
    clearTimeout(repositionTimer);
    clearTargetWait();

    if (completed) markCompleted();

    window.removeEventListener('resize', handleViewportChange);
    window.removeEventListener('scroll', handleViewportChange, true);
    document.removeEventListener('keydown', handleKeyDown, true);
    window.removeEventListener('pagehide', handlePageHide);

    restoreSidebarState();
    restoreTabState();

    if (overlayEl) {
      overlayEl.classList.remove('is-open');
      overlayEl.remove();
      overlayEl = null;
      cutoutEl = null;
    }
    if (ringEl) {
      ringEl.classList.remove('is-visible');
      ringEl.remove();
      ringEl = null;
      badgeEl = null;
    }
    if (cardEl) {
      cardEl.classList.remove('is-open');
      cardEl.remove();
      cardEl = null;
    }

    if (previousFocus && previousFocus.isConnected && !previousFocus.closest('.evo-tour-card')) {
      try { previousFocus.focus({ preventScroll: true }); } catch (_) {}
    } else {
      $('tour-trigger')?.focus?.({ preventScroll: true });
    }
    previousFocus = null;
  }

  function next() {
    if (!active) return;
    if (currentIndex < STEPS.length - 1) showStep(currentIndex + 1);
    else stop(true);
  }

  function prev() {
    if (!active) return;
    if (currentIndex > 0) showStep(currentIndex - 1);
  }

  function goTo(index) {
    if (!active) return;
    showStep(index);
  }

  function clearAutoLaunchWatchers() {
    if (autoTimer) {
      clearTimeout(autoTimer);
      autoTimer = null;
    }
    if (autoPollTimer) {
      clearInterval(autoPollTimer);
      autoPollTimer = null;
    }
    if (autoObserver) {
      autoObserver.disconnect();
      autoObserver = null;
    }
    document.removeEventListener('evo:auth-changed', evaluateAutoLaunch);
  }

  function evaluateAutoLaunch() {
    if (active || hasCompleted()) {
      clearAutoLaunchWatchers();
      return;
    }
    if (!isWorkspaceOnline() || isBlockedForAutoStart()) {
      if (autoTimer) {
        clearTimeout(autoTimer);
        autoTimer = null;
      }
      return;
    }
    if (autoTimer) return;
    autoTimer = setTimeout(() => {
      autoTimer = null;
      if (!active && !hasCompleted() && isWorkspaceOnline() && !isBlockedForAutoStart()) {
        start({ force: false });
      }
    }, 550);
  }

  function setupAutoLaunch() {
    if (hasCompleted()) return;

    document.addEventListener('evo:auth-changed', evaluateAutoLaunch);

    if (typeof MutationObserver === 'function' && document.body) {
      autoObserver = new MutationObserver(evaluateAutoLaunch);
      autoObserver.observe(document.body, { attributes: true, attributeFilter: ['class'] });
    }

    let checks = 0;
    autoPollTimer = setInterval(() => {
      checks++;
      evaluateAutoLaunch();
      if (active || hasCompleted() || checks >= 60) {
        if (autoPollTimer) {
          clearInterval(autoPollTimer);
          autoPollTimer = null;
        }
      }
    }, 250);

    evaluateAutoLaunch();
  }

  function init() {
    $('tour-trigger')?.addEventListener('click', () => start({ force: true }));
    setupAutoLaunch();
  }

  window.EvoTour = {
    start,
    stop,
    next,
    prev,
    goTo,
    reset,
    hasCompleted,
    isActive: () => active
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init, { once: true });
  } else {
    init();
  }
})();
