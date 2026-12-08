// verify_claims.js — 机械核验 doc 里的关键论断（字面量 + 行号），不依赖人工判断
// 用法： node verify_claims.js
const fs = require('fs');

const KS = 'C:/kuaishoutv/src/kuaishou-tv/app/src/main/java/com/kstv/player';
const LAN = 'C:/Users/yexingyu/Documents/deepseek-harness/default-workspace/lantern-src';

function lines(p) {
  return fs.readFileSync(p, 'utf8').split(/\r?\n/);
}
function find(p, needle, label) {
  const ls = lines(p);
  const hit = [];
  ls.forEach((l, i) => { if (l.includes(needle)) hit.push(i + 1); });
  console.log(
    `${hit.length ? 'OK  ' : 'MISS'} ${label.padEnd(46)} ${p.split('/').pop()}:${hit.join(',') || '-'}  «${needle}»`
  );
  return hit;
}

console.log('== 快手TV ==');
find(`${KS}/data/KsClient.kt`, 'https://m.kuaishou.com/', 'did 引导域名');
find(`${KS}/data/KsClient.kt`, 'https://www.kuaishou.com/graphql', 'graphql 端点');
find(`${KS}/data/KsClient.kt`, 'result", 1) == 2', '风控判定 result==2');
find(`${KS}/data/KsClient.kt`, 'RiskControlException', '风险控制异常');
find(`${KS}/data/KsApi.kt`, 'TTL_MS = 8 * 60 * 1000L', '缓存 TTL 8 分钟');
find(`${KS}/data/KsApi.kt`, 'invalidateCookie()', '失败换 cookie');
find(`${KS}/data/KsApi.kt`, 'v.m.chenzhongtech.com/fw/photo/', 'SSR 详情域名');
find(`${KS}/data/KsParser.kt`, 'window.INIT_STATE', 'INIT_STATE 标记');
find(`${KS}/data/KsParser.kt`, 'mainMvUrls', 'mainMvUrls 取直链');
find(`${KS}/data/KsParser.kt`, 'deepFindPhoto', '递归深搜');
find(`${KS}/FeedWebActivity.kt`, 'Chrome/124.0.0.0', 'PC UA');
find(`${KS}/FeedWebActivity.kt`, 'mediaPlaybackRequiresUserGesture = false', '免手势播放');
find(`${KS}/FeedWebActivity.kt`, '"KsBridge"', '注入桥名');
find(`${KS}/FeedWebActivity.kt`, 'inject(2500)', '注入时机 2500ms');
find(`${KS}/FeedWebActivity.kt`, 'inject(6000)', '注入时机 6000ms');
find(`${KS}/InjectedJs.kt`, '__NS_hxfalcon', '签名由网页计算（注释）');
find(`${KS}/InjectedJs.kt`, 'kww', 'kww（注释）');

console.log('\n== 灯塔TV ==');
find(`${LAN}/network/SignedParams.kt`, '&a_bogus=', 'a_bogus 拼进 URL');
find(`${LAN}/network/AbogusSigner.kt`, 'aid: Int = 6383', '签名 aid=6383');
find(`${LAN}/network/DouyinWebTransport.kt`, '599090', 'webpack module 599090');
find(`${LAN}/network/DouyinWebTransport.kt`, 'webpackChunkdouyin_web', 'webpackChunkdouyin_web');
find(`${LAN}/MediaProxy.kt`, 'bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)', '绑 127.0.0.1 随机端口');
find(`${LAN}/MediaProxy.kt`, 'PREFETCH_PREFIX_BYTES = 2 * 1024 * 1024', '预取 2MB');
find(`${LAN}/MediaRouteSelector.kt`, 'ROUTE_PROBE_TIMEOUT_MS = 850L', '探测超时 850ms');
find(`${LAN}/MediaRouteSelector.kt`, 'ROUTE_PREFERENCE_MS = 90_000L', 'host 粘性 90s');
find(`${LAN}/MediaRouteSelector.kt`, 'range = "bytes=0-1"', 'Range 探测');
find(`${LAN}/data/DeviceIdentityStore.kt`, 'randomDigits(19)', 'webid 19 位');
find(`${LAN}/data/DeviceIdentityStore.kt`, 'randomHex(80)', 'uifid 80 字节→160hex');
find(`${LAN}/data/DeviceIdentityStore.kt`, 'randomAlphaNumeric(120)', 'msToken 120');
find(`${LAN}/data/SessionCookie.kt`, '"sessionid"', '登录 cookie sessionid');
find(`${LAN}/data/SessionCookie.kt`, '"sid_guard"', '登录 cookie sid_guard');

console.log('\n== 样本 ==');
const rd = (p) => JSON.parse(fs.readFileSync(p, 'utf8').replace(/^\uFEFF/, ''));
const g = rd('C:/kuaishoutv/samples/graphql-visionHotRank-响应.json');
const items = g.data.visionHotRank.items;
console.log(`OK   visionHotRank result=${g.data.visionHotRank.result} topics=${items.length} photoIds=${items.reduce((a, b) => a + b.photoIds.length, 0)}`);
const vd = rd('C:/kuaishoutv/samples/graphql-visionVideoDetail-响应.json');
console.log(`OK   visionVideoDetail result=${vd.result}（风控命中回执）`);
const ssr = rd('C:/kuaishoutv/samples/ssr-INIT_STATE-响应.json');
const flat = JSON.stringify(ssr);
const k0 = Object.keys(ssr)[0];
console.log(`OK   INIT_STATE 首 key=${k0.slice(0, 24)}  逐字符-1=${k0.replace(/./g, (c) => String.fromCharCode(c.charCodeAt(0) - 1)).slice(0, 24)}`);
console.log(`OK   含 mainMvUrls=${flat.includes('mainMvUrls')} manifest=${flat.includes('manifest')} clientCacheKey=${flat.includes('clientCacheKey')}`);