package io.github.clearfeed.web

object WebFeedInjector {

    fun buildConfigUpdateScript(
        displayMode: String,
        enableFiltering: Boolean,
        isZh: Boolean = true
    ): String {
        val safeMode = when (displayMode.uppercase()) {
            "STEALTH", "MASK", "BADGE", "OFF" -> displayMode.uppercase()
            else -> "STEALTH"
        }
        return "if (window.__clearFeedSetConfig) { window.__clearFeedSetConfig('$safeMode', $enableFiltering, $isZh); }"
    }

    fun buildViewportOverrideScript(forceWideDesktop: Boolean): String {
        return if (forceWideDesktop) {
            """
(function() {
  var head = document.head || document.getElementsByTagName('head')[0];
  if (!head) return;
  var w = Math.min(window.screen.width || 412, window.innerWidth || 412);
  var scale = Math.max(0.28, Math.min(1, (w / 1080))).toFixed(2);
  var content = 'width=1080, initial-scale=' + scale + ', minimum-scale=0.25, maximum-scale=3.0, user-scalable=yes';
  var meta = document.querySelector('meta[name="viewport"]');
  if (!meta) {
    meta = document.createElement('meta');
    meta.name = 'viewport';
    head.appendChild(meta);
  }
  meta.setAttribute('content', content);
})();
            """.trimIndent()
        } else {
            """
(function() {
  var head = document.head || document.getElementsByTagName('head')[0];
  if (!head) return;
  var content = 'width=device-width, initial-scale=1, minimum-scale=0.35, maximum-scale=3.0, user-scalable=yes';
  var meta = document.querySelector('meta[name="viewport"]');
  if (!meta) {
    meta = document.createElement('meta');
    meta.name = 'viewport';
    head.appendChild(meta);
  }
  meta.setAttribute('content', content);
})();
            """.trimIndent()
        }
    }

    fun buildDesktopEnvAlignmentScript(): String {
        return """
(function() {
  try {
    var plat = (navigator.platform || '');
    if (plat.indexOf('Linux') === 0) {
      Object.defineProperty(navigator, 'platform', {
        get: function() { return 'MacIntel'; },
        configurable: true
      });
    }
  } catch (e) {}
  try {
    if (navigator.webdriver) {
      Object.defineProperty(navigator, 'webdriver', {
        get: function() { return false; },
        configurable: true
      });
    }
  } catch (e) {}
})();
        """.trimIndent()
    }

    fun buildBootstrapScript(
        displayMode: String,
        enableFiltering: Boolean,
        isZh: Boolean = true
    ): String {
        val safeMode = when (displayMode.uppercase()) {
            "STEALTH", "MASK", "BADGE", "OFF" -> displayMode.uppercase()
            else -> "STEALTH"
        }
        return """
(function() {
  if (window.__clearFeedInstalled) {
    if (window.__clearFeedSetConfig) {
      window.__clearFeedSetConfig('$safeMode', $enableFiltering, $isZh);
    }
    if (window.__clearFeedScanNow) {
      window.__clearFeedScanNow();
    }
    return;
  }
  window.__clearFeedInstalled = true;

  var state = {
    mode: '$safeMode',
    enabled: $enableFiltering,
    isZh: $isZh,
    nextId: 1,
    postsById: {},
    verdictsById: {},
    verdictsByKey: {},
    verdictKeyOrder: [],
    whitelistedKeys: {},
    factChecksById: {},
    expandedById: {},
    ghostMenuById: {},
    whitelistedById: {},
    isRendering: false,
    rafPending: false,
    scanTimer: null,
    observer: null
  };

  function injectStyles() {
    if (document.getElementById('clearfeed-styles')) return;
    var style = document.createElement('style');
    style.id = 'clearfeed-styles';
    style.textContent = [
      '.cf-hidden-content { display: none !important; }',
      '.cf-stealth-hidden, [data-cf-stealth-hidden="1"] { display: none !important; }',
      '.cf-xhs-card-flagged { border-radius: 12px !important; box-sizing: border-box !important; }',
      '.cf-xhs-soft-dim { opacity: 0.78 !important; transition: opacity 0.15s ease; }',
      '.cf-xhs-dimmed { opacity: 0.08 !important; filter: blur(6px) !important; pointer-events: none !important; }',
      '.cf-xhs-ghost-blur { filter: blur(14px) grayscale(95%) !important; opacity: 0.14 !important; pointer-events: none !important; transition: opacity 0.2s ease, filter 0.2s ease; }',
      '[data-cf-ghost="1"] { box-shadow: none !important; border: 1px dashed rgba(128, 134, 148, 0.28) !important; background: rgba(128, 134, 148, 0.10) !important; border-radius: 12px !important; overflow: hidden !important; box-sizing: border-box !important; }',
      '[data-cf-ghost="1"] > *:not(.cf-xhs-ghost-tap-shield):not(.cf-xhs-ghost-pill) { opacity: 0.16 !important; filter: blur(12px) grayscale(100%) !important; pointer-events: none !important; transition: opacity 0.2s ease, filter 0.2s ease; }',
      '.cf-xhs-ghost-tap-shield {',
      '  position: absolute; inset: 0; z-index: 25; cursor: pointer; border-radius: 12px;',
      '  display: flex; flex-direction: column; align-items: center; justify-content: center;',
      '  text-align: center; padding: 12px; gap: 4px; box-sizing: border-box;',
      '  background: rgba(128, 134, 148, 0.06);',
      '  -webkit-backdrop-filter: blur(2px); backdrop-filter: blur(2px);',
      '}',
      '.cf-xhs-ghost-label {',
      '  color: rgba(110, 118, 132, 0.88); font-size: 11.5px; font-weight: 500; line-height: 1.35;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '}',
      '.cf-xhs-ghost-reason {',
      '  color: rgba(120, 128, 142, 0.80); font-size: 10.5px; font-weight: 400; line-height: 1.35;',
      '  max-width: 92%; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '}',
      '.cf-xhs-ghost-hint {',
      '  color: rgba(132, 140, 154, 0.62); font-size: 10px; line-height: 1.2; margin-top: 2px;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '}',
      '.cf-xhs-ghost-pill {',
      '  position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%); z-index: 26;',
      '  display: flex; flex-wrap: wrap; align-items: center; justify-content: center;',
      '  gap: 6px; padding: 8px 10px; border-radius: 10px; max-width: 92%;',
      '  background: rgba(20, 22, 28, 0.90); border: 1px solid rgba(255,255,255,0.16);',
      '  color: #e5e7eb; font-size: 11.5px; box-sizing: border-box;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '}',
      '.cf-xhs-badge-overlay {',
      '  position: absolute; top: 8px; left: 8px; right: 8px; z-index: 25;',
      '  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between;',
      '  gap: 6px; padding: 7px 10px; border-radius: 10px;',
      '  background: rgba(16, 18, 24, 0.90);',
      '  -webkit-backdrop-filter: blur(6px); backdrop-filter: blur(6px);',
      '  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.35);',
      '  border: 1px solid rgba(255, 152, 0, 0.65);',
      '  color: #f9fafb; font-size: 12.5px; line-height: 1.35;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '  box-sizing: border-box;',
      '}',
      '.cf-xhs-mask-overlay {',
      '  position: absolute; inset: 0; z-index: 25;',
      '  display: flex; flex-direction: column; align-items: center; justify-content: center;',
      '  text-align: center; gap: 8px; padding: 12px; border-radius: 12px;',
      '  background: rgba(18, 20, 26, 0.90);',
      '  -webkit-backdrop-filter: blur(4px); backdrop-filter: blur(4px);',
      '  border: 1px solid rgba(255,152,0,0.55);',
      '  color: #f3f4f6; font-size: 13px; line-height: 1.4;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '  box-sizing: border-box;',
      '}',
      '.cf-x-tweet-flagged { background: rgba(255, 152, 0, 0.06) !important; border-radius: 8px !important; }',
      '.cf-feed-flagged { background: rgba(255, 152, 0, 0.06) !important; border-radius: 8px !important; }',
      '.cf-collapsed-bar {',
      '  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between;',
      '  gap: 6px; margin: 4px 8px; padding: 7px 10px; border-radius: 8px;',
      '  background: rgba(24, 28, 36, 0.65); border: 1px solid rgba(255,255,255,0.10);',
      '  color: #9ca3af; font-size: 11.5px; line-height: 1.35;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '  box-sizing: border-box;',
      '}',
      '.cf-badge-bar {',
      '  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between;',
      '  gap: 6px; margin: 4px 6px 6px 6px; padding: 7px 10px; border-radius: 10px;',
      '  background: rgba(24,28,36,0.94); border: 1px solid rgba(255,152,0,0.65);',
      '  color: #f3f4f6; font-size: 13px; line-height: 1.35;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '  box-sizing: border-box; z-index: 20; position: relative;',
      '}',
      '.cf-info { display: flex; align-items: center; gap: 6px; flex: 1; min-width: 140px; }',
      '.cf-dot { width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; }',
      '.cf-actions { display: flex; align-items: center; gap: 6px; flex-shrink: 0; }',
      '.cf-btn {',
      '  border: 1px solid rgba(255,255,255,0.22); background: rgba(255,255,255,0.08);',
      '  color: #f9fafb; border-radius: 8px; padding: 3px 8px; font-size: 11px;',
      '  cursor: pointer; line-height: 1.3; white-space: nowrap;',
      '}',
      '.cf-btn-primary { background: #2563eb; border-color: #3b82f6; color: #fff; font-weight: 600; }',
      '.cf-factcheck-box {',
      '  margin: 4px 8px 8px 8px; padding: 10px 12px; border-radius: 10px;',
      '  background: #131823; border: 1px solid rgba(96,165,250,0.45);',
      '  color: #e5e7eb; font-size: 12px; line-height: 1.45;',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;',
      '  box-sizing: border-box; position: relative; z-index: 10;',
      '}',
      '.cf-fc-sources { margin-top: 6px; color: #93c5fd; font-size: 11px; }'
    ].join('\n');
    (document.head || document.documentElement).appendChild(style);
  }

  function isXHost() {
    var h = (location.hostname || '').toLowerCase();
    return h.indexOf('x.com') !== -1 || h.indexOf('twitter.com') !== -1;
  }

  function isXhsHost() {
    var h = (location.hostname || '').toLowerCase();
    return h.indexOf('xiaohongshu.com') !== -1 ||
      h.indexOf('rednote.com') !== -1 ||
      h.indexOf('xhslink.com') !== -1;
  }

  function isRedditHost() {
    var h = (location.hostname || '').toLowerCase();
    return h.indexOf('reddit.com') !== -1 || h.indexOf('redd.it') !== -1;
  }

  function isThreadsHost() {
    var h = (location.hostname || '').toLowerCase();
    return h.indexOf('threads.net') !== -1 || h.indexOf('threads.com') !== -1;
  }

  function isBlueskyHost() {
    var h = (location.hostname || '').toLowerCase();
    return h.indexOf('bsky.app') !== -1;
  }

  function isZhihuHost() {
    var h = (location.hostname || '').toLowerCase();
    return h.indexOf('zhihu.com') !== -1;
  }

  function getOrAssignId(el) {
    var id = el.getAttribute('data-cf-id');
    if (!id) {
      id = 'cf_' + (state.nextId++);
      el.setAttribute('data-cf-id', id);
    }
    return id;
  }

  function isNearViewport(el) {
    var rect = el.getBoundingClientRect();
    if (rect.width < 30 || rect.height < 30) return false;
    var vh = window.innerHeight || 800;
    return rect.bottom >= -300 && rect.top <= vh + 900;
  }

  function extractPrimaryImageUrl(container, preferredSelector) {
    if (!container || !container.querySelectorAll) return '';
    var candidates = [];
    if (preferredSelector) {
      candidates = candidates.concat(Array.prototype.slice.call(container.querySelectorAll(preferredSelector)));
    }
    candidates = candidates.concat(Array.prototype.slice.call(container.querySelectorAll('img')));
    for (var i = 0; i < candidates.length; i++) {
      var img = candidates[i];
      if (!img) continue;
      var cls = (img.className || '').toString().toLowerCase();
      var alt = (img.getAttribute('alt') || '').toLowerCase();
      if (/(avatar|icon|emoji|badge|logo)/.test(cls) || /(avatar|emoji)/.test(alt)) continue;
      var rect = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
      if (rect && rect.width > 0 && rect.width < 80) continue;
      var url = img.currentSrc || img.src || img.getAttribute('data-src') || '';
      if (typeof url === 'string' && /^https?:\/\//i.test(url.trim())) {
        return url.trim();
      }
    }
    return '';
  }

  function extractXPost(article) {
    var userEl = article.querySelector('[data-testid="User-Name"]');
    var author = userEl ? (userEl.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 60) : '';
    var textEl = article.querySelector('[data-testid="tweetText"]');
    var content = textEl ? (textEl.innerText || '').trim().slice(0, 500) : '';
    var linkEl = article.querySelector('a[href*="/status/"]');
    var postKey = linkEl ? (linkEl.getAttribute('href') || '').split('?')[0] : '';
    var imageUrl = extractPrimaryImageUrl(article, '[data-testid="tweetPhoto"] img, [data-testid="card.layoutLarge.media"] img');

    var hasAd = !!article.querySelector('[data-testid="placementTracking"]');
    var adHint = hasAd ? 'Promoted' : null;
    if (!hasAd) {
      var spans = article.querySelectorAll('span');
      for (var i = 0; i < spans.length; i++) {
        var sp = spans[i];
        if (textEl && textEl.contains(sp)) continue;
        var t = (sp.textContent || '').trim().toLowerCase();
        if (t === 'ad' || t === 'promoted' || t === '广告' || t === '推广' || t === 'sponsored') {
          hasAd = true;
          adHint = (sp.textContent || '').trim();
          break;
        }
      }
    }

    if (!content && !hasAd && !imageUrl) {
      var fallback = (article.innerText || '').trim().slice(0, 260);
      if (fallback.length < 10) return null;
      content = fallback;
    }

    return {
      domId: getOrAssignId(article),
      postKey: postKey,
      platform: 'X',
      screenContext: 'SINGLE_COLUMN_FEED',
      author: author || 'X 用户',
      content: content,
      hasNativeAdMarker: hasAd,
      nativeAdHint: adHint,
      imageUrl: imageUrl
    };
  }

  function extractXhsPosts() {
    var results = [];
    var cards = Array.prototype.slice.call(
      document.querySelectorAll('section.note-item, .note-item, [class*="note-item"]')
    );
    if (cards.length === 0) {
      var links = document.querySelectorAll('a[href*="/explore/"], a[href*="/discovery/item/"]');
      var seenFallback = [];
      for (var k = 0; k < links.length; k++) {
        var container = links[k].closest('section, article, li') || links[k].parentElement;
        if (container && seenFallback.indexOf(container) === -1) {
          seenFallback.push(container);
        }
      }
      cards = seenFallback;
    }

    for (var i = 0; i < cards.length; i++) {
      var card = cards[i];
      if (hasNestedTaggedAncestor(card)) continue;
      if (!isNearViewport(card)) continue;

      var titleEl = card.querySelector('.title, a.title, .footer .title, [class*="title"]');
      var authorEl = card.querySelector('.author-wrapper .name, .author .name, .name, [class*="author"]');
      var linkEl = card.querySelector('a[href*="/explore/"], a[href*="/discovery/item/"]');
      var content = titleEl ? (titleEl.innerText || '').trim() : (card.innerText || '').trim().slice(0, 140);
      var author = authorEl ? (authorEl.innerText || '').trim().slice(0, 40) : '小红书用户';
      var postKey = linkEl ? (linkEl.getAttribute('href') || '').split('?')[0] : '';

      var cardText = (card.innerText || '');
      var hasAd = /(^|\s)(广告|赞助|品牌合作|报备笔记|推广)(\s|$)/.test(cardText) || !!card.querySelector('[class*="ad-tag"], [class*="sponsor"]');
      var imageUrl = extractPrimaryImageUrl(card, '.cover img, a.cover img');
      if (content.length < 4 && !hasAd && !imageUrl) continue;

      var cardKey = postKey || (content.slice(0, 60) + '|' + imageUrl.slice(0, 60));
      var prevKey = card.getAttribute('data-cf-post-key');
      if (prevKey === cardKey) continue;
      if (card.getAttribute('data-cf-seen') === '1') {
        if (!postKey) continue;
        if (card.getAttribute('data-cf-href') === postKey) continue;
      }
      if (prevKey !== null && prevKey !== cardKey) {
        var recycledId = card.getAttribute('data-cf-id');
        if (recycledId) {
          delete state.postsById[recycledId];
          delete state.verdictsById[recycledId];
          delete state.factChecksById[recycledId];
          delete state.expandedById[recycledId];
          delete state.ghostMenuById[recycledId];
          delete state.whitelistedById[recycledId];
        }
        clearElementUI(card);
        card.removeAttribute('data-cf-id');
      }

      if (postKey) card.setAttribute('data-cf-href', postKey);
      card.setAttribute('data-cf-post-key', cardKey);
      card.setAttribute('data-cf-seen', '1');
      card.setAttribute('data-cf-kind', 'xhs-card');
      results.push({
        domId: getOrAssignId(card),
        postKey: postKey,
        platform: 'XIAOHONGSHU',
        screenContext: 'WATERFALL_GRID',
        author: author,
        content: content.slice(0, 300),
        hasNativeAdMarker: hasAd,
        nativeAdHint: hasAd ? '广告' : null,
        imageUrl: imageUrl
      });
    }

    // Note detail overlay or page: track content key so reused Vue modal re-scans new notes
    var detailContainer = document.querySelector('#noteContainer, .note-content');
    if (detailContainer) {
      var detailTitle = document.querySelector('#detail-title, .note-content .title');
      var detailDesc = document.querySelector('#detail-desc, .note-content .desc');
      if (detailTitle || detailDesc) {
        var combined = ((detailTitle ? detailTitle.innerText : '') + '\n' + (detailDesc ? detailDesc.innerText : '')).trim();
        var detailImageUrl = extractPrimaryImageUrl(detailContainer, '.swiper-slide img, .note-slider-img');
        if (combined.length >= 6 || detailImageUrl) {
          var detailKey = (location.pathname || '') + '|' + combined.slice(0, 60);
          if (detailContainer.getAttribute('data-cf-detail-key') !== detailKey) {
            var oldId = detailContainer.getAttribute('data-cf-id');
            if (oldId) {
              delete state.verdictsById[oldId];
              delete state.factChecksById[oldId];
              delete state.expandedById[oldId];
              delete state.ghostMenuById[oldId];
              delete state.whitelistedById[oldId];
              clearElementUI(detailContainer);
            }
            detailContainer.setAttribute('data-cf-detail-key', detailKey);
            detailContainer.setAttribute('data-cf-kind', 'xhs-detail');
            var detailAuthorEl = document.querySelector('.author-wrapper .username, .author-container .name, .username');
            var detailAuthor = detailAuthorEl ? (detailAuthorEl.innerText || '').trim().slice(0, 40) : '小红书博主';
            var detailHasAd = /(品牌合作|报备笔记|广告|赞助)/.test(detailContainer.innerText || '');
            results.push({
              domId: getOrAssignId(detailContainer),
              postKey: detailKey,
              platform: 'XIAOHONGSHU',
              screenContext: 'POST_DETAIL',
              author: detailAuthor,
              content: combined.slice(0, 600),
              hasNativeAdMarker: detailHasAd,
              nativeAdHint: detailHasAd ? '品牌合作/广告' : null,
              imageUrl: detailImageUrl
            });
          }
        }
      }
    }

    return results;
  }

  function hasNestedTaggedAncestor(el) {
    var parent = el.parentElement;
    return !!(parent && parent.closest && parent.closest('[data-cf-id]'));
  }

  function extractRedditPosts() {
    var results = [];
    var nodes = document.querySelectorAll('shreddit-post, shreddit-ad-post, article[data-testid="post-container"], div[data-testid="post-container"]');
    for (var i = 0; i < nodes.length; i++) {
      var postEl = nodes[i];
      var tag = (postEl.tagName || '').toUpperCase();
      var hostEl = ((tag === 'SHREDDIT-POST' || tag === 'SHREDDIT-AD-POST') && postEl.parentElement && (postEl.parentElement.tagName || '').toUpperCase() === 'ARTICLE')
        ? postEl.parentElement
        : postEl;

      if (hostEl.getAttribute('data-cf-seen') === '1' || postEl.getAttribute('data-cf-seen') === '1') continue;
      if (hasNestedTaggedAncestor(hostEl)) continue;
      if (!isNearViewport(hostEl) && !isNearViewport(postEl)) continue;

      var title = (postEl.getAttribute('post-title') || '').trim();
      if (!title) {
        var titleEl = postEl.querySelector('[slot="title"], h1, h2, h3');
        title = titleEl ? (titleEl.innerText || titleEl.textContent || '').trim() : '';
      }

      var bodyEl = postEl.querySelector('[slot="text-body"], [data-click-id="text"], p');
      var body = bodyEl ? (bodyEl.innerText || bodyEl.textContent || '').trim() : '';

      var subreddit = (postEl.getAttribute('subreddit-prefixed-name') || '').trim();
      if (!subreddit) {
        var subEl = postEl.querySelector('a[href^="/r/"]');
        subreddit = subEl ? (subEl.innerText || subEl.textContent || '').trim() : '';
      }

      var author = (postEl.getAttribute('author') || '').trim();
      if (!author) {
        var authorEl = postEl.querySelector('a[href^="/user/"]');
        author = authorEl ? (authorEl.innerText || authorEl.textContent || '').trim() : '';
      }

      var postKey = (postEl.getAttribute('permalink') || '').split('?')[0];
      if (!postKey) {
        var linkEl = postEl.querySelector('a[href*="/comments/"]');
        postKey = linkEl ? (linkEl.getAttribute('href') || '').split('?')[0] : '';
      }

      var hasAd = tag === 'SHREDDIT-AD-POST' ||
        postEl.hasAttribute('promoted') ||
        (postEl.getAttribute('post-type') || '').toLowerCase() === 'promoted';
      var adHint = hasAd ? 'Promoted' : null;
      if (!hasAd) {
        var spans = postEl.querySelectorAll('span');
        for (var s = 0; s < spans.length; s++) {
          var sp = spans[s];
          if (bodyEl && bodyEl.contains(sp)) continue;
          var st = (sp.textContent || '').trim().toLowerCase();
          if (st === 'promoted' || st === 'sponsored' || st === '广告') {
            hasAd = true;
            adHint = (sp.textContent || '').trim();
            break;
          }
        }
      }

      var redditImg = extractPrimaryImageUrl(postEl, 'img[slot="image"], .media-element');
      var combined = (title + (body ? '\n' + body : '')).trim();
      if (!combined && !hasAd && !redditImg) {
        combined = (postEl.innerText || '').trim().slice(0, 260);
      }
      if (combined.length < 4 && !hasAd && !redditImg) continue;

      if (subreddit) {
        combined = '[' + subreddit + '] ' + combined;
      }

      hostEl.setAttribute('data-cf-seen', '1');
      postEl.setAttribute('data-cf-seen', '1');
      results.push({
        domId: getOrAssignId(hostEl),
        postKey: postKey,
        platform: 'REDDIT',
        screenContext: 'SINGLE_COLUMN_FEED',
        author: (author || 'Reddit User').slice(0, 60),
        content: combined.slice(0, 500),
        hasNativeAdMarker: hasAd,
        nativeAdHint: adHint,
        imageUrl: redditImg
      });
    }
    return results;
  }

  function extractThreadsPosts() {
    var results = [];
    var items = document.querySelectorAll('[data-pressable-container="true"], article');
    for (var i = 0; i < items.length; i++) {
      var el = items[i];
      if (el.getAttribute('data-cf-seen') === '1') continue;
      if (hasNestedTaggedAncestor(el)) continue;
      var rect = el.getBoundingClientRect();
      if (rect.height < 60) continue;
      if (!isNearViewport(el)) continue;

      var linkEl = el.querySelector('a[href*="/post/"]');
      var rawText = (el.innerText || '').replace(/\n{3,}/g, '\n\n').trim();
      if (!linkEl && rawText.length < 12) continue;

      var authorEl = el.querySelector('a[href^="/@"]');
      var author = authorEl ? (authorEl.innerText || authorEl.textContent || '').trim() : '';
      if (!author && authorEl) {
        var href = authorEl.getAttribute('href') || '';
        author = href.replace(/^\//, '').split('/')[0];
      }
      var postKey = linkEl ? (linkEl.getAttribute('href') || '').split('?')[0] : '';

      var hasAd = false;
      var adHint = null;
      var spans = el.querySelectorAll('span');
      for (var s = 0; s < spans.length; s++) {
        var t = (spans[s].textContent || '').trim().toLowerCase();
        if (t === 'sponsored' || t === 'paid partnership' || t === '赞助' || t === '广告') {
          hasAd = true;
          adHint = (spans[s].textContent || '').trim();
          break;
        }
      }

      var threadsImg = extractPrimaryImageUrl(el, null);
      if (rawText.length < 4 && !hasAd && !threadsImg) continue;

      el.setAttribute('data-cf-seen', '1');
      results.push({
        domId: getOrAssignId(el),
        postKey: postKey,
        platform: 'THREADS',
        screenContext: 'SINGLE_COLUMN_FEED',
        author: (author || 'Threads User').slice(0, 60),
        content: rawText.slice(0, 500),
        hasNativeAdMarker: hasAd,
        nativeAdHint: adHint,
        imageUrl: threadsImg
      });
    }
    return results;
  }

  function extractBlueskyPosts() {
    var results = [];
    var items = document.querySelectorAll('[data-testid^="feedItem-by-"], [data-testid^="postThreadItem-by-"]');
    for (var i = 0; i < items.length; i++) {
      var el = items[i];
      if (el.getAttribute('data-cf-seen') === '1') continue;
      if (hasNestedTaggedAncestor(el)) continue;
      if (!isNearViewport(el)) continue;

      var testId = el.getAttribute('data-testid') || '';
      var byIdx = testId.indexOf('-by-');
      var author = byIdx !== -1 ? '@' + testId.slice(byIdx + 4) : '';
      if (!author) {
        var profileEl = el.querySelector('a[href^="/profile/"]');
        author = profileEl ? (profileEl.innerText || profileEl.textContent || '').trim() : '';
      }

      var textEl = el.querySelector('[data-testid="postText"]');
      var content = textEl
        ? (textEl.innerText || textEl.textContent || '').trim()
        : (el.innerText || '').trim();
      var linkEl = el.querySelector('a[href*="/post/"]');
      var postKey = linkEl ? (linkEl.getAttribute('href') || '').split('?')[0] : '';

      var bskyImg = extractPrimaryImageUrl(el, null);
      if (content.length < 4 && !bskyImg) continue;

      el.setAttribute('data-cf-seen', '1');
      results.push({
        domId: getOrAssignId(el),
        postKey: postKey,
        platform: 'BLUESKY',
        screenContext: 'SINGLE_COLUMN_FEED',
        author: (author || 'Bluesky User').slice(0, 60),
        content: content.slice(0, 500),
        hasNativeAdMarker: false,
        nativeAdHint: null,
        imageUrl: bskyImg
      });
    }
    return results;
  }

  function extractZhihuPosts() {
    var results = [];
    var items = document.querySelectorAll('.Card.TopstoryItem, .TopstoryItem, .List-item, .Pc-feedAd-container, .Feed, .AnswerCard');
    for (var i = 0; i < items.length; i++) {
      var el = items[i];
      if (el.getAttribute('data-cf-seen') === '1') continue;
      if (hasNestedTaggedAncestor(el)) continue;
      if (!isNearViewport(el)) continue;

      var titleEl = el.querySelector('.ContentItem-title, h2, .QuestionHeader-title');
      var title = titleEl ? (titleEl.innerText || titleEl.textContent || '').trim() : '';

      var authorEl = el.querySelector('.AuthorInfo-name, .UserLink-link');
      var authorMeta = el.querySelector('.AuthorInfo meta[itemprop="name"]');
      var author = authorEl
        ? (authorEl.innerText || authorEl.textContent || '').trim()
        : (authorMeta ? (authorMeta.getAttribute('content') || '').trim() : '');

      var bodyEl = el.querySelector('.RichContent-inner, .CopyrightRichText-richText, .RichText');
      var body = bodyEl ? (bodyEl.innerText || bodyEl.textContent || '').trim() : '';

      var linkEl = el.querySelector('a[href*="/answer/"], a[href*="/p/"], a[href*="/question/"]');
      var postKey = linkEl ? (linkEl.getAttribute('href') || '').split('?')[0] : '';

      var hasAd = el.classList.contains('Pc-feedAd-container') ||
        !!el.querySelector('.Pc-feedAd-container, .Advert-badge, .MCNLinkCard, .GoodsRecommendCard, [class*="AdTag"], [data-za-detail-view-path-module="AdItem"]');
      var adHint = hasAd ? '广告/推广' : null;
      if (!hasAd) {
        var badges = el.querySelectorAll('span, div[class*="Label"], div[class*="Badge"]');
        for (var b = 0; b < badges.length; b++) {
          var node = badges[b];
          if (bodyEl && bodyEl.contains(node)) continue;
          var bt = (node.textContent || '').trim();
          if (bt === '广告' || bt === '品牌合作' || bt === '商业推广' || bt === '赞助') {
            hasAd = true;
            adHint = bt;
            break;
          }
        }
      }

      var zhihuImg = extractPrimaryImageUrl(el, '.RichContent-cover img, .ztext figure img');
      var combined = (title + (body ? '\n' + body : '')).trim();
      if (!combined && !hasAd && !zhihuImg) {
        combined = (el.innerText || '').trim().slice(0, 260);
      }
      if (combined.length < 4 && !hasAd && !zhihuImg) continue;

      el.setAttribute('data-cf-seen', '1');
      results.push({
        domId: getOrAssignId(el),
        postKey: postKey,
        platform: 'ZHIHU',
        screenContext: 'SINGLE_COLUMN_FEED',
        author: (author || '知乎用户').slice(0, 60),
        content: combined.slice(0, 500),
        hasNativeAdMarker: hasAd,
        nativeAdHint: adHint,
        imageUrl: zhihuImg
      });
    }
    return results;
  }

  function isAuthOrCaptchaView() {
    var href = (location.href || '').toLowerCase();
    if (/(\/login|\/signin|\/signup|\/register|captcha|\/verify|website-login|sec-verify)/.test(href)) {
      return true;
    }
    return !!document.querySelector('[class*="captcha"], [id*="captcha"], iframe[src*="captcha"]');
  }

  function scanAndSubmit() {
    if (!state.enabled || state.mode === 'OFF') return;
    if (isAuthOrCaptchaView()) return;
    if (!window.ClearFeedBridge || !window.ClearFeedBridge.submitBatch) return;

    var batch = [];
    if (isXHost()) {
      var tweets = document.querySelectorAll('article[data-testid="tweet"]');
      for (var i = 0; i < tweets.length; i++) {
        var art = tweets[i];
        if (art.getAttribute('data-cf-seen') === '1') continue;
        if (!isNearViewport(art)) continue;
        var post = extractXPost(art);
        if (!post) continue;
        art.setAttribute('data-cf-seen', '1');
        state.postsById[post.domId] = post;
        batch.push(post);
        if (batch.length >= 6) break;
      }
    } else if (isXhsHost()) {
      var xhs = extractXhsPosts();
      for (var j = 0; j < xhs.length; j++) {
        state.postsById[xhs[j].domId] = xhs[j];
        batch.push(xhs[j]);
        if (batch.length >= 6) break;
      }
    } else if (isRedditHost()) {
      var reddit = extractRedditPosts();
      for (var r = 0; r < reddit.length; r++) {
        state.postsById[reddit[r].domId] = reddit[r];
        batch.push(reddit[r]);
        if (batch.length >= 6) break;
      }
    } else if (isThreadsHost()) {
      var threads = extractThreadsPosts();
      for (var th = 0; th < threads.length; th++) {
        state.postsById[threads[th].domId] = threads[th];
        batch.push(threads[th]);
        if (batch.length >= 6) break;
      }
    } else if (isBlueskyHost()) {
      var bsky = extractBlueskyPosts();
      for (var bs = 0; bs < bsky.length; bs++) {
        state.postsById[bsky[bs].domId] = bsky[bs];
        batch.push(bsky[bs]);
        if (batch.length >= 6) break;
      }
    } else if (isZhihuHost()) {
      var zhihu = extractZhihuPosts();
      for (var zh = 0; zh < zhihu.length; zh++) {
        state.postsById[zhihu[zh].domId] = zhihu[zh];
        batch.push(zhihu[zh]);
        if (batch.length >= 6) break;
      }
    }

    if (batch.length > 0) {
      var uncachedBatch = [];
      for (var ub = 0; ub < batch.length; ub++) {
        var bp = batch[ub];
        var bKey = makePostCacheKey(bp.platform, bp.postKey, bp.author, bp.content);
        bp.cacheKey = bKey;
        if (state.whitelistedKeys[bKey]) {
          continue;
        }
        var cachedV = state.verdictsByKey[bKey];
        if (cachedV) {
          state.verdictsById[bp.domId] = cachedV;
          renderElement(bp.domId);
          continue;
        }
        uncachedBatch.push(bp);
      }

      if (uncachedBatch.length > 0) {
        try {
          window.ClearFeedBridge.submitBatch(JSON.stringify(uncachedBatch));
        } catch (e) {
          // Ignore transient bridge errors
        }
      }
      // Schedule follow-up if more visible items remain
      if (batch.length >= 6) {
        scheduleScan(260);
      }
    }
  }

  function makePostCacheKey(platform, postKey, author, content) {
    var pk = (postKey || '').trim();
    if (pk) return platform + '|' + pk;
    var normAuthor = (author || '').trim().slice(0, 30);
    var normText = (content || '').replace(/\s+/g, ' ').trim().slice(0, 60);
    return platform + '|' + normAuthor + '|' + normText;
  }

  function rememberVerdictByKey(cacheKey, verdict) {
    if (!cacheKey || !verdict) return;
    if (!state.verdictsByKey[cacheKey]) {
      state.verdictKeyOrder.push(cacheKey);
      if (state.verdictKeyOrder.length > 500) {
        var oldest = state.verdictKeyOrder.shift();
        if (oldest) delete state.verdictsByKey[oldest];
      }
    }
    state.verdictsByKey[cacheKey] = verdict;
  }

  function isClearFeedNode(node) {
    if (!node || node.nodeType !== 1) return false;
    if (node.hasAttribute && node.hasAttribute('data-cf-for')) return true;
    var cls = (node.className || '').toString();
    return /\bcf-/.test(cls);
  }

  function applyCachedCard(el, platform, postKey, author, content, kind) {
    if (!el || hasNestedTaggedAncestor(el)) return false;
    var cacheKey = makePostCacheKey(platform, postKey, author, content);
    if (!cacheKey) return false;
    var prevKey = el.getAttribute('data-cf-post-key');
    if (prevKey && prevKey !== cacheKey) {
      var oldId = el.getAttribute('data-cf-id');
      if (oldId) {
        delete state.postsById[oldId];
        delete state.verdictsById[oldId];
        delete state.factChecksById[oldId];
        delete state.expandedById[oldId];
        delete state.ghostMenuById[oldId];
        delete state.whitelistedById[oldId];
      }
      clearElementUI(el);
      el.removeAttribute('data-cf-id');
      el.removeAttribute('data-cf-seen');
    }
    if (postKey) el.setAttribute('data-cf-href', postKey);
    if (state.whitelistedKeys[cacheKey]) {
      el.setAttribute('data-cf-post-key', cacheKey);
      el.setAttribute('data-cf-seen', '1');
      return true;
    }
    var cached = state.verdictsByKey[cacheKey];
    if (!cached) return false;
    if (el.getAttribute('data-cf-post-key') === cacheKey && el.getAttribute('data-cf-seen') === '1') {
      return true;
    }
    el.setAttribute('data-cf-post-key', cacheKey);
    el.setAttribute('data-cf-seen', '1');
    if (kind) el.setAttribute('data-cf-kind', kind);
    var domId = getOrAssignId(el);
    state.postsById[domId] = {
      domId: domId,
      postKey: postKey || '',
      platform: platform,
      author: author || '',
      content: content || '',
      cacheKey: cacheKey
    };
    state.verdictsById[domId] = cached;
    renderElement(domId);
    return true;
  }

  function applyCachedVerdictsFast() {
    if (!state.enabled || state.mode === 'OFF' || state.isRendering) return;
    if (isAuthOrCaptchaView()) return;
    if (state.verdictKeyOrder.length === 0) return;

    if (isXhsHost()) {
      var cards = document.querySelectorAll('section.note-item, .note-item, [class*="note-item"]');
      for (var i = 0; i < cards.length; i++) {
        var c = cards[i];
        var link = c.querySelector('a[href*="/explore/"], a[href*="/discovery/item/"]');
        var pk = link ? (link.getAttribute('href') || '').split('?')[0] : '';
        if (c.getAttribute('data-cf-seen') === '1') {
          if (!pk || c.getAttribute('data-cf-href') === pk) continue;
        }
        var title = c.querySelector('.title, a.title, .footer .title, [class*="title"]');
        var auth = c.querySelector('.author-wrapper .name, .author .name, .name, [class*="author"]');
        var txt = title ? (title.innerText || '').trim() : (c.innerText || '').trim().slice(0, 140);
        var au = auth ? (auth.innerText || '').trim().slice(0, 40) : '小红书用户';
        applyCachedCard(c, 'XIAOHONGSHU', pk, au, txt, 'xhs-card');
      }
    } else if (isXHost()) {
      var tweets = document.querySelectorAll('article[data-testid="tweet"]');
      for (var t = 0; t < tweets.length; t++) {
        var art = tweets[t];
        var tLink = art.querySelector('a[href*="/status/"]');
        var tPk = tLink ? (tLink.getAttribute('href') || '').split('?')[0] : '';
        if (art.getAttribute('data-cf-seen') === '1') {
          if (!tPk || art.getAttribute('data-cf-href') === tPk) continue;
        }
        var tAuth = art.querySelector('[data-testid="User-Name"]');
        var tText = art.querySelector('[data-testid="tweetText"]');
        applyCachedCard(
          art,
          'X',
          tPk,
          tAuth ? (tAuth.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 60) : 'X 用户',
          tText ? (tText.innerText || '').trim().slice(0, 160) : '',
          ''
        );
      }
    } else if (isRedditHost()) {
      var rNodes = document.querySelectorAll('shreddit-post, shreddit-ad-post, article[data-testid="post-container"]');
      for (var r = 0; r < rNodes.length; r++) {
        var rp = rNodes[r];
        var rTag = (rp.tagName || '').toUpperCase();
        var rHost = ((rTag === 'SHREDDIT-POST' || rTag === 'SHREDDIT-AD-POST') && rp.parentElement && (rp.parentElement.tagName || '').toUpperCase() === 'ARTICLE')
          ? rp.parentElement : rp;
        var rPk = (rp.getAttribute('permalink') || '').split('?')[0];
        if (!rPk) {
          var rLink = rp.querySelector('a[href*="/comments/"]');
          rPk = rLink ? (rLink.getAttribute('href') || '').split('?')[0] : '';
        }
        applyCachedCard(rHost, 'REDDIT', rPk, rp.getAttribute('author') || '', rp.getAttribute('post-title') || '', '');
      }
    } else if (isThreadsHost()) {
      var thItems = document.querySelectorAll('[data-pressable-container="true"], article');
      for (var th = 0; th < thItems.length; th++) {
        var te = thItems[th];
        var thLink = te.querySelector('a[href*="/post/"]');
        if (!thLink) continue;
        var thPk = (thLink.getAttribute('href') || '').split('?')[0];
        applyCachedCard(te, 'THREADS', thPk, '', '', '');
      }
    } else if (isBlueskyHost()) {
      var bItems = document.querySelectorAll('[data-testid^="feedItem-by-"]');
      for (var bs = 0; bs < bItems.length; bs++) {
        var be = bItems[bs];
        var bLink = be.querySelector('a[href*="/post/"]');
        if (!bLink) continue;
        var bPk = (bLink.getAttribute('href') || '').split('?')[0];
        applyCachedCard(be, 'BLUESKY', bPk, '', '', '');
      }
    } else if (isZhihuHost()) {
      var zItems = document.querySelectorAll('.Card.TopstoryItem, .TopstoryItem, .List-item, .Pc-feedAd-container, .Feed, .AnswerCard');
      for (var z = 0; z < zItems.length; z++) {
        var ze = zItems[z];
        var zLink = ze.querySelector('a[href*="/answer/"], a[href*="/p/"], a[href*="/question/"]');
        var zPk = zLink ? (zLink.getAttribute('href') || '').split('?')[0] : '';
        if (!zPk) continue;
        applyCachedCard(ze, 'ZHIHU', zPk, '', '', '');
      }
    }
  }

  function scheduleScan(delayMs) {
    if (state.scanTimer) clearTimeout(state.scanTimer);
    state.scanTimer = setTimeout(scanAndSubmit, delayMs || 220);
  }

  function clearElementUI(el) {
    var wasRendering = state.isRendering;
    state.isRendering = true;
    try {
      var domId = el.getAttribute('data-cf-id');
      if (domId && el.parentNode && el.parentNode.querySelectorAll) {
        var external = el.parentNode.querySelectorAll('[data-cf-for="' + domId + '"]');
        for (var e = 0; e < external.length; e++) {
          external[e].remove();
        }
      }
      var existing = el.querySelectorAll(':scope > .cf-collapsed-bar, :scope > .cf-badge-bar, :scope > .cf-xhs-badge-overlay, :scope > .cf-xhs-mask-overlay, :scope > .cf-xhs-ghost-tap-shield, :scope > .cf-xhs-ghost-pill, :scope > .cf-factcheck-box');
      for (var i = 0; i < existing.length; i++) {
        existing[i].remove();
      }
      var hidden = el.querySelectorAll(':scope > .cf-hidden-content');
      for (var j = 0; j < hidden.length; j++) {
        hidden[j].classList.remove('cf-hidden-content');
      }
      var dimmed = el.querySelectorAll(':scope > .cf-xhs-dimmed');
      for (var k = 0; k < dimmed.length; k++) {
        dimmed[k].classList.remove('cf-xhs-dimmed');
      }
      var softDimmed = el.querySelectorAll(':scope > .cf-xhs-soft-dim');
      for (var s = 0; s < softDimmed.length; s++) {
        softDimmed[s].classList.remove('cf-xhs-soft-dim');
      }
      var ghosted = el.querySelectorAll(':scope > .cf-xhs-ghost-blur');
      for (var g = 0; g < ghosted.length; g++) {
        ghosted[g].classList.remove('cf-xhs-ghost-blur');
      }
      el.removeAttribute('data-cf-ghost');
      el.removeAttribute('data-cf-stealth-hidden');
      el.classList.remove('cf-hidden-content', 'cf-stealth-hidden', 'cf-xhs-card-flagged', 'cf-x-tweet-flagged', 'cf-feed-flagged');
      el.style.boxShadow = '';
      el.style.borderLeft = '';
      el.style.backgroundColor = '';
    } finally {
      if (!wasRendering) {
        if (state.observer) state.observer.takeRecords();
        state.isRendering = false;
      }
    }
  }

  function renderElement(domId) {
    if (state.isRendering) return;
    state.isRendering = true;
    try {
      renderElementInner(domId);
    } finally {
      if (state.observer) state.observer.takeRecords();
      state.isRendering = false;
    }
  }

  function renderElementInner(domId) {
    var el = document.querySelector('[data-cf-id="' + domId + '"]');
    if (!el) return;
    clearElementUI(el);

    if (!state.enabled || state.mode === 'OFF' || state.whitelistedById[domId]) return;
    var verdict = state.verdictsById[domId];
    if (!verdict || !verdict.shouldFlag) return;

    var pct = Math.round((verdict.confidence || 0) * 100);
    var isMisinfo = verdict.category === 'SUSPECTED_MISINFO';
    var isStealth = state.mode === 'STEALTH';
    var isXhsMasonryCard = isXhsHost() && el.getAttribute('data-cf-kind') === 'xhs-card';
    var usesShadowHost = !!el.shadowRoot && !isXhsMasonryCard;

    // Style 1: Zero-distraction STEALTH mode
    var isXhsDetail = el.getAttribute('data-cf-kind') === 'xhs-detail';
    var hasFactCheck = !!state.factChecksById[domId];
    if (isStealth && isXhsMasonryCard && !state.expandedById[domId] && !hasFactCheck) {
      if (getComputedStyle(el).position === 'static') {
        el.style.position = 'relative';
      }
      el.setAttribute('data-cf-ghost', '1');
      if (!state.ghostMenuById[domId]) {
        var shield = document.createElement('div');
        shield.className = 'cf-xhs-ghost-tap-shield';

        var label = document.createElement('span');
        label.className = 'cf-xhs-ghost-label';
        label.textContent = isMisinfo
          ? (state.isZh ? '疑似不实' : 'Suspected Misinfo')
          : ((state.isZh ? '已过滤 · ' : 'Filtered · ') + (verdict.shortLabel || verdict.categoryLabel || ''));
        shield.appendChild(label);

        var reasonText = (verdict.reason || '').trim();
        if (reasonText) {
          var reasonEl = document.createElement('span');
          reasonEl.className = 'cf-xhs-ghost-reason';
          reasonEl.textContent = reasonText;
          shield.appendChild(reasonEl);
        }

        var hintEl = document.createElement('span');
        hintEl.className = 'cf-xhs-ghost-hint';
        hintEl.textContent = isMisinfo
          ? (state.isZh ? '轻触核查' : 'Tap to verify')
          : (state.isZh ? '轻触查看' : 'Tap to view');
        shield.appendChild(hintEl);

        shield.addEventListener('click', function(ev) {
          ev.stopPropagation();
          ev.preventDefault();
          state.ghostMenuById[domId] = true;
          renderElement(domId);
        });
        el.insertBefore(shield, el.firstChild);
      } else {
        var pill = document.createElement('div');
        pill.className = 'cf-xhs-ghost-pill';

        if (verdict.allowFactCheck) {
          var gFcBtn = document.createElement('button');
          gFcBtn.className = 'cf-btn cf-btn-primary';
          gFcBtn.type = 'button';
          gFcBtn.textContent = state.isZh ? '🔍 核查' : '🔍 Verify';
          gFcBtn.addEventListener('click', function(ev) {
            ev.stopPropagation();
            ev.preventDefault();
            state.expandedById[domId] = true;
            state.ghostMenuById[domId] = false;
            var post = state.postsById[domId];
            if (post && window.ClearFeedBridge && window.ClearFeedBridge.requestFactCheck) {
              window.ClearFeedBridge.requestFactCheck(domId, JSON.stringify(post));
            }
          });
          pill.appendChild(gFcBtn);
        }

        var expBtn = document.createElement('button');
        expBtn.className = 'cf-btn';
        expBtn.type = 'button';
        expBtn.textContent = state.isZh ? '展开' : 'Expand';
        expBtn.addEventListener('click', function(ev) {
          ev.stopPropagation();
          ev.preventDefault();
          state.expandedById[domId] = true;
          state.ghostMenuById[domId] = false;
          renderElement(domId);
        });
        pill.appendChild(expBtn);

        var okBtn = document.createElement('button');
        okBtn.className = 'cf-btn';
        okBtn.type = 'button';
        okBtn.textContent = state.isZh ? '不是广告' : 'Not an Ad';
        okBtn.addEventListener('click', function(ev) {
          ev.stopPropagation();
          ev.preventDefault();
          state.whitelistedById[domId] = true;
          state.ghostMenuById[domId] = false;
          var wp = state.postsById[domId];
          if (wp) {
            var wk = wp.cacheKey || makePostCacheKey(wp.platform, wp.postKey, wp.author, wp.content);
            state.whitelistedKeys[wk] = true;
            delete state.verdictsByKey[wk];
          }
          renderElement(domId);
          if (window.ClearFeedBridge && window.ClearFeedBridge.whitelistPost) {
            window.ClearFeedBridge.whitelistPost(verdict.postIdHash);
          }
        });
        pill.appendChild(okBtn);

        var hideBtn = document.createElement('button');
        hideBtn.className = 'cf-btn';
        hideBtn.type = 'button';
        hideBtn.textContent = state.isZh ? '收起' : 'Hide';
        hideBtn.addEventListener('click', function(ev) {
          ev.stopPropagation();
          ev.preventDefault();
          state.ghostMenuById[domId] = false;
          renderElement(domId);
        });
        pill.appendChild(hideBtn);

        el.insertBefore(pill, el.firstChild);
      }
      return;
    }

    if (isStealth && !isMisinfo && !state.expandedById[domId] && !isXhsDetail) {
      el.setAttribute('data-cf-stealth-hidden', '1');
      el.classList.add('cf-stealth-hidden');
      return;
    }

    var isCollapsed = (state.mode === 'MASK') && !state.expandedById[domId];

    if (isXhsMasonryCard) {
      if (getComputedStyle(el).position === 'static') {
        el.style.position = 'relative';
      }
      if ((state.mode === 'BADGE' || isMisinfo) && !(isStealth && !isMisinfo)) {
        el.classList.add('cf-xhs-card-flagged');
        el.style.boxShadow = '0 0 0 2.5px ' + verdict.accentColor;
      }

      var xhsChildren = el.children;
      if (isCollapsed) {
        for (var d = 0; d < xhsChildren.length; d++) {
          xhsChildren[d].classList.add('cf-xhs-dimmed');
        }
      } else {
        for (var sd = 0; sd < xhsChildren.length; sd++) {
          xhsChildren[sd].classList.add('cf-xhs-soft-dim');
        }
      }
    } else if (usesShadowHost) {
      if (isCollapsed) {
        el.classList.add('cf-hidden-content');
      } else if (!(isStealth && !isMisinfo)) {
        el.classList.add('cf-feed-flagged');
        el.style.borderLeft = '3px solid ' + verdict.accentColor;
      }
    } else if (isCollapsed) {
      var children = el.children;
      for (var i = 0; i < children.length; i++) {
        children[i].classList.add('cf-hidden-content');
      }
    } else if (isStealth && !isMisinfo) {
      // Quiet muted bar on detail view without bright orange highlight
    } else if (isXHost()) {
      el.classList.add('cf-x-tweet-flagged');
      el.style.borderLeft = '3px solid ' + verdict.accentColor;
    } else if (!isXhsMasonryCard) {
      el.classList.add('cf-feed-flagged');
      el.style.borderLeft = '3px solid ' + verdict.accentColor;
    }

    var bar = document.createElement('div');
    if (isXhsMasonryCard) {
      bar.className = isCollapsed ? 'cf-xhs-mask-overlay' : 'cf-xhs-badge-overlay';
    } else {
      bar.className = (isCollapsed || (isStealth && !isMisinfo)) ? 'cf-collapsed-bar' : 'cf-badge-bar';
    }
    if (!isCollapsed && !(isStealth && !isMisinfo)) {
      bar.style.borderColor = verdict.accentColor;
    }

    var info = document.createElement('div');
    info.className = 'cf-info';

    if (!isCollapsed) {
      var dot = document.createElement('span');
      dot.className = 'cf-dot';
      dot.style.backgroundColor = verdict.accentColor;
      info.appendChild(dot);
    }

    var textSpan = document.createElement('span');
    if (isCollapsed && !isXhsMasonryCard) {
      textSpan.textContent = (state.isZh ? '已隐藏 1 条' : 'Hidden ') + verdict.categoryLabel;
    } else {
      var collapsedPrefix = state.isZh ? '已折叠' : 'Collapsed ';
      var prefix = isCollapsed ? (collapsedPrefix + verdict.categoryLabel) : (verdict.badgeEmoji + ' ' + verdict.shortLabel);
      textSpan.textContent = prefix + ' ' + pct + '% · ' + (verdict.reason || '');
    }
    info.appendChild(textSpan);
    bar.appendChild(info);

    var actions = document.createElement('div');
    actions.className = 'cf-actions';

    if (verdict.allowFactCheck) {
      var fcBtn = document.createElement('button');
      fcBtn.className = 'cf-btn cf-btn-primary';
      fcBtn.type = 'button';
      fcBtn.textContent = state.isZh ? '🔍 核查' : '🔍 Verify';
      fcBtn.addEventListener('click', function(ev) {
        ev.stopPropagation();
        ev.preventDefault();
        var post = state.postsById[domId];
        if (post && window.ClearFeedBridge && window.ClearFeedBridge.requestFactCheck) {
          window.ClearFeedBridge.requestFactCheck(domId, JSON.stringify(post));
        }
      });
      actions.appendChild(fcBtn);
    }

    if (state.mode === 'MASK' || (isStealth && !isMisinfo && state.expandedById[domId])) {
      var toggleBtn = document.createElement('button');
      toggleBtn.className = 'cf-btn';
      toggleBtn.type = 'button';
      toggleBtn.textContent = isCollapsed
        ? (state.isZh ? '展开' : 'Expand')
        : (isStealth ? (state.isZh ? '重新隐藏' : 'Re-hide') : (state.isZh ? '折叠' : 'Collapse'));
      toggleBtn.addEventListener('click', function(ev) {
        ev.stopPropagation();
        ev.preventDefault();
        state.expandedById[domId] = !state.expandedById[domId];
        renderElement(domId);
      });
      actions.appendChild(toggleBtn);
    }

    var whitelistBtn = document.createElement('button');
    whitelistBtn.className = 'cf-btn';
    whitelistBtn.type = 'button';
    whitelistBtn.textContent = state.isZh ? '不是广告' : 'Not an Ad';
    whitelistBtn.addEventListener('click', function(ev) {
      ev.stopPropagation();
      ev.preventDefault();
      state.whitelistedById[domId] = true;
      var wp2 = state.postsById[domId];
      if (wp2) {
        var wk2 = wp2.cacheKey || makePostCacheKey(wp2.platform, wp2.postKey, wp2.author, wp2.content);
        state.whitelistedKeys[wk2] = true;
        delete state.verdictsByKey[wk2];
      }
      renderElement(domId);
      if (window.ClearFeedBridge && window.ClearFeedBridge.whitelistPost) {
        window.ClearFeedBridge.whitelistPost(verdict.postIdHash);
      }
    });
    actions.appendChild(whitelistBtn);

    bar.appendChild(actions);
    if (usesShadowHost && el.parentNode) {
      bar.setAttribute('data-cf-for', domId);
      el.parentNode.insertBefore(bar, el);
    } else {
      el.insertBefore(bar, el.firstChild);
    }

    var fc = state.factChecksById[domId];
    if (fc) {
      var box = document.createElement('div');
      box.className = 'cf-factcheck-box';
      box.style.borderColor = fc.accentColor;

      var title = document.createElement('div');
      title.style.fontWeight = '600';
      title.style.color = fc.accentColor;
      var fcPrefix = state.isZh ? ' AI 事实核查：' : ' AI Fact-Check: ';
      title.textContent = fc.badgeEmoji + fcPrefix + fc.statusLabel;
      box.appendChild(title);

      var summary = document.createElement('div');
      summary.style.marginTop = '4px';
      summary.textContent = fc.summary || '';
      box.appendChild(summary);

      if (fc.sources && fc.sources.length > 0) {
        var src = document.createElement('div');
        src.className = 'cf-fc-sources';
        var srcPrefix = state.isZh ? '参考信源：' : 'Sources: ';
        src.textContent = srcPrefix + fc.sources.join(' · ');
        box.appendChild(src);
      }

      if (usesShadowHost && el.parentNode) {
        box.setAttribute('data-cf-for', domId);
        if (bar.nextSibling) {
          el.parentNode.insertBefore(box, bar.nextSibling);
        } else {
          el.parentNode.appendChild(box);
        }
      } else if (bar.nextSibling) {
        el.insertBefore(box, bar.nextSibling);
      } else {
        el.appendChild(box);
      }
    }
  }

  window.__clearFeedApplyVerdicts = function(verdictsArray) {
    if (!Array.isArray(verdictsArray)) return;
    for (var i = 0; i < verdictsArray.length; i++) {
      var v = verdictsArray[i];
      if (!v || !v.domId) continue;
      var p = state.postsById[v.domId];
      if (p) {
        var ck = p.cacheKey || makePostCacheKey(p.platform, p.postKey, p.author, p.content);
        p.cacheKey = ck;
        rememberVerdictByKey(ck, v);
      }
      state.verdictsById[v.domId] = v;
      renderElement(v.domId);
    }
  };

  window.__clearFeedApplyFactCheck = function(payload) {
    if (!payload || !payload.domId) return;
    state.factChecksById[payload.domId] = payload;
    renderElement(payload.domId);
  };

  window.__clearFeedSetConfig = function(mode, enabled, isZh) {
    state.mode = mode;
    state.enabled = !!enabled;
    state.ghostMenuById = {};
    if (typeof isZh === 'boolean') {
      state.isZh = isZh;
    }
    var ids = Object.keys(state.verdictsById);
    for (var i = 0; i < ids.length; i++) {
      renderElement(ids[i]);
    }
    if (state.enabled && state.mode !== 'OFF') {
      scheduleScan(150);
    }
  };

  window.__clearFeedScanNow = function() {
    scheduleScan(180);
  };

  injectStyles();

  function onScrollFast() {
    if (!state.rafPending) {
      state.rafPending = true;
      requestAnimationFrame(function() {
        state.rafPending = false;
        applyCachedVerdictsFast();
      });
    }
    scheduleScan(220);
  }

  state.observer = new MutationObserver(function(mutations) {
    if (state.isRendering) return;
    var hasExternalChange = false;
    for (var m = 0; m < mutations.length; m++) {
      var mut = mutations[m];
      var added = mut.addedNodes;
      for (var a = 0; a < added.length; a++) {
        if (!isClearFeedNode(added[a])) {
          hasExternalChange = true;
          break;
        }
      }
      if (hasExternalChange) break;
      var removed = mut.removedNodes;
      for (var d = 0; d < removed.length; d++) {
        if (!isClearFeedNode(removed[d])) {
          hasExternalChange = true;
          break;
        }
      }
      if (hasExternalChange) break;
    }
    if (!hasExternalChange) return;
    applyCachedVerdictsFast();
    scheduleScan(220);
  });
  state.observer.observe(document.documentElement || document.body, {
    childList: true,
    subtree: true
  });

  window.addEventListener('scroll', onScrollFast, { passive: true });

  document.addEventListener('scroll', onScrollFast, { passive: true, capture: true });

  setTimeout(function() {
    if (!document.hidden) scheduleScan(200);
  }, 1600);

  scheduleScan(500);
})();
        """.trimIndent()
    }
}
