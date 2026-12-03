/**
 * fqnovel-unidbg Admin Console — 共享核心模块
 * 墨阁 · Ink Chamber / Version 3.0.0
 *
 * 设计约束：
 *  - 仅使用 /api/admin/* 既有端点，路径 / 参数 / 响应字段与 AdminController 保持一致。
 *  - 鉴权沿用 sessionStorage(admin_auth / admin_auth_time / admin_token) + X-Admin-Token 头，
 *    401 时清除本地状态并回到登录页（流程与旧版一致，仅补充回跳地址）。
 *  - 本文件不依赖 public.js，可独立工作；对外同时暴露 window.Admin 与旧版全局函数名。
 */
(function () {
  'use strict';

  /* ============================================================
     常量
     ============================================================ */
  var API_BASE = '/api/admin';
  var AUTH_KEY = 'admin_auth';
  var AUTH_TIME_KEY = 'admin_auth_time';
  var TOKEN_KEY = 'admin_token';
  var THEME_KEY = 'admin-theme';
  var AUTH_TTL_MS = 24 * 60 * 60 * 1000;
  var DEFAULT_TIMEOUT = 20000;
  var PAGE = (location.pathname.split('/').pop() || 'index.html');
  var PUBLIC_PAGES = { 'login.html': 1, 'index.html': 1, '': 1 };

  /* ============================================================
     DOM / 文本工具
     ============================================================ */
  function $(id) { return document.getElementById(id); }
  function qs(sel, ctx) { return (ctx || document).querySelector(sel); }
  function qsa(sel, ctx) { return Array.prototype.slice.call((ctx || document).querySelectorAll(sel)); }

  var ESCAPE_MAP = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  function escapeHtml(value) {
    if (value === null || value === undefined) return '';
    return String(value).replace(/[&<>"']/g, function (ch) { return ESCAPE_MAP[ch]; });
  }

  function formatBytes(bytes) {
    if (bytes === null || bytes === undefined || isNaN(bytes)) return '--';
    var n = Number(bytes);
    if (n === 0) return '0 B';
    var units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'];
    var i = Math.min(Math.floor(Math.log(Math.abs(n)) / Math.log(1024)), units.length - 1);
    if (i < 0) i = 0;
    return (n / Math.pow(1024, i)).toFixed(i > 0 ? 1 : 0) + ' ' + units[i];
  }

  function formatPercent(pct) {
    if (pct === null || pct === undefined || pct === '' || isNaN(pct)) return '--';
    var n = Number(pct);
    return (Math.round(n * 10) / 10) + '%';
  }

  function formatUptime(ms) {
    if (ms === null || ms === undefined || isNaN(ms)) return '--';
    var totalSec = Math.floor(Number(ms) / 1000);
    var d = Math.floor(totalSec / 86400);
    var h = Math.floor((totalSec % 86400) / 3600);
    var m = Math.floor((totalSec % 3600) / 60);
    var s = totalSec % 60;
    var parts = [];
    if (d > 0) parts.push(d + 'd');
    if (h > 0) parts.push(h + 'h');
    if (m > 0) parts.push(m + 'm');
    parts.push(s + 's');
    return parts.join(' ');
  }

  function formatNumber(n) {
    if (n === null || n === undefined || isNaN(n)) return '--';
    return Number(n).toLocaleString('zh-CN');
  }

  function pad2(n) { return n < 10 ? '0' + n : String(n); }

  function formatClock(date) {
    var d = date || new Date();
    return pad2(d.getHours()) + ':' + pad2(d.getMinutes()) + ':' + pad2(d.getSeconds());
  }

  function relativeTime(ts) {
    if (!ts) return '--';
    var diff = Date.now() - Number(ts);
    if (diff < 0) diff = 0;
    if (diff < 5000) return '刚刚';
    if (diff < 60000) return Math.floor(diff / 1000) + ' 秒前';
    if (diff < 3600000) return Math.floor(diff / 60000) + ' 分钟前';
    return formatClock(new Date(Number(ts)));
  }

  /* ============================================================
     认证守卫（流程与旧版一致）
     ============================================================ */
  function getAdminToken() { return sessionStorage.getItem(TOKEN_KEY) || ''; }

  function clearAuth() {
    try {
      sessionStorage.removeItem(TOKEN_KEY);
      sessionStorage.removeItem(AUTH_KEY);
      sessionStorage.removeItem(AUTH_TIME_KEY);
    } catch (e) { /* sessionStorage 不可用时静默 */ }
  }

  function safeNext() {
    var next = location.pathname + location.search;
    return /^\/admin\/[A-Za-z0-9._-]+\.html(\?[^#]*)?$/.test(next) ? next : '/admin/dashboard.html';
  }

  function loginUrl() {
    return '/admin/login.html?next=' + encodeURIComponent(safeNext());
  }

  function isAuthed() {
    if (sessionStorage.getItem(AUTH_KEY) !== '1') return false;
    var authTime = parseInt(sessionStorage.getItem(AUTH_TIME_KEY), 10);
    if (authTime && Date.now() - authTime > AUTH_TTL_MS) {
      clearAuth();
      return false;
    }
    return true;
  }

  function requireAuth() {
    if (PUBLIC_PAGES[PAGE]) return true;
    if (!isAuthed()) {
      location.replace(loginUrl());
      return false;
    }
    return true;
  }

  function onUnauthorized() {
    clearAuth();
    if (!PUBLIC_PAGES[PAGE]) location.replace(loginUrl());
  }

  /* ============================================================
     主题（默认跟随系统，可显式覆盖）
     ============================================================ */
  function prefersLight() {
    return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches);
  }

  function storedTheme() {
    try {
      var t = localStorage.getItem(THEME_KEY);
      if (t === 'light' || t === 'dark') return t;
      var legacy = localStorage.getItem('theme');
      if (legacy === 'light' || legacy === 'dark') return legacy;
    } catch (e) { /* ignore */ }
    return null;
  }

  function effectiveTheme() { return storedTheme() || (prefersLight() ? 'light' : 'dark'); }

  function applyTheme(theme, persist) {
    var root = document.documentElement;
    if (persist) {
      root.setAttribute('data-theme', theme);
      try {
        localStorage.setItem(THEME_KEY, theme);
        localStorage.setItem('theme', theme); /* 与前台保持同一偏好键 */
      } catch (e) { /* ignore */ }
    } else if (storedTheme()) {
      root.setAttribute('data-theme', theme);
    }
    syncThemeControls(theme);
  }

  function syncThemeControls(theme) {
    var t = theme || effectiveTheme();
    qsa('[data-theme-toggle]').forEach(function (btn) {
      btn.setAttribute('data-mode', t);
      btn.setAttribute('aria-label', t === 'light' ? '切换到深色主题' : '切换到浅色主题');
      btn.setAttribute('title', t === 'light' ? '切换到深色主题' : '切换到浅色主题');
    });
    var meta = qs('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', t === 'light' ? '#F7F2E7' : '#202027');
  }

  function toggleAdminTheme() {
    var next = effectiveTheme() === 'light' ? 'dark' : 'light';
    applyTheme(next, true);
    var btn = qs('[data-theme-toggle]');
    if (btn) btn.blur();
  }

  if (window.matchMedia) {
    var mql = window.matchMedia('(prefers-color-scheme: light)');
    var onSchemeChange = function () { if (!storedTheme()) syncThemeControls(prefersLight() ? 'light' : 'dark'); };
    if (mql.addEventListener) mql.addEventListener('change', onSchemeChange);
    else if (mql.addListener) mql.addListener(onSchemeChange);
  }

  /* ============================================================
     Toast
     ============================================================ */
  var TOAST_ICONS = { success: '\u2713', error: '\u2715', info: '\u2139', warning: '!' };
  var TOAST_LIMIT = 4;

  function toastContainer() {
    var el = qs('.toast-container');
    if (!el) {
      el = document.createElement('div');
      el.className = 'toast-container';
      el.setAttribute('role', 'status');
      el.setAttribute('aria-live', 'polite');
      document.body.appendChild(el);
    }
    return el;
  }

  function dismissToast(node) {
    if (!node || node.dataset.leaving === '1') return;
    node.dataset.leaving = '1';
    node.classList.add('leaving');
    setTimeout(function () { if (node.parentNode) node.parentNode.removeChild(node); }, 240);
  }

  function showToast(message, type, duration) {
    var kind = TOAST_ICONS[type] ? type : 'info';
    var container = toastContainer();
    var node = document.createElement('div');
    node.className = 'toast ' + kind;
    node.innerHTML =
      '<span class="toast-icon" aria-hidden="true">' + TOAST_ICONS[kind] + '</span>' +
      '<span class="toast-message">' + escapeHtml(message) + '</span>' +
      '<button type="button" class="toast-close" aria-label="关闭提示">&times;</button>';
    container.appendChild(node);
    while (container.children.length > TOAST_LIMIT) container.removeChild(container.firstElementChild);
    qs('.toast-close', node).addEventListener('click', function () { dismissToast(node); });
    var timer = setTimeout(function () { dismissToast(node); }, duration || 4200);
    node.addEventListener('mouseenter', function () { clearTimeout(timer); });
    node.addEventListener('mouseleave', function () { timer = setTimeout(function () { dismissToast(node); }, 1600); });
  }

  /* ============================================================
     加载遮罩
     ============================================================ */
  var loadingCount = 0;

  function loadingOverlay() {
    var el = qs('.loading-overlay');
    if (!el) {
      el = document.createElement('div');
      el.className = 'loading-overlay hidden';
      el.innerHTML = '<div class="loading-spinner" role="status" aria-label="加载中"></div>';
      document.body.appendChild(el);
    }
    return el;
  }

  function showLoading() {
    loadingCount++;
    loadingOverlay().classList.remove('hidden');
  }

  function hideLoading() {
    loadingCount = Math.max(0, loadingCount - 1);
    if (loadingCount === 0) loadingOverlay().classList.add('hidden');
  }

  /* ============================================================
     确认对话框（Promise<boolean>）
     ============================================================ */
  function confirmDialog(title, message, options) {
    var opts = options || {};
    return new Promise(function (resolve) {
      var overlay = document.createElement('div');
      overlay.className = 'confirm-overlay';
      overlay.innerHTML =
        '<div class="confirm-dialog' + (opts.danger ? ' danger' : '') + '" role="dialog" aria-modal="true">' +
        '<h3>' +
        '<svg class="ic" aria-hidden="true"><use href="#i-alert"></use></svg>' +
        escapeHtml(title) +
        '</h3>' +
        '<p>' + escapeHtml(message) + '</p>' +
        '<div class="confirm-actions">' +
        '<button type="button" class="btn" data-act="cancel">' + escapeHtml(opts.cancelText || '取消') + '</button>' +
        '<button type="button" class="btn ' + (opts.danger ? 'btn-danger' : 'btn-primary') + '" data-act="ok">' +
        escapeHtml(opts.confirmText || '确认') + '</button>' +
        '</div></div>';

      var lastFocus = document.activeElement;
      document.body.appendChild(overlay);

      var dialog = qs('.confirm-dialog', overlay);
      var cancelBtn = qs('[data-act="cancel"]', overlay);
      var okBtn = qs('[data-act="ok"]', overlay);

      function cleanup(result) {
        document.removeEventListener('keydown', onKey, true);
        if (overlay.parentNode) overlay.parentNode.removeChild(overlay);
        if (lastFocus && lastFocus.focus) { try { lastFocus.focus(); } catch (e) { /* ignore */ } }
        resolve(result);
      }

      function onKey(e) {
        if (e.key === 'Escape') { e.preventDefault(); cleanup(false); return; }
        if (e.key === 'Tab') {
          var focusables = qsa('button', dialog);
          if (!focusables.length) return;
          var first = focusables[0];
          var last = focusables[focusables.length - 1];
          if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
          else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
        }
      }

      document.addEventListener('keydown', onKey, true);
      cancelBtn.addEventListener('click', function () { cleanup(false); });
      okBtn.addEventListener('click', function () { cleanup(true); });
      overlay.addEventListener('click', function (e) { if (e.target === overlay) cleanup(false); });

      /* 危险操作默认聚焦「取消」，避免误触回车 */
      (opts.danger ? cancelBtn : okBtn).focus();
    });
  }

  /* ============================================================
     骨架屏 / 空态 / 详情行
     ============================================================ */
  function asElement(container) {
    return typeof container === 'string' ? qs(container) : container;
  }

  function showSkeleton(container, count, type) {
    var el = asElement(container);
    if (!el) return;
    var n = count || 3;
    var variant = type === 'line' ? 'line' : type === 'circle' ? 'circle' : 'block';
    var html = '';
    for (var i = 0; i < n; i++) html += '<div class="skeleton skeleton-' + variant + '"></div>';
    el.innerHTML = html;
  }

  function removeSkeleton(container) {
    var el = asElement(container);
    if (!el) return;
    qsa('.skeleton', el).forEach(function (node) {
      if (node.parentNode === el) el.removeChild(node);
    });
  }

  function renderEmpty(container, text, hint, icon) {
    var el = asElement(container);
    var html =
      '<div class="empty-state">' +
      '<div class="empty-state-icon" aria-hidden="true">' + escapeHtml(icon || '\u2726') + '</div>' +
      '<div class="empty-state-text">' + escapeHtml(text || '暂无数据') + '</div>' +
      (hint ? '<div class="empty-state-hint">' + escapeHtml(hint) + '</div>' : '') +
      '</div>';
    if (el) el.innerHTML = html;
    return html;
  }

  /**
   * 详情行渲染。rows: [[label, value, opts?]]
   * opts.raw=true 时 value 视为可信 HTML（由调用方负责转义），否则自动转义。
   */
  function renderDetailRows(rows) {
    return (rows || []).map(function (row) {
      var opts = row[2] || {};
      var value = opts.raw ? String(row[1] == null ? '--' : row[1]) : escapeHtml(row[1] == null ? '--' : row[1]);
      return '<div class="kv-row"><span class="kv-key">' + escapeHtml(row[0]) + '</span>' +
        '<span class="kv-val' + (opts.mono === false ? '' : ' mono') + '">' + value + '</span></div>';
    }).join('');
  }

  /* ============================================================
     API 请求（带超时、401 处理、错误归一）
     ============================================================ */
  function ApiError(message, status, payload) {
    var err = Error.call(this, message);
    this.name = 'ApiError';
    this.message = message;
    this.status = status || 0;
    this.payload = payload || null;
    if (err.stack) this.stack = err.stack;
  }
  ApiError.prototype = Object.create(Error.prototype);
  ApiError.prototype.constructor = ApiError;

  function buildQuery(params) {
    if (!params) return '';
    var parts = [];
    Object.keys(params).forEach(function (key) {
      var value = params[key];
      if (value === undefined || value === null) return;
      parts.push(encodeURIComponent(key) + '=' + encodeURIComponent(value));
    });
    return parts.length ? '?' + parts.join('&') : '';
  }

  function extractErrorMessage(payload, status) {
    if (payload && typeof payload === 'object') {
      if (payload.message) return String(payload.message);
      if (payload._raw && payload.text) return String(payload.text).slice(0, 200);
      if (payload.error) return String(payload.error);
    }
    return '请求失败（HTTP ' + status + '）';
  }

  function request(path, options) {
    var opts = options || {};
    var url = /^https?:\/\//.test(path) ? path : API_BASE + path;
    var headers = Object.assign({ 'Accept': 'application/json' }, opts.headers || {});
    var token = getAdminToken();
    if (opts.auth !== false && token) headers['X-Admin-Token'] = token;

    var body = opts.body;
    if (body !== undefined && body !== null && typeof body !== 'string') {
      body = JSON.stringify(body);
      if (!headers['Content-Type']) headers['Content-Type'] = 'application/json';
    }
    if (body !== undefined && body !== null && opts.contentType && !headers['Content-Type']) {
      headers['Content-Type'] = opts.contentType;
    }

    var fetchOpts = {
      method: opts.method || 'GET',
      headers: headers,
      credentials: 'same-origin',
      cache: 'no-store'
    };
    if (body !== undefined && body !== null) fetchOpts.body = body;

    var controller = null;
    var timer = null;
    if (typeof AbortController !== 'undefined' && opts.timeout !== 0) {
      controller = new AbortController();
      fetchOpts.signal = controller.signal;
      timer = setTimeout(function () { controller.abort(); }, opts.timeout || DEFAULT_TIMEOUT);
    }

    return fetch(url, fetchOpts).then(function (resp) {
      if (timer) clearTimeout(timer);

      if (resp.status === 401 && opts.auth !== false) {
        onUnauthorized();
        throw new ApiError('登录状态已失效，请重新登录', 401);
      }

      var contentType = resp.headers.get('content-type') || '';
      var parse = contentType.indexOf('application/json') !== -1
        ? resp.json().catch(function () { return null; })
        : resp.text().then(function (text) { return { _raw: true, text: text }; });

      return parse.then(function (payload) {
        if (!resp.ok) throw new ApiError(extractErrorMessage(payload, resp.status), resp.status, payload);
        return payload;
      });
    }, function (err) {
      if (timer) clearTimeout(timer);
      if (err && err.name === 'AbortError') throw new ApiError('请求超时，请稍后重试', 0);
      if (err instanceof ApiError) throw err;
      throw new ApiError('网络异常，无法连接服务', 0);
    });
  }

  var api = {
    request: request,
    get: function (path, opts) { return request(path, Object.assign({ method: 'GET' }, opts || {})); },
    post: function (path, params, opts) {
      return request(path + buildQuery(params), Object.assign({ method: 'POST' }, opts || {}));
    },
    put: function (path, body, contentType, opts) {
      return request(path, Object.assign({ method: 'PUT', body: body, contentType: contentType }, opts || {}));
    },
    del: function (path, opts) { return request(path, Object.assign({ method: 'DELETE' }, opts || {})); }
  };

  /**
   * 兼容旧调用：safeFetch(fn, errorMsg, opts)
   * opts.silent=true 时不显示全屏遮罩；401 已由 api 层跳转，直接返回 null。
   */
  function safeFetch(fn, errorMsg, opts) {
    var silent = !!(opts && opts.silent);
    if (!silent) showLoading();
    return Promise.resolve()
      .then(fn)
      .catch(function (err) {
        if (err && err.status === 401) return null;
        showToast(errorMsg || (err && err.message) || '请求失败', 'error');
        return null;
      })
      .then(function (result) {
        if (!silent) hideLoading();
        return result;
      }, function (err) {
        if (!silent) hideLoading();
        throw err;
      });
  }

  /* ============================================================
     控件辅助
     ============================================================ */
  function setBusy(btn, busy, busyText) {
    if (!btn) return;
    if (busy) {
      if (!btn.dataset.idleHtml) btn.dataset.idleHtml = btn.innerHTML;
      btn.classList.add('is-busy');
      btn.disabled = true;
      btn.setAttribute('aria-busy', 'true');
      if (busyText) btn.innerHTML = '<span class="spinner" aria-hidden="true"></span>' + escapeHtml(busyText);
    } else {
      btn.classList.remove('is-busy');
      btn.disabled = false;
      btn.removeAttribute('aria-busy');
      if (btn.dataset.idleHtml) {
        btn.innerHTML = btn.dataset.idleHtml;
        delete btn.dataset.idleHtml;
      }
    }
  }

  function debounce(fn, wait) {
    var timer = null;
    function wrapped() {
      var args = arguments;
      var self = this;
      clearTimeout(timer);
      timer = setTimeout(function () { fn.apply(self, args); }, wait || 250);
    }
    wrapped.cancel = function () { clearTimeout(timer); };
    return wrapped;
  }

  function throttle(fn, wait) {
    var last = 0;
    var timer = null;
    return function () {
      var now = Date.now();
      var remaining = wait - (now - last);
      var args = arguments;
      var self = this;
      if (remaining <= 0) {
        last = now;
        fn.apply(self, args);
      } else if (!timer) {
        timer = setTimeout(function () {
          last = Date.now();
          timer = null;
          fn.apply(self, args);
        }, remaining);
      }
    };
  }

  function copyText(text) {
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(text);
    }
    return new Promise(function (resolve, reject) {
      var ta = document.createElement('textarea');
      ta.value = text;
      ta.setAttribute('readonly', '');
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      try {
        document.execCommand('copy') ? resolve() : reject(new Error('copy failed'));
      } catch (e) {
        reject(e);
      } finally {
        document.body.removeChild(ta);
      }
    });
  }

  function registerShortcut() {
    var eventName = 'keydown';
    var key;
    var handler;
    var targetSelector;
    if (arguments.length >= 3) {
      eventName = arguments[0];
      key = arguments[1];
      handler = arguments[2];
      targetSelector = arguments[3];
    } else {
      key = arguments[0];
      handler = arguments[1];
    }
    var parts = String(key).toLowerCase().split('+');
    var needMod = parts.indexOf('ctrl') !== -1 || parts.indexOf('meta') !== -1;
    var needShift = parts.indexOf('shift') !== -1;
    var k = parts[parts.length - 1];
    var scope = targetSelector ? qs(targetSelector) : document;
    if (!scope || typeof handler !== 'function') return;
    scope.addEventListener(eventName, function (e) {
      var hasMod = e.ctrlKey || e.metaKey;
      if (hasMod === needMod && e.shiftKey === needShift && String(e.key).toLowerCase() === k) {
        e.preventDefault();
        handler(e);
      }
    });
  }

  /* ============================================================
     侧栏 / 顶栏交互
     ============================================================ */
  var SECTION_MAP = {
    devices: 'device-pool',
    search: 'book-search',
    reader: 'chapter-viewer',
    comments: 'comment-viewer'
  };

  function initSidebar() {
    var pageName = PAGE.replace(/\.html$/, '');
    var section = SECTION_MAP[pageName] || pageName;
    qsa('.nav-item').forEach(function (el) {
      if ((el.getAttribute('data-section') || '') === section) {
        el.classList.add('active');
        el.setAttribute('aria-current', 'page');
      }
    });

    var toggle = $('mobile-menu-toggle');
    var sidebar = qs('.sidebar');
    if (!toggle || !sidebar) return;

    var scrim = qs('.sidebar-scrim');
    if (!scrim) {
      scrim = document.createElement('div');
      scrim.className = 'sidebar-scrim';
      document.body.appendChild(scrim);
    }

    function setOpen(open) {
      sidebar.classList.toggle('open', open);
      scrim.classList.toggle('visible', open);
      toggle.setAttribute('aria-expanded', open ? 'true' : 'false');
    }

    toggle.addEventListener('click', function () {
      setOpen(!sidebar.classList.contains('open'));
    });
    scrim.addEventListener('click', function () { setOpen(false); });
    qsa('.nav-item', sidebar).forEach(function (item) {
      item.addEventListener('click', function () { if (window.innerWidth <= 960) setOpen(false); });
    });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') setOpen(false);
    });
    window.addEventListener('resize', function () {
      if (window.innerWidth > 960) setOpen(false);
    });
  }

  function initClock() {
    var nodes = qsa('[data-clock]');
    if (!nodes.length) return;
    function tick() {
      var text = formatClock();
      nodes.forEach(function (n) { n.textContent = text; });
    }
    tick();
    setInterval(tick, 15000);
  }

  function initThemeButtons() {
    qsa('[data-theme-toggle]').forEach(function (btn) {
      btn.addEventListener('click', toggleAdminTheme);
    });
    syncThemeControls(effectiveTheme());
  }

  function initLockButtons() {
    qsa('[data-action="lock"]').forEach(function (btn) {
      btn.addEventListener('click', function (e) { e.preventDefault(); lockPanel(); });
    });
  }

  function initShell() {
    initSidebar();
    initThemeButtons();
    initClock();
    initLockButtons();
  }

  /* ============================================================
     锁定 / 登出（流程不变）
     ============================================================ */
  function lockPanel() {
    var token = getAdminToken();
    if (token) {
      fetch(API_BASE + '/logout', { method: 'POST', headers: { 'X-Admin-Token': token } })
        .catch(function () { /* 网络失败也继续本地登出 */ })
        .then(function () {
          clearAuth();
          location.replace('/admin/login.html');
        });
    } else {
      clearAuth();
      location.replace('/admin/login.html');
    }
  }

  /* ============================================================
     启动：DOM 就绪后初始化外壳
     ============================================================ */
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', initShell);
  } else {
    initShell();
  }

  /* ============================================================
     导出：新名字 + 旧版兼容全局
     ============================================================ */
  window.Admin = {
    version: '3.0.0',
    page: PAGE,
    api: api,
    ApiError: ApiError,
    safeFetch: safeFetch,
    request: request,
    toast: {
      show: showToast,
      success: function (m) { showToast(m, 'success'); },
      error: function (m) { showToast(m, 'error'); },
      info: function (m) { showToast(m, 'info'); },
      warning: function (m) { showToast(m, 'warning'); }
    },
    confirm: confirmDialog,
    loading: { show: showLoading, hide: hideLoading },
    setBusy: setBusy,
    debounce: debounce,
    throttle: throttle,
    copyText: copyText,
    theme: { toggle: toggleAdminTheme, effective: effectiveTheme, apply: applyTheme },
    utils: {
      escapeHtml: escapeHtml,
      formatBytes: formatBytes,
      formatPercent: formatPercent,
      formatUptime: formatUptime,
      formatNumber: formatNumber,
      formatClock: formatClock,
      relativeTime: relativeTime
    },
    auth: {
      token: getAdminToken,
      isAuthed: isAuthed,
      clear: clearAuth,
      lock: lockPanel
    }
  };

  /* 旧版页面/片段使用的全局名 */
  window.$ = $;
  window.qs = qs;
  window.qsa = qsa;
  window.escapeHtml = escapeHtml;
  window.formatBytes = formatBytes;
  window.formatPercent = formatPercent;
  window.formatUptime = formatUptime;
  window.formatNumber = formatNumber;
  window.formatClock = formatClock;
  window.relativeTime = relativeTime;
  window.showToast = showToast;
  window.toast = window.Admin.toast;
  window.showLoading = showLoading;
  window.hideLoading = hideLoading;
  window.confirmDialog = confirmDialog;
  window.showSkeleton = showSkeleton;
  window.removeSkeleton = removeSkeleton;
  window.renderEmpty = renderEmpty;
  window.renderDetailRows = renderDetailRows;
  window.registerShortcut = registerShortcut;
  window.setBusy = setBusy;
  window.debounce = debounce;
  window.copyText = copyText;
  window.getAdminToken = getAdminToken;
  window.toggleAdminTheme = toggleAdminTheme;
  window.lockPanel = lockPanel;

  /* 旧版 API 包装（保持既有全局名可用） */
  window.apiGet = function (url, opts) { return api.get(url, opts); };
  window.apiPut = function (url, body, contentType, opts) { return api.put(url, body, contentType, opts); };
  window.apiPost = function (url, params, opts) { return api.post(url, params, opts); };

  /* 最后执行守卫：未登录一律替换跳转，避免回退键回到受保护页 */
  requireAuth();
})();
