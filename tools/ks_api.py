#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
快手直链接口工具（零第三方依赖，只用标准库）

实测可用的链路：
  1) GET  https://m.kuaishou.com/                 -> Set-Cookie: did=web_xxx
  2) POST https://www.kuaishou.com/graphql        -> visionHotRank 拿话题 + photoIds
  3) GET  https://v.m.chenzhongtech.com/fw/photo/<photoId>  -> SSR 页面
  4) 从页面 window.INIT_STATE 里递归找 mainMvUrls -> 无水印 mp4 直链

用法:
  python ks_api.py hot                     # 打印话题榜
  python ks_api.py url 3xzibjusiv4d78w     # 打印该作品的直链与多码率
  python ks_api.py batch 20                # 批量解析前 20 条，输出 urls.txt
"""

import gzip
import io
import json
import re
import sys
import time
import urllib.request
import urllib.parse

UA_PC = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
         "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
UA_M = ("Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")

Q_HOT = """
query visionHotRank($page: String) {
  visionHotRank(page: $page) { result items { id name photoIds } }
}
"""


def _request(url, data=None, headers=None, timeout=25):
    req = urllib.request.Request(url, data=data, headers=headers or {})
    resp = urllib.request.urlopen(req, timeout=timeout)
    raw = resp.read()
    enc = (resp.headers.get("Content-Encoding") or "").lower()
    if "gzip" in enc:
        raw = gzip.GzipFile(fileobj=io.BytesIO(raw)).read()
    return resp, raw.decode("utf-8", "replace")


class Ks:
    def __init__(self):
        self.cookie = None

    def bootstrap(self):
        if self.cookie:
            return self.cookie
        headers = {
            "User-Agent": UA_M,
            "Accept": "text/html,application/xhtml+xml,*/*",
            "Accept-Language": "zh-CN,zh;q=0.9",
        }
        resp, _ = _request("https://m.kuaishou.com/", headers=headers)
        # 兼容多张 Set-Cookie
        cookies = {}
        try:
            for sc in resp.headers.get_all("Set-Cookie") or []:
                head = sc.split(";")[0]
                if "=" in head:
                    k, v = head.split("=", 1)
                    cookies[k.strip()] = v.strip()
        except Exception:
            pass
        did = cookies.get("did")
        didv = cookies.get("didv", str(int(time.time())))
        if not did:
            import uuid
            did = "web_" + uuid.uuid4().hex
        self.cookie = "did=%s; didv=%s" % (did, didv)
        print("[*] did = %s" % did, file=sys.stderr)
        return self.cookie

    def hot_rank(self):
        body = json.dumps({
            "operationName": "visionHotRank",
            "variables": {"page": "home"},
            "query": Q_HOT,
        }, ensure_ascii=False).encode("utf-8")
        headers = {
            "User-Agent": UA_PC,
            "Cookie": self.bootstrap(),
            "Content-Type": "application/json; charset=utf-8",
            "Referer": "https://www.kuaishou.com/",
            "Origin": "https://www.kuaishou.com",
            "Accept": "*/*",
        }
        _, text = _request("https://www.kuaishou.com/graphql", data=body, headers=headers)
        doc = json.loads(text)
        if doc.get("result") == 2:
            raise RuntimeError("risk-control hit (result=2). 换个 did 或换网络重试")
        node = doc["data"]["visionHotRank"]
        if node.get("result") != 1:
            raise RuntimeError("visionHotRank result=%s" % node.get("result"))
        return node.get("items") or []

    def photo_html(self, photo_id):
        headers = {
            "User-Agent": UA_M,
            "Cookie": self.bootstrap(),
            "Referer": "https://v.m.chenzhongtech.com/",
            "Accept": "text/html,application/xhtml+xml,*/*",
            "Accept-Language": "zh-CN,zh;q=0.9",
        }
        _, html = _request("https://v.m.chenzhongtech.com/fw/photo/%s" % photo_id,
                           headers=headers)
        return html


def extract_init_state(html):
    """定位 window.INIT_STATE 并做字符串感知的括号匹配。"""
    at = html.find("window.INIT_STATE")
    if at < 0:
        return None
    start = html.find("{", at)
    if start < 0:
        return None
    depth, in_str, esc = 0, False, False
    for i in range(start, len(html)):
        c = html[i]
        if in_str:
            if esc:
                esc = False
            elif c == "\\":
                esc = True
            elif c == '"':
                in_str = False
        else:
            if c == '"':
                in_str = True
            elif c == "{":
                depth += 1
            elif c == "}":
                depth -= 1
                if depth == 0:
                    try:
                        return json.loads(html[start:i + 1])
                    except Exception:
                        return None
    return None


def find_photo_node(node, depth=0):
    """INIT_STATE 顶层 key 是 char+1 编码的，必须递归找带 mainMvUrls 的节点。"""
    if depth > 14 or node is None:
        return None
    if isinstance(node, dict):
        if "mainMvUrls" in node or ("manifest" in node and "coverUrls" in node):
            return node
        for v in node.values():
            hit = find_photo_node(v, depth + 1)
            if hit:
                return hit
    elif isinstance(node, list):
        for v in node:
            hit = find_photo_node(v, depth + 1)
            if hit:
                return hit
    return None


def parse_photo(html, photo_id):
    state = extract_init_state(html)
    if state is None:
        return None
    node = find_photo_node(state)
    if node is None:
        return None

    main = ""
    mvs = node.get("mainMvUrls") or []
    if isinstance(mvs, list) and mvs:
        main = mvs[0].get("url") or ""
        if not main:
            backups = mvs[0].get("backupUrl") or []
            if backups:
                main = backups[0]

    qualities = []
    manifest = node.get("manifest") or {}
    for aset in manifest.get("adaptationSet") or []:
        for rep in aset.get("representation") or []:
            url = rep.get("url") or ((rep.get("backupUrl") or [""])[0])
            if not url:
                continue
            qualities.append({
                "label": rep.get("qualityLabel") or rep.get("qualityType") or "",
                "codec": rep.get("videoCodec") or "",
                "width": rep.get("width"),
                "height": rep.get("height"),
                "bitrate": rep.get("avgBitrate"),
                "url": url,
            })
    qualities.sort(key=lambda q: q.get("bitrate") or 0, reverse=True)

    if not main:
        avc = [q for q in qualities if q["codec"] == "avc"]
        main = (avc[0]["url"] if avc else (qualities[0]["url"] if qualities else ""))

    cover = ""
    for key in ("coverUrls", "webpCoverUrls"):
        arr = node.get(key) or []
        if arr:
            cover = arr[0].get("url") or ""
            if cover:
                break

    return {
        "photoId": photo_id,
        "author": node.get("userName"),
        "caption": node.get("caption"),
        "durationMs": node.get("duration"),
        "viewCount": node.get("viewCount"),
        "likeCount": node.get("likeCount"),
        "cover": cover,
        "playUrl": main,
        "qualities": qualities,
    }


def cmd_hot(ks):
    items = ks.hot_rank()
    total = 0
    for i, t in enumerate(items, 1):
        ids = t.get("photoIds") or []
        total += len(ids)
        print("%2d. %-40s %3d 条   %s" % (i, t.get("name"), len(ids), ids[0] if ids else ""))
    print("\n共 %d 个话题 / %d 条作品" % (len(items), total))


def cmd_url(ks, photo_id):
    html = ks.photo_html(photo_id)
    p = parse_photo(html, photo_id)
    if not p:
        print("解析失败：页面结构变了或被风控", file=sys.stderr)
        return 1
    print("作者   : %s" % p["author"])
    print("文案   : %s" % p["caption"])
    print("时长   : %sms" % p["durationMs"])
    print("数据   : %s 播放 / %s 赞" % (p["viewCount"], p["likeCount"]))
    print("封面   : %s" % p["cover"])
    print("\n无水印直链:")
    print("  %s" % p["playUrl"])
    if p["qualities"]:
        print("\n多码率:")
        for q in p["qualities"]:
            print("  [%s] %sx%s %s %skbps" % (q["label"], q["width"], q["height"],
                                              q["codec"], q["bitrate"]))
            print("      %s" % q["url"])
    return 0


def cmd_batch(ks, limit):
    items = ks.hot_rank()
    ids = []
    for t in items:
        ids.extend(t.get("photoIds") or [])
    ids = list(dict.fromkeys(ids))[:limit]
    ok = 0
    with open("urls.txt", "w", encoding="utf-8") as f:
        for i, pid in enumerate(ids, 1):
            try:
                p = parse_photo(ks.photo_html(pid), pid)
                if p and p["playUrl"]:
                    ok += 1
                    f.write("%s\t%s\t%s\n" % (pid, (p["author"] or "").replace("\t", " "),
                                              p["playUrl"]))
                    print("[%d/%d] OK  %s  %s" % (i, len(ids), pid, p["author"]))
                else:
                    print("[%d/%d] --  %s  解析失败" % (i, len(ids), pid))
            except Exception as e:
                print("[%d/%d] !!  %s  %s" % (i, len(ids), pid, e))
            time.sleep(0.5)
    print("\n成功 %d/%d，已写入 urls.txt" % (ok, len(ids)))
    return 0


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    ks = Ks()
    cmd = argv[1]
    try:
        if cmd == "hot":
            cmd_hot(ks)
            return 0
        if cmd == "url" and len(argv) >= 3:
            return cmd_url(ks, argv[2])
        if cmd == "batch":
            return cmd_batch(ks, int(argv[2]) if len(argv) > 2 else 20)
    except Exception as e:
        print("出错: %s" % e, file=sys.stderr)
        return 1
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))