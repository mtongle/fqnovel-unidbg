// Comment Page — Literary Scroll v3 (书卷风)
// 独立 SSR 页:不依赖 public.js,本文件自带主题/工具函数。
// 主题:body.light 类切换(与 SSR head 脚本兼容);key 兼容旧 comment-theme。
(function () {
  'use strict';

  var THEME_KEY = 'theme';
  var FONT_KEY = 'fontSize';
  var LINE_KEY = 'readerLineHeight';
  var FONT_MIN = 12, FONT_MAX = 28, FONT_STEP = 2;
  var LINE_STEPS = [1.7, 1.9, 2.1];
  var prefersDark = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)').matches : true;

  function readTheme() {
    try {
      var t = localStorage.getItem(THEME_KEY) || localStorage.getItem('comment-theme');
      if (t === 'light' || t === 'dark') return t;
    } catch (e) { /* ignore */ }
    return prefersDark ? 'dark' : 'light';
  }

  function applyTheme(theme, persist) {
    theme = theme === 'light' ? 'light' : 'dark';
    document.body.classList.toggle('light', theme === 'light');
    document.documentElement.setAttribute('data-theme', theme);
    if (persist) {
      try { localStorage.setItem(THEME_KEY, theme); } catch (e) { /* ignore */ }
    }
    var btn = document.querySelector('.theme-toggle');
    if (btn) {
      btn.textContent = theme === 'light' ? '☾' : '☀';
      btn.setAttribute('title', theme === 'light' ? '切换到深色模式' : '切换到浅色模式');
      btn.setAttribute('aria-label', theme === 'light' ? '切换到深色模式' : '切换到浅色模式');
      btn.setAttribute('aria-pressed', theme === 'light' ? 'true' : 'false');
    }
    var meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', theme === 'light' ? '#F7F2E7' : '#2A2A33');
  }

  window.toggleTheme = function () {
    applyTheme(document.body.classList.contains('light') ? 'dark' : 'light', true);
  };

  applyTheme(readTheme(), false);

  /* ---------- 阅读设置:字号 + 行距 ---------- */
  function currentSize() {
    var v = parseInt(localStorage.getItem(FONT_KEY), 10);
    return (v >= FONT_MIN && v <= FONT_MAX) ? v : 16;
  }
  function currentLine() {
    var v = parseFloat(localStorage.getItem(LINE_KEY));
    return LINE_STEPS.indexOf(v) !== -1 ? v : 1.9;
  }
  function applyReading() {
    document.documentElement.style.setProperty('--reader-font-size', currentSize() + 'px');
    document.documentElement.style.setProperty('--reader-line-height', String(currentLine()));
    var lab = document.querySelector('[data-line-label]');
    if (lab) lab.textContent = currentLine().toFixed(1);
  }
  function saveSize(px) {
    px = Math.max(FONT_MIN, Math.min(FONT_MAX, px));
    try { localStorage.setItem(FONT_KEY, String(px)); } catch (e) { /* ignore */ }
    applyReading();
  }
  function cycleLine() {
    var next = LINE_STEPS[(LINE_STEPS.indexOf(currentLine()) + 1) % LINE_STEPS.length];
    try { localStorage.setItem(LINE_KEY, String(next)); } catch (e) { /* ignore */ }
    applyReading();
    toast('行距 ' + next.toFixed(1));
  }

  function initFontSize() {
    applyReading();
    if (document.querySelector('.font-size-controls')) return;
    var box = document.createElement('div');
    box.className = 'font-size-controls';
    box.setAttribute('role', 'group');
    box.setAttribute('aria-label', '阅读设置');
    box.innerHTML =
      '<button type="button" data-dir="-1" aria-label="减小字号">A-</button>' +
      '<button type="button" data-dir="line" aria-label="切换行距" title="切换行距">行<span data-line-label></span></button>' +
      '<button type="button" data-dir="0" aria-label="重置字号与行距">重置</button>' +
      '<button type="button" data-dir="1" aria-label="增大字号">A+</button>';
    box.addEventListener('click', function (e) {
      var btn = e.target.closest('button');
      if (!btn) return;
      var dir = btn.getAttribute('data-dir');
      if (dir === 'line') { cycleLine(); return; }
      var next = dir === '0' ? 16 : currentSize() + parseInt(dir, 10) * FONT_STEP;
      if (dir === '0') { try { localStorage.removeItem(LINE_KEY); } catch (e) { /* ignore */ } }
      saveSize(next);
    });
    document.body.appendChild(box);
    applyReading();
  }

  /* ---------- 轻量 toast ---------- */
  var toastEl = null;
  var toastTimer = null;
  function toast(msg) {
    if (!toastEl) {
      toastEl = document.createElement('div');
      toastEl.className = 'toast';
      toastEl.setAttribute('role', 'status');
      toastEl.setAttribute('aria-live', 'polite');
      document.body.appendChild(toastEl);
    }
    toastEl.textContent = msg;
    toastEl.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.classList.remove('show'); }, 1800);
  }

  /* ---------- 通用请求(超时) ---------- */
  function fetchText(url, timeout) {
    var controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    var timer = setTimeout(function () { if (controller) controller.abort(); }, timeout || 20000);
    return fetch(url, { signal: controller ? controller.signal : undefined })
      .then(function (r) {
        if (!r.ok) throw new Error('HTTP ' + r.status);
        return r.text();
      })
      .finally(function () { clearTimeout(timer); });
  }

  /* ---------- 展开/收起全文 ---------- */
  function toggleExpand(btn) {
    var text = btn.previousElementSibling;
    if (!text) return;
    var collapsed = text.classList.toggle('collapsed');
    btn.textContent = collapsed ? '✦ 展开全文' : '✦ 收起';
    btn.setAttribute('aria-expanded', collapsed ? 'false' : 'true');
  }
  window.toggleExpand = toggleExpand;

  /* ---------- 回复 ---------- */
  async function loadReplies(btn) {
    if (btn.disabled) return;
    var sec = btn.closest('.reply-section');
    if (!sec) return;
    var list = sec.querySelector('.reply-list');
    if (!list) return;

    if (list.innerHTML.trim()) {
      var hidden = list.style.display === 'none';
      list.style.display = hidden ? 'block' : 'none';
      btn.innerHTML = hidden ? '✦ 收起回复' : '✦ ' + (btn.getAttribute('data-label') || '查看回复');
      btn.setAttribute('aria-expanded', hidden ? 'true' : 'false');
      return;
    }

    btn.disabled = true;
    btn.setAttribute('data-label', btn.textContent.replace(/^✦\s*/, '').trim());
    btn.innerHTML = '⟳ 加载中...';
    btn.setAttribute('aria-busy', 'true');
    try {
      var h = await fetchText('/api/ssr/comment-replies?commentId=' + sec.dataset.commentId + '&bookId=' + sec.dataset.bookId + '&chapterId=' + sec.dataset.chapterId, 20000);
      list.innerHTML = h;
      list.style.display = 'block';
      btn.innerHTML = '✦ 收起回复';
      btn.setAttribute('aria-expanded', 'true');
      processAvatars();
    } catch (e) {
      list.innerHTML = '<div class="reply-error">✦ 加载回复失败，请稍后重试</div>';
      list.style.display = 'block';
      toast('加载回复失败');
    } finally {
      btn.disabled = false;
      btn.removeAttribute('aria-busy');
    }
  }
  window.loadReplies = loadReplies;

  async function loadMoreReplies(btn) {
    if (btn.disabled) return;
    btn.disabled = true;
    var orig = btn.innerHTML;
    btn.innerHTML = '⟳ 加载中...';
    btn.setAttribute('aria-busy', 'true');
    var list = btn.closest('.reply-section') && btn.closest('.reply-section').querySelector('.reply-list');
    if (!list) { btn.disabled = false; btn.innerHTML = orig; return; }
    try {
      var h = await fetchText('/api/ssr/comment-replies?commentId=' + btn.dataset.commentId + '&bookId=' + btn.dataset.bookId + '&chapterId=' + btn.dataset.chapterId + '&cursor=' + btn.dataset.cursor, 20000);
      var tmp = document.createElement('div');
      tmp.innerHTML = h;
      var newBtn = tmp.querySelector('.reply-load-more');
      btn.remove();
      Array.prototype.forEach.call(tmp.children, function (c) {
        if (c.classList.contains('reply-load-more')) return;
        list.appendChild(c);
      });
      if (newBtn) {
        btn.dataset.cursor = newBtn.dataset.cursor;
        btn.innerHTML = newBtn.innerHTML;
        btn.disabled = false;
        list.appendChild(btn);
        btn.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
      } else {
        var last = list.lastChild;
        if (last && last.scrollIntoView) last.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
      }
      processAvatars();
    } catch (e) {
      btn.innerHTML = orig;
      btn.disabled = false;
      if (!btn.parentNode && list) list.appendChild(btn);
      toast('加载更多回复失败');
    } finally {
      btn.removeAttribute('aria-busy');
    }
  }
  window.loadMoreReplies = loadMoreReplies;

  /* ---------- HEIC 头像:仅失败时转换(不做预取,避免每张头像双倍流量) ---------- */
  var _heicLoading = null;
  function loadHeic2Any() {
    if (typeof heic2any === 'function') return Promise.resolve();
    if (_heicLoading) return _heicLoading;
    _heicLoading = new Promise(function (resolve) {
      var s = document.createElement('script');
      s.src = '/js/heic2any.min.js';
      s.onload = resolve;
      s.onerror = resolve;
      document.head.appendChild(s);
    });
    return _heicLoading;
  }

  function fixHeicImg(img) {
    if (!img || img._heicFixed) return;
    img._heicFixed = true;
    img.onerror = null;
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
            var cont = img.closest('.avatar, .reply-avatar');
            if (cont) {
              var l = cont.querySelector('.avatar-letter, .reply-avatar > span');
              if (l) l.style.display = 'none';
            }
          });
        }
        img.src = URL.createObjectURL(info.blob);
      })
      .catch(function (e) {
        console.warn('HEIC fail:', e);
        img.style.display = 'none';
      });
  }
  window.fixHeicImg = fixHeicImg;

  // 只绑定错误兜底,不预取头像;回复增量加载后再次调用即可
  function processAvatars() {
    Array.prototype.forEach.call(document.querySelectorAll('.avatar-img, .reply-avatar-img'), function (img) {
      if (!img._heicBound) {
        img._heicBound = true;
        img.addEventListener('error', function () { fixHeicImg(img); });
      }
      if (!img.getAttribute('loading')) img.setAttribute('loading', 'lazy');
    });
    Array.prototype.forEach.call(document.querySelectorAll('.comment-image'), function (img) {
      if (!img.getAttribute('loading')) img.setAttribute('loading', 'lazy');
      if (!img.getAttribute('alt')) img.setAttribute('alt', '评论图片');
    });
  }

  /* ---------- 图片灯箱 ---------- */
  var _lightbox = null;
  function closeLightbox() {
    if (!_lightbox) return;
    document.removeEventListener('keydown', onLightboxKey, true);
    document.body.classList.remove('modal-open');
    var prev = _lightbox._prevFocus;
    _lightbox.remove();
    _lightbox = null;
    if (prev && prev.focus) { try { prev.focus(); } catch (e) { /* ignore */ } }
  }
  function onLightboxKey(e) {
    if (e.key === 'Escape') { e.preventDefault(); closeLightbox(); }
  }
  function openLightbox(src, alt) {
    closeLightbox();
    var overlay = document.createElement('div');
    overlay.className = 'image-lightbox';
    overlay.setAttribute('role', 'dialog');
    overlay.setAttribute('aria-modal', 'true');
    overlay.setAttribute('aria-label', alt || '评论图片预览');
    overlay.innerHTML = '<button type="button" class="lightbox-close" aria-label="关闭预览">&times;</button><img src="' + src.replace(/"/g, '&quot;') + '" alt="' + (alt || '').replace(/"/g, '&quot;') + '">';
    document.body.appendChild(overlay);
    document.body.classList.add('modal-open');
    overlay._prevFocus = document.activeElement;
    overlay.querySelector('.lightbox-close').focus();
    overlay.addEventListener('click', function (e) {
      if (e.target === overlay || e.target.classList.contains('lightbox-close')) closeLightbox();
    });
    document.addEventListener('keydown', onLightboxKey, true);
  }

  document.addEventListener('click', function (e) {
    var target = e.target;
    if (!target.classList || !target.classList.contains('comment-image')) return;
    openLightbox(target.src, target.alt || '');
  });

  /* ---------- 启动 ---------- */
  function boot() {
    initFontSize();
    processAvatars();
    // 给回复列表补 aria 关联
    Array.prototype.forEach.call(document.querySelectorAll('.reply-toggle'), function (btn, i) {
      var sec = btn.closest('.reply-section');
      var list = sec && sec.querySelector('.reply-list');
      if (!list) return;
      list.id = list.id || ('reply-list-' + i);
      btn.setAttribute('aria-controls', list.id);
      btn.setAttribute('aria-expanded', list.style.display === 'block' ? 'true' : 'false');
    });
    Array.prototype.forEach.call(document.querySelectorAll('.expand-btn'), function (btn) {
      btn.setAttribute('role', 'button');
      btn.setAttribute('tabindex', '0');
      btn.setAttribute('aria-expanded', 'false');
      btn.addEventListener('keydown', function (e) {
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toggleExpand(btn); }
      });
    });
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
