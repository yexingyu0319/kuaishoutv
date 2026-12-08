import { createServer } from 'node:http';
import { pathToFileURL } from 'node:url';

const videoListUrl = 'https://open.kuaishou.com/openapi/photo/list';
const defaultFeedUrl = 'http://10.192.30.117:8787/catalog.json';
const maxCatalogBytes = 2 * 1024 * 1024;
const pageSize = 50;
const maxPages = 4;
const cacheMs = 120_000;
const failureRetryMs = 30_000;

function httpsUrl(value) {
    if (typeof value !== 'string') return undefined;
    try {
        const url = new URL(value);
        if (url.protocol === 'https:' && !url.username && !url.password) return url.href;
    } catch {
        return undefined;
    }
}

export async function fetchCatalog(appId, accessToken, approvedIds, request = fetch) {
    const recommended = new Map();
    const seenCursors = new Set();
    let cursor;

    for (let page = 0; page < maxPages; page++) {
        const url = new URL(videoListUrl);
        url.searchParams.set('app_id', appId);
        url.searchParams.set('access_token', accessToken);
        url.searchParams.set('count', String(pageSize));
        if (cursor) url.searchParams.set('cursor', cursor);

        const response = await request(url, {
            headers: { Accept: 'application/json' },
            redirect: 'error',
            signal: AbortSignal.timeout(2_500),
        });
        if (!response.ok) throw new Error(`Kuaishou HTTP ${response.status}`);
        const data = await response.json();
        if (data?.result !== 1 || !Array.isArray(data.video_list)) {
            throw new Error('Kuaishou rejected the video list request');
        }

        let oldest;
        for (const video of data.video_list) {
            const id = typeof video?.photo_id === 'string' ? video.photo_id.trim() : '';
            if (!id) continue;
            const created = video.create_time == null ? NaN : Number(video.create_time);
            if (Number.isFinite(created) && (!oldest || created <= oldest.created)) {
                oldest = { id, created };
            }
            const streamUrl = httpsUrl(video.play_url);
            if ((approvedIds && !approvedIds.has(id)) || !streamUrl || video.pending === true ||
                video.pending === 1 || video.pending === '1') continue;
            if (!recommended.has(id)) {
                const card = {
                    id: `kuaishou-${id}`,
                    title: typeof video.caption === 'string' ? video.caption.trim() || '快手视频' : '快手视频',
                    streamUrls: [streamUrl],
                };
                const coverUrl = httpsUrl(video.cover);
                if (coverUrl) card.coverUrl = coverUrl;
                recommended.set(id, card);
            }
        }

        if (data.video_list.length === 0 || recommended.size === approvedIds?.size) break;
        cursor = oldest?.id;
        if (!cursor || seenCursors.has(cursor)) break;
        seenCursors.add(cursor);
    }
    return { live: [], recommended: [...recommended.values()] };
}

export async function loadCatalog({
    feedUrl = defaultFeedUrl, appId, accessToken, approvedIds, request = fetch,
} = {}) {
    if (appId && accessToken) {
        try {
            const official = await fetchCatalog(appId, accessToken, approvedIds, request);
            if (official.recommended.length) return official;
        } catch {
            console.warn('Official catalog unavailable. Using the LAN feed.');
        }
    }
    const response = await request(feedUrl, {
        headers: { Accept: 'application/json' },
        redirect: 'error',
        signal: AbortSignal.timeout(3_500),
    });
    if (!response.ok || !response.body) throw new Error(`Feed HTTP ${response.status}`);
    const reader = response.body.getReader();
    const chunks = [];
    let size = 0;
    try {
        while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            size += value.byteLength;
            if (size > maxCatalogBytes) throw new Error('Feed exceeds TV limit');
            chunks.push(value);
        }
    } finally {
        await reader.cancel().catch(() => {});
    }
    const catalog = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    if (!Array.isArray(catalog?.live) || !Array.isArray(catalog?.recommended)) {
        throw new Error('Invalid feed catalog');
    }
    return catalog;
}

export function createCatalogServer(load) {
    let body;
    let refreshAfter = 0;
    let failUntil = 0;
    let pending;

    return createServer(async (req, res) => {
        if (req.url !== '/catalog.json') {
            res.writeHead(404).end();
            return;
        }
        if (req.method !== 'GET') {
            res.writeHead(405, { Allow: 'GET' }).end();
            return;
        }
        const headers = { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' };
        if (Date.now() >= refreshAfter && Date.now() >= failUntil) {
            pending ??= Promise.resolve().then(load).then(catalog => {
                const next = JSON.stringify(catalog);
                if (Buffer.byteLength(next) > maxCatalogBytes) throw new Error('Catalog exceeds TV limit');
                body = next;
                refreshAfter = Date.now() + cacheMs;
            }).catch(() => {
                failUntil = Date.now() + failureRetryMs;
                console.error('Kuaishou catalog refresh failed. Check upstream availability and authorization.');
            }).finally(() => {
                pending = undefined;
            });
            await pending;
        }
        if (!body || Date.now() >= refreshAfter) {
            res.writeHead(503, { ...headers, 'Retry-After': '30' })
                .end(JSON.stringify({ error: 'catalog_unavailable' }));
            return;
        }
        res.writeHead(200, headers).end(body);
    });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const appId = process.env.KSTV_KUAISHOU_APP_ID?.trim();
    const accessToken = process.env.KSTV_KUAISHOU_ACCESS_TOKEN?.trim();
    const approvedIds = process.env.KSTV_KUAISHOU_APPROVED_PHOTO_IDS?.trim();
    const feedUrl = process.env.KSTV_FEED_CATALOG_URL?.trim() || defaultFeedUrl;
    const port = Number(process.env.KSTV_CATALOG_PORT ?? 8788);
    const allowed = approvedIds ? new Set(approvedIds.split(',').map(id => id.trim()).filter(Boolean)) : undefined;
    createCatalogServer(() => loadCatalog({ feedUrl, appId, accessToken, approvedIds: allowed }))
        .listen(port, '127.0.0.1', () => {
            console.log(`Catalog endpoint listening on 127.0.0.1:${port}/catalog.json`);
        });
}
