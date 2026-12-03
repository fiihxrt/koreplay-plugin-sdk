function installWebpages(config) {
  'use strict';
  const fetchPage = window.fetch.bind(window);
  const prefix = new URL(config.prefix, location.origin).href;
  const asURL = value => new URL(String(value), location.href);
  const nativeURL = u => !u.username && !u.password && (u.origin === location.origin || (u.protocol === 'https:' && !u.port));
  function encode(value) {
    const bytes = new TextEncoder().encode(JSON.stringify(value));
    if (bytes.length > 70000) throw Error('网页请求参数过长');
    let text = ''; for (const b of bytes) text += String.fromCharCode(b);
    return btoa(text);
  }
  function call(op, data) {
    return fetchPage(prefix + op, {headers: {'X-Webpages-Call': encode(data)}, cache: 'no-store', credentials: 'omit'});
  }
  async function action(op, data = {}) {
    const r = await call('action', Object.assign({}, data, {op}));
    if (!r.ok) throw Error(await r.text());
    return true;
  }
  async function req(input, opts = {}) {
    if (typeof input === 'object' && !(input instanceof URL)) { opts = input; input = opts.url; }
    const u = asURL(input), method = String(opts.method || 'GET').toUpperCase();
    const headers = Object.fromEntries(new Headers(opts.headers || {}));
    let body = opts.body == null ? opts.data : opts.body;
    if (body != null && typeof body !== 'string') body = body instanceof URLSearchParams ? body.toString() : JSON.stringify(body);
    const bridged = nativeURL(u);
    const r = bridged ? await call('req', {url: u.href, method, headers, body: body || ''})
        : await fetchPage(u.href, {method, headers, body: /^(GET|HEAD)$/.test(method) ? undefined : body, credentials:'omit'});
    const type = r.headers.get('X-Media-Type') || r.headers.get('content-type') || '';
    const typeName = String(opts.responseType || 'text').toLowerCase();
    let value;
    if (typeName === 'arraybuffer') value = await r.arrayBuffer();
    else if (typeName === 'blob') value = new Blob([await r.arrayBuffer()], {type});
    else {
      const raw = await r.arrayBuffer();
      const charset = opts.charset || (/charset=["']?([^;\s"']+)/i.exec(type) || [])[1] || 'utf-8';
      let decoder; try { decoder = new TextDecoder(charset); } catch (_) { decoder = new TextDecoder(); }
      value = decoder.decode(raw);
      if (typeName === 'json') { try { value = JSON.parse(value); } catch (e) { if (r.ok) throw e; } }
    }
    const finalUrl = r.headers.get('X-Final-Url') || (bridged ? u.href : r.url);
    return {ok:r.ok, status:r.status, headers:Object.assign(Object.fromEntries(r.headers), {'content-type':type}), url:finalUrl, finalUrl, body:value, data:value};
  }
  function res(input, opts = {}) {
    if (!input || /^(blob:|data:)/i.test(input)) return input;
    const url = asURL(input);
    if (url.protocol === 'http:' && url.origin !== location.origin) url.protocol = 'https:';
    if (!nativeURL(url) || url.href.startsWith(prefix) || !Object.keys(opts.headers || {}).length) return url.href;
    const resource = new URL(prefix + 'webResource');
    resource.searchParams.set('url', url.href); resource.searchParams.set('headers', JSON.stringify(opts.headers));
    return resource.href;
  }
  const key = (k, ns = '') => 'webpages:' + JSON.stringify([ns, k]);
  const cache = {
    async get(k, ns) { const value = localStorage.getItem(key(k, ns)); return value == null ? null : JSON.parse(value); },
    async set(k, v, ns) { localStorage.setItem(key(k, ns), JSON.stringify(v)); return true; },
    async del(k, ns) { localStorage.removeItem(key(k, ns)); return true; }
  };
  let onBack, chromeMode = 'normal';
  // A share carries an opaque ID for the configured push source. A resolved media URL
  // goes straight to the host's direct playback route, with its original request headers.
  function unpackMedia(raw, headers) {
    const u = asURL(raw);
    if (u.href.startsWith(prefix + 'webResource?')) {
      const original = u.searchParams.get('url');
      if (!original) throw Error('媒体地址为空');
      return {url:original, headers:Object.assign({}, JSON.parse(u.searchParams.get('headers') || '{}'), headers)};
    }
    return {url:u.href, headers};
  }
  function shareHost(host) {
    return /^(?:pan\.(?:baidu|quark|xunlei)\.(?:com|cn)|cloud\.189\.cn|drive\.uc\.cn)$/.test(host) ||
      /(^|\.)(?:alipan\.com|aliyundrive\.com|115\.com|115cdn\.com|123pan\.com|123684\.com|139\.com)$/.test(host);
  }
  function unwrapPush(raw) {
    const value = raw.slice(7).trim();
    return /^(?:https?|magnet|ed2k)%3a/i.test(value) ? decodeURIComponent(value) : value;
  }
  function pushLink(raw, title) {
    let url = String(raw || '').trim();
    if (/^push:\/\//i.test(url)) url = unwrapPush(url);
    if (!url) throw Error('缺少推送地址');
    return action('push', {url, title:title || '', headers:{}});
  }
  function panPlay(payload) {
    if (typeof payload === 'string') return pushLink(payload);
    const p = payload || {};
    return pushLink(p.url || p.normalizedUrl || p.normalized_url || p.playUrl, p.title || p.name);
  }
  function routeMedia(raw, title, opts = {}, resolved = false) {
    if (!raw) throw Error('缺少播放地址');
    if (/^(?:push:\/\/|magnet:|ed2k:)/i.test(raw)) return pushLink(raw, title);
    const wrapped = String(raw).startsWith(prefix + 'webResource?');
    const media = unpackMedia(raw, opts.headers || {}), url = asURL(media.url);
    const webPage = /(^|\.)(?:bilibili\.com|b23\.tv)$/.test(url.hostname);
    const stream = /\.(?:m3u8?|mp[34d]|m4[av]|fl[av]|mkv|ts|webm|aac|ogg|wav|mov)(?:$|[/?#])/i.test(url.pathname) ||
      /^(?:hls|dash|flv|mp4|video|audio|direct)$/i.test(opts.format || opts.type || '');
    if (shareHost(url.hostname) || (!wrapped && !resolved && (webPage || !stream))) return pushLink(media.url, title);
    return action('direct', {url:media.url, title:title || '', headers:media.headers});
  }
  function play(input, title, opts = {}) {
    if (typeof title === 'object' && title) opts = title;
    if (typeof input === 'object' && input) opts = input;
    const raw = typeof input === 'string' ? input : opts.url || opts.playUrl || opts.pageUrl;
    return routeMedia(raw, typeof title === 'string' ? title : opts.title || opts.name || opts.vod_name, opts);
  }
  async function vodInline(p = {}) {
    const eps = p.episodes || [], ep = eps.find(e => e.name === p.mark) || eps[0];
    if (!ep) throw Error('没有可播放的选集');
    const title = p.vod_name || ep.name || '', fallback = ep.pageUrl || ep.url || ep.playUrl;
    if (typeof window.__fmWebHomeInlineResolver === 'function') {
      try {
        const result = await window.__fmWebHomeInlineResolver(ep);
        if (result && (result.url || result.playUrl)) {
          return await routeMedia(result.url || result.playUrl, title, {...result, headers:result.headers || ep.headers || p.headers || {}}, true);
        }
      } catch (error) { if (!fallback) throw error; }
      return pushLink(fallback, title);
    }
    if (ep.resolve || (!ep.url && !ep.playUrl)) return pushLink(fallback, title);
    return routeMedia(ep.url || ep.playUrl, title, {...ep, headers:ep.headers || p.headers || {}}, false);
  }
  let safeBottom = config.safeBottom || 0;
  const setSafeBottom = () => document.documentElement.style?.setProperty('--fm-safe-bottom', `${safeBottom}px`);
  setSafeBottom();
  const viewport = () => ({width:innerWidth, height:innerHeight, safeTop:0, safeBottom, safeLeft:0, safeRight:0, chromeMode});
  async function setChrome(o = {}) {
    await action('chrome', {hidden:['edge','immersive','fullscreen'].includes(o.mode), userGesture:!!navigator.userActivation?.isActive});
    return viewport();
  }
  const check = async items => ({results:(Array.isArray(items) ? items : []).map(i => ({...i, normalized_url:i.url, state:'idle'}))});
  const fm = {version:'1.0.0', platform:'Android', mode:'app', isNative:true, req, request:req, fetch:req, http:req, res, proxy:res,
    cache, getValue:async(k,d) => (await cache.get(k)) ?? d, setValue:cache.set, deleteValue:cache.del,
    play, playUrl:play, playVod:play, vodInline, pan:{check, play:panPlay}, check,
    site:async() => ({key:location.hostname, name:config.title}), config:async() => ({}), history:async() => [],
    search:keyword => action('search', {keyword}), vod:(key,id,title,pic) => action('vod', {key,id,title,pic}),
    back:() => action('back'), toast:text => action('toast',{text:String(text)}),
    ui:{getViewport:async() => viewport(), setChrome, restoreChrome:() => setChrome(), onBack:handler => { onBack = handler; }, setToolbar:setChrome},
    log:(...args) => console.log(...args), reload:() => location.reload()};
  window.__webpagesBack = async id => {
    const handler = onBack || window.__onBackPressed;
    let handled = false;
    try { if (typeof handler === 'function') handled = (await handler()) === true; }
    finally { await action('backResult', {id, handled}); }
  };
  window.__webpagesChrome = (full, inset = 0) => {
    const next = full ? 'immersive' : 'normal';
    const bottom = full ? 0 : inset;
    if (chromeMode === next && bottom === safeBottom) return;
    safeBottom = bottom;
    setSafeBottom();
    chromeMode = next;
    window.dispatchEvent(new CustomEvent('fmviewport', {detail:viewport()}));
  };
  window.fongmiClient = {mode:'mobile', isLeanback:false, platform:'Android', device:{type:1}};
  window.fongmiBridge = {}; window.fongmi = window.fm = fm;
  document.documentElement.classList.add('fm-native');
}
