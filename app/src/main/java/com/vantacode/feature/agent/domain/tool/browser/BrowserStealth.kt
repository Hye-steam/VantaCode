package com.vantacode.feature.agent.domain.tool.browser

/**
 * 浏览器指纹补丁。
 *
 * 内置 WebView 有一批固有特征会被风控识别，实测（bot.sannysoft.com）：
 *
 *   window.chrome          -> undefined   （真实 Chrome 是 object）
 *   navigator.plugins      -> 0 个        （真实 Chrome 至少 3 个）
 *   navigator.plugins 类型 -> failed      （不是 PluginArray）
 *   Notification.permission -> denied     （真实浏览器是 default）
 *
 * navigator.webdriver 本来就是 false（WebView 不是自动化框架），不需要改。
 *
 * 这个脚本在每次页面开始加载时注入。不能只注入一次：导航会重建
 * JS 上下文，之前补的东西全部丢失。
 *
 * 注入时机必须在页面自己的脚本之前。onPageStarted 已经算早，但页面内联
 * 脚本可能更早执行；所以脚本本身做了幂等保护（已打补丁就跳过），
 * 并在 DOMContentLoaded 时再补一次兜底。
 */
internal object BrowserStealth {

    /**
     * 补丁脚本。
     *
     * 只补「能稳定复现的固有缺失」，不碰 Canvas/WebGL 这类需要按设备
     * 真实取值的指纹——伪造得不对反而更容易被判定为异常。
     */
    val SCRIPT: String = """
    (function() {
      'use strict';
      if (window.__vc_stealth__) return;
      window.__vc_stealth__ = true;

      // 1) window.chrome：WebView 默认没有，而真实 Chrome 一定有。
      //    只要存在即可，内部字段不要求实现完整。
      try {
        if (!window.chrome) {
          Object.defineProperty(window, 'chrome', {
            value: {
              runtime: {},
              loadTimes: function() {},
              csi: function() {},
              app: { isInstalled: false }
            },
            writable: true,
            configurable: true,
            enumerable: true
          });
        }
      } catch (e) {}

      // 2) navigator.plugins：伪装成 PluginArray，带 3 个常见 PDF 插件。
      try {
        if (!navigator.plugins || navigator.plugins.length === 0) {
          var list = [
            { name: 'PDF Viewer', filename: 'internal-pdf-viewer', description: 'Portable Document Format' },
            { name: 'Chrome PDF Viewer', filename: 'internal-pdf-viewer', description: 'Portable Document Format' },
            { name: 'Chromium PDF Viewer', filename: 'internal-pdf-viewer', description: 'Portable Document Format' }
          ];
          list.item = function(i) { return this[i] || null; };
          list.namedItem = function(n) {
            for (var i = 0; i < this.length; i++) if (this[i].name === n) return this[i];
            return null;
          };
          Object.setPrototypeOf(list, window.PluginArray ? window.PluginArray.prototype : Object.prototype);
          Object.defineProperty(navigator, 'plugins', {
            get: function() { return list; },
            configurable: true
          });
        }
      } catch (e) {}

      // 3) navigator.mimeTypes：与 plugins 配套，单独查也会露馅
      try {
        if (!navigator.mimeTypes || navigator.mimeTypes.length === 0) {
          var types = [
            { type: 'application/pdf', suffixes: 'pdf', description: 'Portable Document Format' },
            { type: 'text/pdf', suffixes: 'pdf', description: 'Portable Document Format' }
          ];
          types.item = function(i) { return this[i] || null; };
          types.namedItem = function(n) {
            for (var i = 0; i < this.length; i++) if (this[i].type === n) return this[i];
            return null;
          };
          Object.setPrototypeOf(types, window.MimeTypeArray ? window.MimeTypeArray.prototype : Object.prototype);
          Object.defineProperty(navigator, 'mimeTypes', {
            get: function() { return types; },
            configurable: true
          });
        }
      } catch (e) {}

      // 4) permissions.query：WebView 对 notifications 返回 denied，
      //    真实浏览器是 prompt。只改 notifications 一项，其余保持原样。
      try {
        var origQuery = navigator.permissions && navigator.permissions.query;
        if (origQuery) {
          navigator.permissions.query = function(p) {
            if (p && p.name === 'notifications') {
              return Promise.resolve({ state: 'prompt', onchange: null });
            }
            return origQuery.apply(navigator.permissions, arguments);
          };
        }
      } catch (e) {}

      // 5) Notification.permission：与上一条保持一致
      try {
        if (window.Notification && window.Notification.permission === 'denied') {
          Object.defineProperty(window.Notification, 'permission', {
            get: function() { return 'default'; },
            configurable: true
          });
        }
      } catch (e) {}

      // 6) languages 一致性：部分检测会比对 navigator.languages 与
      //    Accept-Language，WebView 有时只给一个值，这里补齐常见组合。
      try {
        if (!navigator.languages || navigator.languages.length === 0) {
          Object.defineProperty(navigator, 'languages', {
            get: function() { return ['zh-CN', 'zh', 'en-US', 'en']; },
            configurable: true
          });
        }
      } catch (e) {}

      // 7) 防止页面把 webdriver 改写回来（正常是 undefined）
      try {
        if (navigator.webdriver !== undefined) {
          Object.defineProperty(navigator, 'webdriver', {
            get: function() { return undefined; },
            configurable: true
          });
        }
      } catch (e) {}
    })();
    """.trimIndent()

    /** 注入脚本的包装：失败时静默，不打断页面加载。 */
    fun inject(webView: android.webkit.WebView) {
        runCatching {
            webView.evaluateJavascript(SCRIPT, null)
        }
    }

    /**
     * 去掉 UA 里的 WebView 标记。
     *
     * 默认 UA 含 `; wv` 和 `Version/4.0`，任何站点一看就知道是 WebView。
     * 换成同版本的普通 Chrome UA，保留真实设备与 Chrome 版本号，
     * 只把包装层换掉。
     */
    fun desktopLikeUserAgent(original: String): String = original
        .replace("; wv)", ")")
        .replace(" Version/4.0", "")
}
