#!/usr/bin/env python3
"""给识字页生成 AI 配图，传到 file.awen.me（tvguard/pictures/<码点>.jpg）。

认字页右边那块图是**按需**取的：没有图的字直接不显示，所以这个脚本可以慢慢补，
不用一次性生成 423 张。

用法：

    # 给未来 7 天要认的字补图（已经有的跳过）
    python3 tools/gen-pictures.py --days 7

    # 只生成某一个字
    python3 tools/gen-pictures.py --word 虫 --force

    # 只打印要生成哪些，不真的调用
    python3 tools/gen-pictures.py --days 30 --dry-run

引擎（--engine）：

* ``doubao``（默认）：本机 my_blog 的豆包网页客户端，理解中文提示词、画风最合适；
  会限流（710022002），脚本会等一会儿重试。
* ``pollinations``：免密钥的 AI 生图接口（1 张 / 45 秒 / IP），画质一般但不需要登录，
  豆包被限流时可以用它先补上；右下角带 pollinations.ai 水印，脚本会裁掉。

生成后统一裁成 700×700、去 EXIF，再 `cosup` 上传。
"""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
import urllib.parse
import urllib.request

BLOG = os.path.expanduser("~/Documents/code/my_blog")
TOKEN_FILE = os.path.expanduser("~/.config/secrets/tvguard-admin-token.txt")
COS_PREFIX = "tvguard/pictures"
LOCAL_DIR = os.path.expanduser("~/Documents/code/tv_boot_guard/assets/pictures")


def server_words():
    token = open(TOKEN_FILE).read().strip()
    req = urllib.request.Request(
        "https://tvguard.awen.me/api/words", headers={"X-TvGuard-Token": token}
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.load(resp)


def code_of(ch: str) -> str:
    return "%04x" % ord(ch[0])


def prompt_zh(ch: str) -> str:
    return (
        "儿童识字卡片插画：用简单、具象、温和的画面表现汉字「%s」的意思，"
        "扁平化矢量风格，圆润，浅米色纯色背景，画面中不要出现任何文字、字母或数字，"
        "正方形构图，主体居中，适合 5 岁儿童识字卡" % ch
    )


def prompt_en(ch: str) -> str:
    # Pollinations 的免费模型对中文不敏感，用英文提示词
    return (
        "children's flashcard illustration representing the Chinese character '%s', "
        "simple flat vector style, thick outlines, pastel colors, soft cream background, "
        "no text or letters, centered, cute, suitable for a 5-year-old" % ch
    )


def doubao(ch: str, raw: str) -> bool:
    sys.path.insert(0, BLOG)
    from tools.doubao.client import DoubaoClient, DoubaoError

    client = DoubaoClient()
    for attempt in range(3):
        try:
            result = client.generate_image(prompt_zh(ch), ratio="1:1")
            image = result["images"][0]
            url = image.get("image_ori_raw") or client.without_watermark(image["key"])
            DoubaoClient.download(url, raw)
            return True
        except DoubaoError as exc:
            print(f"  {ch}: 豆包第 {attempt + 1} 次失败（{exc}）", file=sys.stderr)
            time.sleep(10 + attempt * 20)
    return False


def pollinations(ch: str, raw: str) -> bool:
    for attempt in range(3):
        url = (
            "https://image.pollinations.ai/prompt/"
            + urllib.parse.quote(prompt_en(ch))
            + "?width=800&height=800&nologo=true&seed=%d" % (hash(ch) % 1000 + attempt)
        )
        proc = subprocess.run(
            ["curl", "-sSL", "--max-time", "240", "-o", raw, "-w", "%{http_code}", url],
            capture_output=True,
            text=True,
        )
        if proc.stdout.strip() == "200":
            return True
        print(f"  {ch}: pollinations 第 {attempt + 1} 次失败（{proc.stdout.strip()}）",
              file=sys.stderr)
        time.sleep(45)
    return False


def generate(ch: str, engine: str, force: bool = False) -> str | None:
    os.makedirs(LOCAL_DIR, exist_ok=True)
    code = code_of(ch)
    out = os.path.join(LOCAL_DIR, code + ".jpg")
    if os.path.exists(out) and not force:
        return out

    raw = out + ".raw"
    ok = doubao(ch, raw) if engine == "doubao" else pollinations(ch, raw)
    if not ok:
        return None
    # 裁掉 pollinations 右下角水印（700x700 从顶部取），统一尺寸、去 EXIF
    subprocess.run(
        ["magick", raw, "-crop", "700x700+34+0", "+repage",
         "-strip", "-quality", "88", out],
        check=True,
    )
    os.remove(raw)
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--days", type=int, default=7)
    ap.add_argument("--word", default="")
    ap.add_argument("--engine", choices=["doubao", "pollinations"], default="doubao")
    ap.add_argument("--force", action="store_true")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    if args.word:
        words = [args.word[0]]
    else:
        data = server_words()
        lib = data["words"]
        idx = data.get("today_index", 0)
        words = [lib[(idx + i) % len(lib)] for i in range(args.days)]

    print("要补的字:", " ".join(words))
    if args.dry_run:
        return 0

    done = 0
    for ch in words:
        path = generate(ch, args.engine, force=args.force)
        if not path:
            continue
        subprocess.run(
            ["cosup", "put", path, "--key", f"{COS_PREFIX}/{code_of(ch)}.jpg"],
            check=True,
        )
        print(f"  {ch} -> {COS_PREFIX}/{code_of(ch)}.jpg")
        done += 1
        if args.engine == "pollinations":
            time.sleep(45)
    print(f"完成 {done}/{len(words)} 张")
    return 0 if done else 1


if __name__ == "__main__":
    sys.exit(main())
