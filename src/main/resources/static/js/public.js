/**
 * fqnovel-unidbg — 公开核心模块 v3
 * 墨与笺 · Ink & Parchment
 *
 * 共享给公开页面与管理页的通用工具（无 auth 依赖）。
 * 设计原则:
 *  1. 所有既有全局函数保持签名兼容（$ / qs / qsa / showToast / apiGetDirect ...）
 *  2. 新增统一请求层: 超时、错误归一、重复请求合并、可选 toast、按钮忙碌态
 *  3. 主题: 系统偏好自动 + 手动切换（localStorage.theme），html[data-theme] 为准
 *  4. 公共外壳（侧栏抽屉 / 主题按钮 / 当前导航）由本文件统一初始化,页面不再重复绑定
 */
(function () {
  'use strict';

  /* ===========================================================
     主题
     =========================================================== */
  var THEME_KEY = 'theme';
  var _media = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;
  var _themeBound = false;

  function storedTheme() {
    try {
      var v = localStorage.getItem(THEME_KEY);
      return v === 'light' || v === 'dark' ? v : null;
    } catch (e) { return null; }
  }

  function systemTheme() {
    return _media && _media.matches ? 'dark' : 'light';
  }

  function effectiveTheme() {
    var root = document.documentElement;
    if (root && (root.getAttribute('data-theme') === 'light' || root.getAttribute('data-theme') === 'dark')) {
      return root.getAttribute('data-theme');
    }
    if (document.body && document.body.classList.contains('light')) return 'light';
    return storedTheme() || systemTheme();
  }

  function applyTheme(theme, persist) {
    theme = theme === 'light' ? 'light' : 'dark';
    var root = document.documentElement;
    root.setAttribute('data-theme', theme);
    if (document.body) {
      document.body.classList.toggle('light', theme === 'light');
      document.body.classList.toggle('dark', theme === 'dark');
    }
    if (persist) {
      try { localStorage.setItem(THEME_KEY, theme); } catch (e) { /* 隐私模式忽略 */ }
    }
    var meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', theme === 'light' ? '#F7F2E7' : '#2A2A33');
    document.querySelectorAll('[data-theme-toggle], .public-theme-toggle, .theme-toggle').forEach(function (btn) {
      var icon = btn.querySelector('use');
      if (icon) icon.setAttribute('href', theme === 'light' ? '/css/icons.svg#icon-moon' : '/css/icons.svg#icon-sun');
      btn.setAttribute('aria-pressed', theme === 'light' ? 'true' : 'false');
      btn.setAttribute('title', theme === 'light' ? '切换到深色模式' : '切换到浅色模式');
      btn.setAttribute('aria-label', theme === 'light' ? '切换到深色模式' : '切换到浅色模式');
    });
  }

  window.toggleTheme = function () {
    var next = effectiveTheme() === 'light' ? 'dark' : 'light';
    applyTheme(next, true);
    return next;
  };

  window.setTheme = function (theme, persist) { applyTheme(theme, persist !== false); };
  window.getTheme = effectiveTheme;

  // 首次加载: 已由各页 head 内联脚本预置 data-theme; 此处兜底并同步按钮状态
  applyTheme(storedTheme() || (document.documentElement.getAttribute('data-theme')) || systemTheme(), false);

  // 未手动选择时跟随系统变化
  if (_media && _media.addEventListener) {
    _media.addEventListener('change', function () {
      if (!storedTheme()) applyTheme(systemTheme(), false);
    });
  }

  function bindThemeButtons() {
    if (_themeBound) return;
    _themeBound = true;
    document.querySelectorAll('[data-theme-toggle], .public-theme-toggle, .theme-toggle').forEach(function (btn) {
      if (btn.hasAttribute('onclick')) return; // 兼容内联调用,避免双触发
      btn.addEventListener('click', function (e) {
        e.preventDefault();
        window.toggleTheme();
      });
    });
    applyTheme(effectiveTheme(), false);
  }

  /* ===========================================================
     DOM 快捷操作
     =========================================================== */
  window.$ = function (id) { return document.getElementById(id); };
  window.qs = function (sel, ctx) { return (ctx || document).querySelector(sel); };
  window.qsa = function (sel, ctx) { return Array.prototype.slice.call((ctx || document).querySelectorAll(sel)); };

  /* ===========================================================
     Toast 通知（可访问: role=status/alert + aria-live）
     =========================================================== */
  var _toastContainer = null;

  function ensureToastContainer() {
    if (_toastContainer && document.body.contains(_toastContainer)) return _toastContainer;
    _toastContainer = document.querySelector('.toast-container');
    if (!_toastContainer) {
      _toastContainer = document.createElement('div');
      _toastContainer.className = 'toast-container';
      document.body.appendChild(_toastContainer);
    }
    _toastContainer.setAttribute('aria-live', 'polite');
    _toastContainer.setAttribute('aria-atomic', 'false');
    return _toastContainer;
  }

  function dismissToast(el) {
    if (!el || el._dismissed) return;
    el._dismissed = true;
    el.style.animation = 'toastSlideOut 0.3s ease forwards';
    setTimeout(function () { if (el.parentNode) el.parentNode.removeChild(el); }, 320);
  }

  window.showToast = function (message, type, duration) {
    type = type || 'info';
    var icons = { success: '\u2713', error: '\u2715', info: '\u2139' };
    var container = ensureToastContainer();
    var toast = document.createElement('div');
    toast.className = 'toast ' + type;
    toast.setAttribute('role', type === 'error' ? 'alert' : 'status');
    toast.innerHTML =
      '<span class="toast-icon" aria-hidden="true">' + (icons[type] || '\u2139') + '</span>' +
      '<span class="toast-message">' + escapeHtml(message) + '</span>' +
      '<button type="button" class="toast-close" aria-label="关闭通知">&times;</button>';
    container.appendChild(toast);
    var closeBtn = toast.querySelector('.toast-close');
    if (closeBtn) closeBtn.addEventListener('click', function () { dismissToast(toast); });
    // 悬停/聚焦时暂停自动关闭
    var timer = null;
    function schedule() {
      clearTimeout(timer);
      timer = setTimeout(function () { dismissToast(toast); }, duration || 4200);
    }
    toast.addEventListener('mouseenter', function () { clearTimeout(timer); });
    toast.addEventListener('mouseleave', schedule);
    toast.addEventListener('focusin', function () { clearTimeout(timer); });
    toast.addEventListener('focusout', schedule);
    schedule();
  };

  window.toast = {
    success: function (m, d) { showToast(m, 'success', d); },
    error: function (m, d) { showToast(m, 'error', d); },
    info: function (m, d) { showToast(m, 'info', d); }
  };

  /* ===========================================================
     加载遮罩（引用计数,支持并发请求）
     =========================================================== */
  var _loadingCount = 0;
  var _loadingOverlay = null;

  function ensureLoadingOverlay() {
    if (_loadingOverlay && document.body.contains(_loadingOverlay)) return _loadingOverlay;
    _loadingOverlay = document.querySelector('.loading-overlay');
    if (!_loadingOverlay) {
      _loadingOverlay = document.createElement('div');
      _loadingOverlay.className = 'loading-overlay hidden';
      _loadingOverlay.innerHTML = '<div class="loading-spinner" role="status" aria-label="加载中"></div>';
      document.body.appendChild(_loadingOverlay);
    }
    _loadingOverlay.setAttribute('role', 'status');
    _loadingOverlay.setAttribute('aria-live', 'polite');
    return _loadingOverlay;
  }

  window.showLoading = function () {
    _loadingCount++;
    var el = ensureLoadingOverlay();
    el.classList.remove('hidden');
    el.setAttribute('aria-hidden', 'false');
  };
  window.hideLoading = function () {
    _loadingCount = Math.max(0, _loadingCount - 1);
    if (_loadingCount === 0) {
      var el = ensureLoadingOverlay();
      el.classList.add('hidden');
      el.setAttribute('aria-hidden', 'true');
    }
  };

  /* ===========================================================
     确认弹窗（焦点管理 + Esc + 点击遮罩）
     =========================================================== */
  window.confirmDialog = function (title, message, options) {
    options = options || {};
    return new Promise(function (resolve) {
      var previousFocus = document.activeElement;
      var overlay = document.createElement('div');
      overlay.className = 'confirm-overlay';
      overlay.innerHTML =
        '<div class="confirm-dialog" role="dialog" aria-modal="true" aria-labelledby="confirm-dialog-title" aria-describedby="confirm-dialog-desc">' +
        '<h3 id="confirm-dialog-title">' + escapeHtml(title) + '</h3>' +
        '<p id="confirm-dialog-desc">' + escapeHtml(message) + '</p>' +
        '<div class="confirm-actions">' +
        '<button type="button" class="btn" id="confirm-cancel">' + escapeHtml(options.cancelText || '取消') + '</button>' +
        '<button type="button" class="btn ' + (options.danger === false ? 'btn-primary' : 'btn-danger') + '" id="confirm-ok">' + escapeHtml(options.okText || '确认') + '</button>' +
        '</div></div>';
      document.body.appendChild(overlay);
      document.body.classList.add('modal-open');

      var okBtn = overlay.querySelector('#confirm-ok');
      var cancelBtn = overlay.querySelector('#confirm-cancel');

      function cleanup(result) {
        document.removeEventListener('keydown', onKey, true);
        document.body.classList.remove('modal-open');
        if (overlay.parentNode) overlay.parentNode.removeChild(overlay);
        if (previousFocus && previousFocus.focus) {
          try { previousFocus.focus(); } catch (e) { /* ignore */ }
        }
        resolve(result);
      }
      function onKey(e) {
        if (e.key === 'Escape') { e.preventDefault(); cleanup(false); return; }
        if (e.key !== 'Tab') return;
        var focusables = overlay.querySelectorAll('button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])');
        if (!focusables.length) return;
        var first = focusables[0], last = focusables[focusables.length - 1];
        if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
        else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
      }

      document.addEventListener('keydown', onKey, true);
      cancelBtn.addEventListener('click', function () { cleanup(false); });
      okBtn.addEventListener('click', function () { cleanup(true); });
      overlay.addEventListener('click', function (e) { if (e.target === overlay) cleanup(false); });
      okBtn.focus();
    });
  };

  /* ===========================================================
     通用工具
     =========================================================== */
  window.escapeHtml = function (str) {
    if (str == null || str === '') return '';
    return String(str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  };

  window.normalizeImageUrl = function (url) {
    if (!url) return '';
    return String(url).replace(/^http:\/\//i, 'https://');
  };

  window.formatBytes = function (bytes) {
    if (bytes == null || isNaN(bytes)) return '--';
    if (bytes === 0) return '0 B';
    var units = ['B', 'KB', 'MB', 'GB', 'TB'];
    var i = Math.floor(Math.log(bytes) / Math.log(1024));
    return (bytes / Math.pow(1024, i)).toFixed(i > 0 ? 1 : 0) + ' ' + units[i];
  };

  window.formatUptime = function (ms) {
    if (ms == null || isNaN(ms)) return '--';
    var totalSec = Math.floor(ms / 1000);
    var h = Math.floor(totalSec / 3600);
    var m = Math.floor((totalSec % 3600) / 60);
    var s = totalSec % 60;
    var parts = [];
    if (h > 0) parts.push(h + 'h');
    if (m > 0) parts.push(m + 'm');
    parts.push(s + 's');
    return parts.join(' ');
  };

  window.formatPercent = function (pct) {
    if (pct == null || isNaN(pct)) return '--';
    return pct + '%';
  };

  window.formatWordCount = function (n) {
    if (n == null || isNaN(n)) return '--';
    n = Number(n);
    if (n >= 10000) return (n / 10000).toFixed(1) + '万字';
    return n + '字';
  };

  window.bookStatusText = function (s) {
    if (s === 0 || s === '0') return '连载';
    if (s === 1 || s === '1') return '完结';
    return s || '--';
  };

  window.formatCommentTime = function (ts) {
    if (!ts) return '';
    var d = new Date(typeof ts === 'number' && ts < 1e12 ? ts * 1000 : ts);
    if (isNaN(d.getTime())) return String(ts);
    var now = new Date();
    var diff = (now - d) / 1000;
    if (diff < 60) return '刚刚';
    if (diff < 3600) return Math.floor(diff / 60) + '分钟前';
    if (diff < 86400) return Math.floor(diff / 3600) + '小时前';
    if (diff < 172800) return '昨天';
    return d.toLocaleDateString('zh-CN', { month: 'short', day: 'numeric' });
  };

  window.formatDateTime = function (value) {
    if (!value) return '--';
    var d = new Date(value);
    if (isNaN(d.getTime())) return String(value);
    return d.toLocaleString('zh-CN', { hour12: false });
  };

  window.getNested = function (obj, path) {
    var parts = String(path).split('.');
    for (var i = 0; i < parts.length; i++) {
      if (obj == null || typeof obj !== 'object') return null;
      obj = obj[parts[i]];
    }
    return obj;
  };

  window.debounce = function (fn, wait) {
    var timer = null;
    return function () {
      var ctx = this, args = arguments;
      clearTimeout(timer);
      timer = setTimeout(function () { fn.apply(ctx, args); }, wait || 200);
    };
  };

  // 通用渲染函数：细线分隔的详情行
  window.renderDetailRows = function (rows) {
    return rows.map(function (r) {
      return '<div class="metric-row"><span>' + escapeHtml(r[0]) + '</span><span>' + r[1] + '</span></div>';
    }).join('');
  };

  window.showSkeleton = function (container, count, type) {
    var el = typeof container === 'string' ? document.querySelector(container) : container;
    if (!el) return;
    var n = count || 3;
    var variant = type === 'line' ? 'line' : type === 'circle' ? 'circle' : type === 'row' ? 'row' : type === 'card' ? 'card' : 'block';
    var html = '';
    for (var i = 0; i < n; i++) html += '<div class="skeleton skeleton-' + variant + '"></div>';
    el.innerHTML = html;
    el.setAttribute('aria-busy', 'true');
  };

  window.removeSkeleton = function (container) {
    var el = typeof container === 'string' ? document.querySelector(container) : container;
    if (!el) return;
    var nodes = el.querySelectorAll('.skeleton');
    for (var i = nodes.length - 1; i >= 0; i--) {
      if (nodes[i].parentNode === el) el.removeChild(nodes[i]);
    }
    el.removeAttribute('aria-busy');
  };

  window.renderEmpty = function (container, text, hint, icon) {
    var el = typeof container === 'string' ? document.querySelector(container) : container;
    var html =
      '<div class="empty-state">' +
      '<div class="empty-state-icon" aria-hidden="true">' + escapeHtml(icon || '\u2726') + '</div>' +
      '<div class="empty-state-text">' + escapeHtml(text || '暂无数据') + '</div>' +
      (hint ? '<div class="empty-state-hint">' + escapeHtml(hint) + '</div>' : '') +
      '</div>';
    if (el) el.innerHTML = html;
    return html;
  };

  window.renderError = function (container, text, hint, retry) {
    var el = typeof container === 'string' ? document.querySelector(container) : container;
    if (!el) return;
    el.innerHTML =
      '<div class="state-block error">' +
      '<div class="state-icon" aria-hidden="true">\u2715</div>' +
      '<div class="state-title">' + escapeHtml(text || '加载失败') + '</div>' +
      (hint ? '<div class="state-desc">' + escapeHtml(hint) + '</div>' : '') +
      (retry ? '<div class="state-actions"><button type="button" class="btn btn-sm" data-retry>重试</button></div>' : '') +
      '</div>';
    var btn = el.querySelector('[data-retry]');
    if (btn && retry) btn.addEventListener('click', retry);
  };

  window.registerShortcut = function () {
    var eventName = 'keydown', key, handler, targetSelector;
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
    var k = parts[parts.length - 1];
    var scope = targetSelector ? document.querySelector(targetSelector) : document;
    if (!scope || typeof handler !== 'function') return;
    scope.addEventListener(eventName, function (e) {
      var hasMod = e.ctrlKey || e.metaKey;
      if (hasMod === needMod && String(e.key).toLowerCase() === k) {
        e.preventDefault();
        handler(e);
      }
    });
  };

  /* ===========================================================
     统一请求层
     - 超时(AbortController) / 错误归一 / 同 URL 在途请求合并
     - 可选全局 loading 与错误 toast
     =========================================================== */

  function buildUrl(url, params) {
    if (!params) return url;
    var qs = [];
    Object.keys(params).forEach(function (k) {
      var v = params[k];
      if (v === undefined || v === null) return;
      qs.push(encodeURIComponent(k) + '=' + encodeURIComponent(v));
    });
    if (!qs.length) return url;
    return url + (url.indexOf('?') === -1 ? '?' : '&') + qs.join('&');
  }

  function normalizeError(err, res) {
    var msg = err && err.message ? err.message : '网络请求失败';
    if (err && err.name === 'AbortError') msg = '请求已取消或超时';
    var e = new Error(msg);
    e.cause = err;
    if (err && err.name === 'AbortError') e.name = 'AbortError';
    if (err && err.status) { e.status = err.status; e.payload = err.payload; }
    if (res) {
      e.status = res.status;
      e.payload = res.data;
      if (res.data && res.data.message) e.message = res.data.message;
    }
    return e;
  }

  var _inflight = Object.create(null);

  /**
   * @param {string} url
   * @param {object} [options] method/body/headers/timeout/toast/loading/signal/dedupe
   * @returns {Promise<any>} 解析后的 JSON（或文本）
   */
  window.apiRequest = function (url, options) {
    options = options || {};
    var method = (options.method || 'GET').toUpperCase();
    var body = options.body;
    var isForm = typeof FormData !== 'undefined' && body instanceof FormData;
    var payload = body == null ? '' : (typeof body === 'string' ? body : JSON.stringify(body));
    var dedupeKey = options.dedupe === false ? null : method + ' ' + url + ' ' + (isForm ? '' : payload);

    if (dedupeKey && _inflight[dedupeKey]) return _inflight[dedupeKey];

    var controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    var timeout = options.timeout == null ? 20000 : options.timeout;
    var timer = null;
    var usedLoading = false;

    if (options.loading) { showLoading(); usedLoading = true; }

    if (controller && timeout > 0) {
      timer = setTimeout(function () { controller.abort(); }, timeout);
    }
    if (controller && options.signal) {
      if (options.signal.aborted) controller.abort();
      else options.signal.addEventListener('abort', function () { controller.abort(); });
    }

    var headers = Object.assign({ 'Accept': 'application/json' }, options.headers || {});
    if (body != null && !isForm && !headers['Content-Type']) headers['Content-Type'] = 'application/json';

    var promise = fetch(url, {
      method: method,
      headers: headers,
      body: body == null ? undefined : (isForm ? body : payload),
      credentials: options.credentials || 'same-origin',
      signal: controller ? controller.signal : undefined
    }).then(function (res) {
      var ct = (res.headers.get('content-type') || '').toLowerCase();
      var parse = ct.indexOf('json') !== -1 ? res.json() : res.text();
      return parse.catch(function () { return null; }).then(function (data) {
        if (!res.ok) throw normalizeError(new Error('HTTP ' + res.status), { status: res.status, data: data });
        return data;
      });
    }).catch(function (err) {
      throw normalizeError(err);
    }).then(function (data) {
      if (timer) clearTimeout(timer);
      if (usedLoading) hideLoading();
      if (dedupeKey) delete _inflight[dedupeKey];
      return data;
    }, function (err) {
      if (timer) clearTimeout(timer);
      if (usedLoading) hideLoading();
      if (dedupeKey) delete _inflight[dedupeKey];
      if (options.toast) showToast(err.message || '请求失败', 'error');
      throw err;
    });

    if (dedupeKey) _inflight[dedupeKey] = promise;
    return promise;
  };

  window.apiGet = function (url, params, options) {
    options = options || {};
    return window.apiRequest(buildUrl(url, params), Object.assign({}, options, { method: 'GET' }));
  };
  window.apiPost = function (url, body, options) {
    return window.apiRequest(url, Object.assign({}, options, { method: 'POST', body: body }));
  };
  window.apiPut = function (url, body, options) {
    return window.apiRequest(url, Object.assign({}, options, { method: 'PUT', body: body }));
  };
  window.apiDelete = function (url, options) {
    return window.apiRequest(url, Object.assign({}, options, { method: 'DELETE' }));
  };

  /* 兼容旧接口: 不弹 toast,由调用方处理; 增加超时保护 */
  window.apiGetDirect = function (url) {
    return window.apiRequest(url, { timeout: 20000, dedupe: false });
  };
  window.apiPostDirect = function (url, body) {
    return window.apiRequest(url, { method: 'POST', body: body, timeout: 30000, dedupe: false });
  };

  /**
   * 按钮忙碌态包装: 防重复提交 + aria-busy + 自动恢复
   * @param {HTMLElement|string} btn
   * @param {Function} task
   */
  window.withBusy = function (btn, task) {
    var el = typeof btn === 'string' ? document.querySelector(btn) : btn;
    if (!el) return Promise.resolve().then(task);
    if (el.dataset.busy === '1' || el.disabled) return Promise.resolve();
    var prevHtml = el.innerHTML;
    el.dataset.busy = '1';
    el.disabled = true;
    el.setAttribute('aria-busy', 'true');
    el.classList.add('is-busy');
    return Promise.resolve()
      .then(task)
      .finally(function () {
        el.dataset.busy = '0';
        el.disabled = false;
        el.removeAttribute('aria-busy');
        el.classList.remove('is-busy');
        if (prevHtml && el.dataset.keepBusyLabel !== '1') el.innerHTML = prevHtml;
      });
  };

  /* ===========================================================
     公共外壳: 移动端侧栏 / 当前导航 / 主题按钮
     =========================================================== */
  function currentPage() {
    var file = location.pathname.split('/').pop();
    return file && file.indexOf('.') !== -1 ? file : 'dashboard.html';
  }

  function markActiveNav() {
    var page = currentPage();
    document.querySelectorAll('.public-sidebar-nav .public-nav-item').forEach(function (a) {
      var href = a.getAttribute('href') || '';
      if (!href || href.charAt(0) === '#') return;
      var target = href.split('?')[0].split('/').pop();
      if (target === page) a.classList.add('active');
    });
  }

  function initSidebar() {
    var toggle = document.querySelector('.public-mobile-menu-toggle');
    var sidebar = document.querySelector('.public-sidebar');
    if (!toggle || !sidebar) return;

    var backdrop = document.querySelector('.public-sidebar-backdrop');
    if (!backdrop) {
      backdrop = document.createElement('div');
      backdrop.className = 'public-sidebar-backdrop';
      backdrop.setAttribute('aria-hidden', 'true');
      document.body.appendChild(backdrop);
    }
    if (toggle.id) sidebar.id = sidebar.id || 'public-sidebar';
    toggle.setAttribute('aria-controls', sidebar.id);
    toggle.setAttribute('aria-expanded', 'false');

    function setOpen(open) {
      sidebar.classList.toggle('open', open);
      backdrop.classList.toggle('show', open);
      document.body.classList.toggle('nav-open', open);
      toggle.setAttribute('aria-expanded', open ? 'true' : 'false');
      toggle.setAttribute('aria-label', open ? '关闭导航菜单' : '打开导航菜单');
      if (open) {
        var first = sidebar.querySelector('a, button');
        if (first) first.focus({ preventScroll: true });
      }
    }

    toggle.addEventListener('click', function (e) {
      e.stopPropagation();
      setOpen(!sidebar.classList.contains('open'));
    });
    backdrop.addEventListener('click', function () { setOpen(false); });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape' && sidebar.classList.contains('open')) setOpen(false);
    });
    sidebar.querySelectorAll('a').forEach(function (a) {
      a.addEventListener('click', function () {
        if (window.innerWidth <= 900) setOpen(false);
      });
    });
    window.addEventListener('resize', function () {
      if (window.innerWidth > 900 && sidebar.classList.contains('open')) setOpen(false);
    });
  }

  function boot() {
    bindThemeButtons();
    initSidebar();
    markActiveNav();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }

  /* ===========================================================
     HEIC 图片处理
     =========================================================== */
  function fallbackAvatar(img) {
    var w = img.offsetWidth || 42;
    var h = img.offsetHeight || 42;
    img.style.display = 'none';
    var container = img.closest('.avatar, .comment-avatar, .reply-avatar') || img.parentElement;
    if (container && container !== img) {
      var letter = container.querySelector('.avatar-letter, .reply-avatar > span');
      if (letter) { letter.style.display = 'flex'; return; }
    }
    var name = (img.getAttribute('alt') || '').trim();
    var div = document.createElement('div');
    div.className = 'avatar-fallback';
    div.textContent = name ? name.charAt(0) : '?';
    div.style.width = w + 'px';
    div.style.height = h + 'px';
    if (img.parentNode) img.parentNode.replaceChild(div, img);
  }

  window.fixHeicImg = function (img) {
    if (!img || img._heicFixed) return;
    img._heicFixed = true;
    var src = img.src || '';
    if (!src) return;
    loadHeic2Any().then(function () { return fetch(src); })
      .then(function (r) {
        if (!r.ok) throw new Error(r.status);
        var ct = (r.headers.get('content-type') || '').toLowerCase();
        return r.blob().then(function (blob) { return { blob: blob, ct: ct }; });
      })
      .then(function (info) {
        if (info.ct.indexOf('heic') !== -1 || info.ct.indexOf('heif') !== -1) {
          return heic2any({ blob: info.blob, toType: 'image/jpeg', quality: 1 }).then(function (result) {
            var b = Array.isArray(result) ? result[0] : result;
            img.src = URL.createObjectURL(b);
            img.style.display = '';
            img.onerror = null;
            var container = img.closest('.avatar, .comment-avatar, .reply-avatar');
            if (container) { var letter = container.querySelector('.avatar-letter, .reply-avatar > span'); if (letter) letter.style.display = 'none'; }
          });
        }
        img.src = URL.createObjectURL(info.blob);
        img.style.display = '';
        img.onerror = null;
      })
      .catch(function (e) { console.warn('HEIC fail:', e); fallbackAvatar(img); });
  };

  function loadHeic2Any() {
    if (typeof heic2any === 'function') return Promise.resolve();
    return new Promise(function (resolve) {
      var s = document.createElement('script');
      s.src = '/js/heic2any.min.js';
      s.onload = resolve;
      s.onerror = resolve;
      document.head.appendChild(s);
    });
  }

  // ESC 关闭 Toast（仅关最上层; confirm-overlay 打开时交给其自身处理）
  document.addEventListener('keydown', function (e) {
    if (e.key !== 'Escape') return;
    if (document.querySelector('.confirm-overlay')) return;
    var c = document.querySelector('.toast-container');
    var toast = c && c.lastElementChild;
    if (toast) dismissToast(toast);
  });

  // 全局 HEIC 错误捕获
  document.addEventListener('error', function (e) {
    if (e.target && e.target.tagName === 'IMG') { window.fixHeicImg(e.target); }
  }, true);

})();
