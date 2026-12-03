const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const script = fs.readFileSync(path.join(__dirname, '../../main/js/bridge.js'), 'utf8');

function page(fetch, config = {}, styles = new Map()) {
  const location = new URL('https://page.example/');
  const window = {fetch, dispatchEvent() {}};
  const memory = new Map();
  const context = {window, location, config, innerWidth:420, innerHeight:800, CustomEvent:class {}, URL, URLSearchParams, Headers, TextEncoder, TextDecoder, Blob, btoa,
    document: {documentElement: {classList: {add() {}}, style: {setProperty: (key,value) => styles.set(key,value)}}},
    localStorage: {getItem: k => memory.get(k) ?? null, setItem: (k,v) => memory.set(k,v), removeItem: k => memory.delete(k)}};
  vm.runInNewContext(`(${script})({prefix:'/.koreplay/session/', title:'网页', domains:['media.example'], ...config})`, context);
  return window;
}

const unpack = opts => JSON.parse(Buffer.from(opts.headers['X-Webpages-Call'], 'base64').toString('utf8'));

test('registered origins use the native request and preserve JSON, status and binary bytes', async () => {
  const calls = [];
  const win = page(async (url, opts) => {
    calls.push([url, unpack(opts)]);
    return new Response(calls.length === 1 ? '{"name":"网页"}' : new Uint8Array([0, 255, 7]),
      {status:201, headers:{'X-Media-Type':'application/json;charset=utf-8','X-Final-Url':'https://media.example/final'}});
  });
  const result = await win.fm.req('https://api.media.example/search', {method:'post', headers:{Referer:'https://page.example/'}, body:'词', responseType:'json'});
  assert.equal(result.body.name,'网页'); assert.equal(result.url,'https://media.example/final'); assert.equal(result.status,201);
  assert.equal(calls[0][0],'https://page.example/.koreplay/session/req'); assert.equal(calls[0][1].method,'POST');
  assert.equal(calls[0][1].body,'词'); assert.equal(calls[0][1].headers.referer,'https://page.example/');
  const image = await win.fm.req('https://media.example/image', {responseType:'arraybuffer'});
  assert.deepEqual(Array.from(new Uint8Array(image.body)), [0,255,7]);
});

test('ordinary HTTP requests use browser fetch and HTTPS media carries explicit headers', async () => {
  let observed;
  const win = page(async (url, opts) => { observed=[url,opts]; return new Response('ok'); });
  await win.fm.req('http://media.example.other/path'); assert.equal(observed[0], 'http://media.example.other/path');
  assert.equal(observed[1].credentials,'omit'); assert.equal(observed[1].headers['X-Webpages-Call'],undefined);
  const opts={headers:{Referer:'https://media.example/'}};
  const wrapped=new URL(win.fm.res('https://cdn.media.example/song',opts));
  assert.equal(wrapped.pathname,'/.koreplay/session/webResource'); assert.equal(wrapped.searchParams.get('url'),'https://cdn.media.example/song');
  assert.equal(win.fm.res('https://cdn.other/song'),'https://cdn.other/song');
});

test('the selected episode uses the page resolver even when it already has a URL', async () => {
  const calls=[];
  const win=page(async (url,opts) => {calls.push(unpack(opts));return new Response('true');});
  win.__fmWebHomeInlineResolver = async ep => { assert.equal(ep.name,'第二集');return {url:'https://media.example/resolved'}; };
  await win.fm.vodInline({mark:'第二集', episodes:[{name:'第一集',url:'https://media.example/1'},{name:'第二集',url:'https://media.example/2'}]});
  assert.deepEqual(calls,[{url:'https://media.example/resolved',title:'第二集',headers:{},op:'direct'}]);
  await win.fm.cache.set('key','value','recent'); assert.equal(await win.fm.cache.get('key','recent'),'value');
  assert.equal(await win.fm.cache.get('key','other'),null);
});


test('direct media unwraps the WebView resource URL and passes the original headers to the player', async () => {
  const win = page(async (url, opts) => { calls.push(unpack(opts)); return new Response('true'); });
  const calls = [], signed = 'https://cdn.example/v.mp4?token=a+b%2Fc$d';
  const href = win.fm.res(signed,{headers:{Referer:'https://page.example/video'}});
  await win.fm.play(href, '片段', {headers:{'User-Agent':'test-agent'}});
  assert.deepEqual(calls,[{url:signed, headers:{Referer:'https://page.example/video','User-Agent':'test-agent'}, title:'片段',op:'direct'}]);
});

test('cloud shares use the configured push route and preserve signed parameters', async () => {
  const calls = [], share = 'https://pan.quark.cn/s/example?pwd=a+b%2Fc';
  const win = page(async (url,opts) => {calls.push(unpack(opts));return new Response('true');});
  await win.fm.pan.play({type:'quark', url:share, title:'分享'});
  await win.fm.play('push://' + encodeURIComponent(share));
  await win.fm.play(share);
  assert.deepEqual(calls.map(c => [c.op,c.url]), Array(3).fill(['push',share]));
  await win.fm.pan.play({type:'http',url:'https://cdn.example/v.m3u8'});
  assert.equal(calls[3].op,'push');
});

test('page-level async Back consumes the key before host navigation', async () => {
  const calls = []; const win = page(async (url,opts) => {calls.push(unpack(opts));return new Response('true');});
  win.fm.ui.onBack(async () => true); await win.__webpagesBack(4);
  assert.deepEqual(calls,[{id:4,handled:true,op:'backResult'}]);
});


test('unresolved episodes are submitted as page links; resolved opaque streams stay direct', async () => {
  const calls = []; const win = page(async (url,opts) => {calls.push(unpack(opts));return new Response('true');});
  const episode = {name:'A',url:'https://page.example/watch/1',pageUrl:'https://page.example/watch/1',resolve:true};
  win.__fmWebHomeInlineResolver = async () => { throw Error('upstream timeout'); };
  await win.fm.vodInline({episodes:[episode]});
  win.__fmWebHomeInlineResolver = async () => ({url:'https://cdn.example/signed-stream',headers:{Referer:'https://page.example/'}});
  await win.fm.vodInline({episodes:[episode]});
  await win.fm.pan.play({type:'http',url:'https://unknown.example/share?id=a+b%2Fc'});
  assert.deepEqual(calls.map(c => [c.op,c.url]),[['push',episode.pageUrl],['direct','https://cdn.example/signed-stream'],['push','https://unknown.example/share?id=a+b%2Fc']]);
});


test('floating navigation clearance tracks the host and disappears in fullscreen', async () => {
  const styles = new Map(), win = page(async () => new Response('true'), {safeBottom:74}, styles);
  for (const [full, inset, expected] of [[false,74,74],[false,92,92],[true,92,0],[false,92,92]]) {
    win.__webpagesChrome(full, inset);
    assert.equal((await win.fm.ui.getViewport()).safeBottom, expected);
    assert.equal(styles.get('--fm-safe-bottom'), `${expected}px`);
  }
});
