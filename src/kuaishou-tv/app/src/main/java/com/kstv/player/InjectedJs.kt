package com.kstv.player

/**
 * 注入到快手 PC 网页里的桥接脚本。
 *
 * 设计原则：不自己复刻推荐算法/签名，只把遥控器按键翻译成页面操作。
 * 页面自己会算 __NS_hxfalcon(sig4) + kww，自己处理登录态与个性化推荐。
 */
object InjectedJs {

    val SCRIPT: String = """
(function () {
  if (window.__ksTv) { return 'already'; }

  var B = window.KsBridge;
  function log(m) { try { B && B.log(String(m)); } catch (e) {} }
  function vw() { return window.innerWidth; }
  function vh() { return window.innerHeight; }
  function video() {
    return document.querySelector('.swiper-feed .swiper-slide-active video') ||
      document.querySelector('video');
  }
  function src() { var v = video(); return v ? (v.currentSrc || v.src || '') : ''; }

  function visible(el) {
    if (!el) return false;
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  function clickEl(el) {
    if (!el) return false;
    try {
      var r = el.getBoundingClientRect();
      var x = r.left + r.width / 2, y = r.top + r.height / 2;
      var opts = { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y };
      el.dispatchEvent(new MouseEvent('mousedown', opts));
      el.dispatchEvent(new MouseEvent('mouseup', opts));
      el.dispatchEvent(new MouseEvent('click', opts));
      return true;
    } catch (e) { return false; }
  }

  /** 在某个相对位置点击，返回被点中元素的描述 */
  function tapRatio(rx, ry) {
    var x = Math.round(vw() * rx), y = Math.round(vh() * ry);
    var stack = document.elementsFromPoint(x, y) || [];
    for (var i = 0; i < stack.length; i++) {
      var el = stack[i];
      if (el === document.body || el === document.documentElement) break;
      if (!visible(el)) continue;
      clickEl(el);
      var cls = (el.className && el.className.toString) ? el.className.toString().slice(0, 40) : '';
      return el.tagName + '.' + cls;
    }
    return '';
  }

  function byText(txt) {
    var all = document.querySelectorAll('div,span,button,a,p,li');
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (!visible(el)) continue;
      var t = (el.textContent || '').trim();
      if (t === txt && el.children.length <= 3) return el;
    }
    return null;
  }

  function key(name, code) {
    var opts = { key: name, code: name, keyCode: code, which: code, bubbles: true, cancelable: true };
    [document.body, video()].forEach(function (t) {
      if (!t) return;
      try {
        t.dispatchEvent(new KeyboardEvent('keydown', opts));
        t.dispatchEvent(new KeyboardEvent('keyup', opts));
      } catch (e) {}
    });
  }

  /** 记录期望切换，稍后自检是否真的换视频了 */
  var pending = null;

  function switchVideo(dir) {
    var before = src();
    // 1) 精确类名（实测：右侧 DIV.next-btn 容器内含 DIV.prev / DIV.next）
    var el = dir > 0
      ? (document.querySelector('.next-btn .next') || document.querySelector('.next'))
      : (document.querySelector('.next-btn .prev') || document.querySelector('.prev'));
    if (el) {
      clickEl(el);
      log('switch:' + (dir > 0 ? 'next' : 'prev') + ' bySelector');
    } else if (!cleanVideo) {
      // 2) 兜底：按位置点
      var tries = dir > 0
        ? [[0.955, 0.380], [0.945, 0.380], [0.955, 0.420]]
        : [[0.955, 0.320], [0.945, 0.320], [0.955, 0.360]];
      for (var i = 0; i < tries.length; i++) {
        var hit = tapRatio(tries[i][0], tries[i][1]);
        log('switch tap@' + tries[i].join(',') + ' -> ' + hit);
        if (hit) break;
      }
    }
    // 3) 自检：没换视频就补发方向键
    setTimeout(function () {
      if (src() === before) {
        key(dir > 0 ? 'ArrowDown' : 'ArrowUp', dir > 0 ? 40 : 38);
        log('switch:keydown fallback (src unchanged)');
      } else {
        log('switch:ok');
      }
    }, 900);
    pending = before;
  }

  var cleanVideo = null;
  var cleanAncestors = [];
  var layoutScheduled = false;

  function removeWebToolbar() {
    // 原生导航已提供搜索与登录，网页头部及其占位都可以折叠。
    var toolbar = document.querySelector('.header-container');
    var upload = Array.from(document.querySelectorAll('span,button,a,div')).find(function (el) {
      return el.childElementCount <= 2 && el.textContent.trim() === '上传作品';
    });
    for (var el = upload && upload.parentElement; el && el !== document.body; el = el.parentElement) {
      var rect = el.getBoundingClientRect();
      var text = el.textContent;
      if (el.querySelector('video')) break;
      if (rect.top < 120 && rect.height > 0 && rect.height <= 140 && rect.width >= vw() * 0.70 &&
          text.includes('快币充值') && (text.includes('返回旧版') || text.includes('快手轻量版'))) {
        toolbar = el;
      }
    }
    if (toolbar && !toolbar.querySelector('video')) toolbar.classList.add('ks-tv-web-toolbar');
  }

  function updateCleanVideo() {
    var current = location.pathname === '/new-reco' ? video() : null;
    document.documentElement.classList.toggle('ks-tv-clean', !!current);
    if (current) {
      var parent = current.parentElement;
      var samePath = cleanAncestors.every(function (el) {
        if (parent !== el) return false;
        parent = parent.parentElement;
        return true;
      });
      if (current === cleanVideo && samePath && parent === document.documentElement) {
        sizeCleanVideo(current);
        return;
      }
    }
    if (cleanVideo) cleanVideo.classList.remove('ks-tv-video');
    cleanAncestors.forEach(function (el) { el.classList.remove('ks-tv-video-parent'); });
    cleanAncestors = [];
    cleanVideo = current;
    if (!current) return;
    current.classList.add('ks-tv-video');
    for (var el = current.parentElement; el && el !== document.documentElement; el = el.parentElement) {
      el.classList.add('ks-tv-video-parent');
      cleanAncestors.push(el);
    }
    sizeCleanVideo(current);
  }

  function sizeCleanVideo(current) {
    if (!current.videoWidth || !current.videoHeight) return;
    // 旧版 WebView 用实际元素尺寸合成视频，按片源比例在可用区域内居中。
    var scale = Math.min(vw() / current.videoWidth, vh() / current.videoHeight);
    var width = Math.round(current.videoWidth * scale);
    var height = Math.round(current.videoHeight * scale);
    current.style.setProperty('--ks-tv-video-width', width + 'px');
    current.style.setProperty('--ks-tv-video-height', height + 'px');
    current.style.setProperty('--ks-tv-video-left', (vw() - width) / 2 + 'px');
    current.style.setProperty('--ks-tv-video-top', (vh() - height) / 2 + 'px');
  }

  function updateLayout() {
    if (!document.querySelector('.ks-tv-web-toolbar')) removeWebToolbar();
    updateCleanVideo();
  }

  window.__ksTv = {
    next: function () { switchVideo(1); return true; },
    prev: function () { switchVideo(-1); return true; },
    playbackState: function () {
      var v = video();
      if (!v || !v.readyState) return null;
      return [v.currentTime, Number.isFinite(v.duration) ? v.duration : 0, v.paused];
    },
    toggle: function () {
      var v = video();
      if (!v) { log('toggle:novideo'); return false; }
      if (v.paused) { v.play().catch(function () {}); log('toggle:play'); }
      else { v.pause(); log('toggle:pause'); }
      return true;
    },
    /** 快进/快退，delta 单位秒 */
    seek: function (delta) {
      var v = video();
      if (!v || !Number.isFinite(v.duration) || v.duration <= 0) return false;
      var t = Math.max(0, Math.min(v.currentTime + delta, v.duration - 0.3));
      v.currentTime = t;
      log('seek ' + delta + ' -> ' + t.toFixed(1));
      return true;
    },
    login: function () {
      var el = byText('立即登录') || byText('登录') || byText('登录/注册') || byText('扫码登录');
      if (!el) {
        var actions = document.querySelectorAll('.workbench > .sidebar button, .workbench > .sidebar a, .workbench > .sidebar div, .header-container button, .header-container a');
        el = Array.prototype.find.call(actions, function (action) {
          return /^(立即登录|登录|登录\/注册|扫码登录)$/.test((action.textContent || '').trim());
        });
      }
      if (el) { el.click(); log('login:clicked'); return true; }
      log('login:notfound');
      return false;
    },
    loginPoint: function () {
      var el = byText('立即登录') || byText('登录') || byText('登录/注册');
      if (!el || !vw()) return null;
      var r = el.getBoundingClientRect();
      return [r.left + r.width / 2, r.top + r.height / 2];
    },
    dismiss: function () {
      var el = byText('取消') || byText('关闭') || byText('以后再说') || byText('我知道了');
      if (el) { clickEl(el); return true; }
      key('Escape', 27);
      return false;
    },
    autoplay: function () {
      var v = video();
      if (!v) return false;
      // 自动播放常被静音策略拦住，这里强制解除静音
      try { v.muted = false; v.volume = 1; } catch (e) {}
      if (v.paused) { try { v.play(); } catch (e) {} }
      // 页面自己会弹“当前为静音，是否要打开声音？”
      var btn = byText('打开声音');
      if (btn) { clickEl(btn); log('unmute:clicked'); }
      return true;
    },
    /** 诊断：把右侧竖排按钮与页面结构吐给原生 */
    dump: function () {
      log('DUMP url=' + location.href + ' title=' + document.title + ' video=' + (video() ? 'yes' : 'no') + ' vw=' + vw() + ' vh=' + vh());
      var path = [];
      for (var node = video(); node && node !== document.documentElement; node = node.parentElement) {
        var box = node.getBoundingClientRect();
        path.push(node.tagName + '.' + node.className + '@' + Math.round(box.top) + ':' + Math.round(box.height));
      }
      var header = document.querySelector('.ks-tv-web-toolbar');
      console.info('TV_LAYOUT header=' + (header ? header.className : '') + ' video=' + path.join(' / '));
      log('SRC ' + src().slice(0, 160));
      var cands = [];
      var rx0 = vw() * 0.80;
      var all = document.querySelectorAll('div,button,span,i,svg');
      for (var i = 0; i < all.length; i++) {
        var el = all[i];
        var r = el.getBoundingClientRect();
        if (r.width < 18 || r.width > 110 || r.height < 18 || r.height > 110) continue;
        if (r.left < rx0) continue;
        if (r.top < vh() * 0.10 || r.top > vh() * 0.80) continue;
        var cls = (el.className && el.className.toString) ? el.className.toString().slice(0, 30) : '';
        cands.push(Math.round(r.left) + ',' + Math.round(r.top) + ' ' + Math.round(r.width) + 'x' + Math.round(r.height) + ' ' + el.tagName + '.' + cls);
        if (cands.length > 25) break;
      }
      log('RIGHT_BTNS ' + JSON.stringify(cands));
      log('LOGIN_BTN ' + (byText('立即登录') ? 'yes' : 'no') + ' cookieLen=' + (document.cookie || '').length
          + ' hasUserId=' + /userId=/.test(document.cookie || ''));
    },
    cosmetics: function () {
      if (document.__ksCss) return;
      document.__ksCss = true;
      var css = '::-webkit-scrollbar{display:none!important}'
        + 'body{cursor:none!important}'
        + '.wb-left,.workbench > .sidebar,.header-container .navbar,'
        + '.header-container .search-container,.header-container .buttons,'
        + '.header-container .search,.header-container .logo,'
        + '.ks-tv-web-toolbar,a[href^="https://live.kuaishou.com/"]{display:none!important}'
        + 'html.ks-tv-clean,html.ks-tv-clean body{background:#000!important;overflow:hidden!important}'
        + '.ks-tv-clean body *,.ks-tv-clean body *::before,.ks-tv-clean body *::after{visibility:hidden!important}'
        + '.ks-tv-clean .ks-tv-video-parent{transform:none!important;translate:none!important;'
        + 'rotate:none!important;scale:none!important;perspective:none!important;filter:none!important;'
        + 'backdrop-filter:none!important;contain:none!important;content-visibility:visible!important;'
        + 'will-change:auto!important;overflow:visible!important;clip-path:none!important;'
        + 'opacity:1!important;mask:none!important}'
        + '.ks-tv-clean video.ks-tv-video{visibility:visible!important;position:fixed!important;'
        + 'top:var(--ks-tv-video-top,0px)!important;left:var(--ks-tv-video-left,0px)!important;'
        + 'right:auto!important;bottom:auto!important;'
        + 'width:var(--ks-tv-video-width,100vw)!important;height:var(--ks-tv-video-height,100vh)!important;max-width:none!important;'
        + 'max-height:none!important;min-width:0!important;min-height:0!important;margin:0!important;'
        + 'padding:0!important;border:0!important;border-radius:0!important;transform:none!important;'
        + 'object-fit:contain!important;object-position:center!important;background:#000!important;'
        + 'clip-path:none!important;opacity:1!important;z-index:2147483647!important}';
      if (location.pathname === '/new-reco') css += 'body{overflow:hidden!important}';
      var s = document.createElement('style');
      s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    }
  };

  var last = '';
  var unmuteTries = 0;
  var errStreak = 0;
  var recoverTries = 0;

  setInterval(function () {
    var v = video();
    var cur = v ? (v.currentSrc || v.src || '') : '';
    var ck = document.cookie || '';
    var logged = /userId=/.test(ck) || /passToken=/.test(ck);
    try { B && B.onLoginState(logged, ''); } catch (e) {}

    // 没有视频时：判断是不是页面自己的错误态，自动点「刷新」恢复
    if (!cur) {
      var txt = document.body ? (document.body.innerText || '') : '';
      if (/加载失败|刷新重试|网络不给力|出错了|稍后再试/.test(txt)) {
        errStreak++;
        if (errStreak >= 3 && recoverTries < 6) {
          recoverTries++;
          errStreak = 0;
          var btn = byText('刷新') || byText('重试') || byText('刷新重试');
          if (btn) {
            clickEl(btn);
            log('recover:refresh#' + recoverTries);
          } else {
            log('recover:reload#' + recoverTries);
            try { location.reload(); } catch (e) {}
          }
        }
      }
      return;
    }
    errStreak = 0;

    // 快手会因为“没有用户手势”把视频静音，这里持续纠正
    if (v.muted && unmuteTries < 30) {
      v.muted = false;
      unmuteTries++;
    }

    if (cur !== last) {
      last = cur;
      try { B && B.onVideo(cur, document.title, v.duration || 0, 0, !!v.paused); } catch (e) {}
    }
  }, 1200);

  window.__ksTv.cosmetics();
  updateLayout();
  function scheduleLayout() {
    if (layoutScheduled) return;
    layoutScheduled = true;
    requestAnimationFrame(function () {
      layoutScheduled = false;
      updateLayout();
    });
  }
  new MutationObserver(function (changes) {
    if (changes.some(function (change) {
      return change.type === 'childList' || change.target.classList.contains('swiper-slide');
    })) scheduleLayout();
  }).observe(document.documentElement, {
    childList: true, subtree: true, attributes: true, attributeFilter: ['class']
  });
  window.addEventListener('resize', scheduleLayout);
  document.addEventListener('loadedmetadata', scheduleLayout, true);
  document.addEventListener('resize', scheduleLayout, true);
  setTimeout(function () { window.__ksTv.autoplay(); }, 1500);
  setTimeout(function () { window.__ksTv.dump(); }, 4000);

  return 'injected';
})();
    """.trimIndent()
}
