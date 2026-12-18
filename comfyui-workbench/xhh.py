"""小黑盒（xiaoheihe）帖子正文提取 + 正反向提示词识别。

设计：
  - 不直接由 App 调小黑盒：所有请求都从工作台服务端用持久化浏览器配置（按工作台账号隔离）
    发到 xiaoheihe.cn，拦截 `/bbs/app/link/tree` 响应拿正文；
  - 只允许解析小黑盒站点链接，并且最终导航地址由服务端根据 link_id 重新拼接（防 SSRF）；
  - 没装 playwright / 没有可用浏览器时返回可读错误，不影响插件其它接口；
  - 提示词识别是纯函数，方便单独回归测试。
"""

from __future__ import annotations

import atexit
import hashlib
import html
import json
import os
import re
import shutil
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from concurrent.futures import TimeoutError as FutureTimeout
from typing import Any
from urllib.parse import parse_qs, quote, urlsplit

MAX_INPUT = 4000
MAX_PROMPT = 8000
# 解析上限：帖子正文/接口响应来自外部站点，必须限量后再做 HTML/正则/分词扫描，
# 否则超长正文会把单线程 Playwright worker 长时间占住（其他账号全部排队）。
MAX_RESPONSE_CHARS = 512_000
MAX_RAW_HTML = 100_000
MAX_PROMPT_TEXT = 32_000
MAX_LINE_CHARS = 8_000
MAX_LINES = 2_000

# 小黑盒提示词推荐流：按这些关键词轮换搜索并只筛出 AI 生图提示词相关帖子。
FEED_QUERIES: tuple[str, ...] = (
    "AI提示词",
    "正向提示词",
    "反向提示词",
    "AI绘画 提示词",
    "AI生图 提示词",
    "豆包 提示词",
    "即梦 提示词",
    "ComfyUI 提示词",
    "Midjourney 提示词",
    "Stable Diffusion 提示词",
    "AI写真 提示词",
    "人像 提示词",
)
_SEARCH_PAGE_URL = "https://www.xiaoheihe.cn/app/search/list?q={query}"
_SEARCH_API_MARK = "/bbs/app/api/general/search/v1"
_FEED_AI_PROMPT_RE = re.compile(r"提示词|\bprompt\b|positive\s*prompt|negative\s*prompt|咒语", re.I)
_FEED_STRONG_PROMPT_RE = re.compile(
    r"正向\s*提示词|反向\s*提示词|负面\s*提示词|负向\s*提示词|"
    r"positive\s*prompt|negative\s*prompt|提示词\s*[:：]|prompt\s*[:：]",
    re.I,
)
_FEED_AI_MODEL_RE = re.compile(
    r"midjourney|\bmj\b|stable\s*diffusion|\bsd(?:xl|3)?\b|\bflux\b|comfyui|novelai|"
    r"dall.?e|nano\s*banana|seedream|ideogram|leonardo|liblib|豆包|即梦|可灵|通义|示例模型|"
    r"qwen|chatgpt|\bgpt\b|gemini|image\s*2|ai绘(?:画|图)|ai生图|ai画图|ai写真|ai人像|"
    r"文生图|图生图|ai\s*绘画|ai\s*生图",
    re.I,
)
_FEED_VISUAL_RE = re.compile(
    r"人像|写真|摄影|构图|镜头|画幅|画面|场景|光影|光线|风格|写实|插画|动漫|二次元|"
    r"cosplay|\bcos\b|渲染|出图|生图|绘画|绘图|时装|穿搭|服装|穿模|磨皮|水印|模糊|畸形|"
    r"肢体|手指|皮肤|画质|质感|真实|清纯|御姐|少女|女性|男性|"
    r"美女|帅哥|全身|半身|特写|背景|8k|4k|竖版|横版|比例|采样|种子|lora|controlnet|"
    r"\bcfg\b|steps|hair|hairstyle|outfit|wearing|dress|skirt|shirt|pants|shoes|pose|"
    r"standing|sitting|character|anime|photo|cinematic|skin|lip|eyes|face|camera|lighting|"
    r"portrait|quality|detail|masterpiece",
    re.I,
)


def _norm_owner_key(owner_key: str | None) -> str:
    """统一 owner 键：空值按本机 'local' 处理，避免同一份 profile 被拆成两份内存状态。"""
    return str(owner_key or "").strip() or "local"

_XHH_HOSTS = {"xiaoheihe.cn", "www.xiaoheihe.cn", "m.xiaoheihe.cn", "api.xiaoheihe.cn"}
_POST_ID_RE = re.compile(r"^[0-9A-Za-z]{4,32}$")
_POST_URL = "https://www.xiaoheihe.cn/app/bbs/link/{link_id}"


# 小黑盒 SPA 的 JS/CSS 资源在 static.max-c.com（与小黑盒同属 max-c 的静态 CDN），
# 图片在 imgheybox*.max-c.com / cdn.max-c.com。只放行这些明确主机，仍阻断任意第三方/内网地址。
_XHH_ASSET_HOSTS = {
    "static.max-c.com",
    "cdn.max-c.com",
    "imgheybox.max-c.com",
    "imgheybox1.max-c.com",
}
_XHH_IMAGE_HOST_RE = re.compile(r"^imgheybox\d*\.max-c\.com$")


def _allowed_xhh_url(url: str) -> bool:
    """浏览器派生请求只允许 http(s) 访问小黑盒及其静态资源 CDN，其余一律阻断。"""
    try:
        parts = urlsplit(str(url or ""))
    except ValueError:
        return False
    if parts.scheme not in ("http", "https"):
        return False
    host = (parts.hostname or "").lower().rstrip(".")
    if host == "xiaoheihe.cn" or host.endswith(".xiaoheihe.cn"):
        return True
    return host in _XHH_ASSET_HOSTS or bool(_XHH_IMAGE_HOST_RE.fullmatch(host))


def _install_xhh_request_guard(ctx: Any) -> None:
    def guard(route: Any) -> None:
        try:
            request = getattr(route, "request", None)
            url = getattr(request, "url", "") if request is not None else ""
            if _allowed_xhh_url(url):
                route.continue_()
            else:
                route.abort()
        except Exception:
            try:
                route.abort()
            except Exception:
                pass

    try:
        ctx.route("**/*", guard)
    except Exception:
        raise XhhError("无法安装浏览器请求拦截规则", "browser", 503)


def _short_err(exc: BaseException | str, limit: int = 180) -> str:
    text = str(exc or "").strip().replace("\n", " ")
    # playwright 的报错会带一大段 Call log，App 里放不下也没意义
    text = re.split(r"(?i)\s*call log\s*:", text, maxsplit=1)[0].strip()
    return text[:limit] or "未知错误"


class XhhError(Exception):
    def __init__(self, message: str, code: str = "error", status: int = 400):
        super().__init__(message)
        self.message = message
        self.code = code
        self.status = status


# --------------------------------------------------------------------------
# 输入解析：只认小黑盒链接 / 分享口令 / link_id
# --------------------------------------------------------------------------

def normalize_post_url(link_id: str) -> str:
    if not _POST_ID_RE.fullmatch(link_id or ""):
        raise XhhError("小黑盒帖子链接格式不对", "bad_input", 400)
    return _POST_URL.format(link_id=link_id)


def parse_post_input(raw: str) -> str:
    """从完整链接、分享口令、纯 link_id 里解析出帖子地址；只允许小黑盒域名。"""
    text = (raw or "").strip()
    if not text:
        raise XhhError("请粘贴小黑盒帖子链接或分享口令", "bad_input", 400)
    if len(text) > MAX_INPUT:
        raise XhhError("输入太长了", "bad_input", 400)

    urls = re.findall(r"https?://[^\s<>\"'，。；;]+", text, flags=re.I)
    if urls:
        matched_host = False
        for candidate in urls:
            candidate = candidate.rstrip(")）】]>,，。.;；'\"")
            parts = urlsplit(candidate)
            host = (parts.hostname or "").lower().rstrip(".")
            if host not in _XHH_HOSTS:
                continue
            matched_host = True
            m = re.search(r"/app/bbs/link/([0-9A-Za-z]+)", parts.path)
            if m:
                return normalize_post_url(m.group(1))
            if "/bbs/app/api/web/share" in parts.path:
                link_id = (parse_qs(parts.query).get("link_id") or [""])[0]
                if _POST_ID_RE.fullmatch(link_id):
                    return normalize_post_url(link_id)
            # 其它小黑盒页面（首页、社区列表等）不是帖子
            raise XhhError("请粘贴小黑盒帖子链接", "bad_input", 400)
        if not matched_host:
            raise XhhError("只支持小黑盒帖子链接", "bad_input", 400)
        raise XhhError("没有找到小黑盒帖子链接", "bad_input", 400)

    # 没有完整 URL：可能是分享口令里截断的链接，或者直接粘了 link_id
    m = re.search(r"(?:www\.)?xiaoheihe\.cn/app/bbs/link/([0-9A-Za-z]+)", text)
    if m:
        return normalize_post_url(m.group(1))
    m = re.search(r"api\.xiaoheihe\.cn/v3/bbs/app/api/web/share\?[^\s]*?link_id=([0-9A-Za-z]+)", text)
    if m:
        return normalize_post_url(m.group(1))
    compact = re.sub(r"\s+", "", text)
    if _POST_ID_RE.fullmatch(compact) and (compact.isdigit() or re.fullmatch(r"[0-9a-fA-F]{8,32}", compact)):
        return normalize_post_url(compact)
    raise XhhError("没有找到小黑盒帖子链接", "bad_input", 400)


# --------------------------------------------------------------------------
# 正文处理
# --------------------------------------------------------------------------

_HTML_BLOCK_TAGS = frozenset(
    {"p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "section", "article", "tr", "ul", "ol"}
)
_HTML_TAG_NAME_RE = re.compile(r"[a-zA-Z][a-zA-Z0-9]*")


def _strip_html_markup(s: str) -> str:
    """线性扫描去掉 HTML 标签（替代 `<[^>]+>` / `<script>.*?</script>` 等会二次回溯的正则）。"""
    out: list[str] = []
    low = s.lower()
    i = 0
    n = len(s)
    while i < n:
        lt = s.find("<", i)
        if lt < 0:
            out.append(s[i:])
            break
        if lt > i:
            out.append(s[i:lt])
        gt = s.find(">", lt + 1)
        if gt < 0:
            out.append(s[lt:])
            break
        body = s[lt + 1 : gt].strip()
        closing = body.startswith("/")
        if closing:
            body = body[1:].strip()
        match = _HTML_TAG_NAME_RE.match(body)
        name = match.group(0).lower() if match else ""
        if not closing and name in ("script", "style"):
            # script/style 整段跳过：找对应闭合标签（不区分大小写），找不到则丢弃剩余内容
            close_at = low.find("</" + name, gt + 1)
            if close_at < 0:
                break
            close_gt = s.find(">", close_at + 2 + len(name))
            i = n if close_gt < 0 else close_gt + 1
            continue
        if closing and name in _HTML_BLOCK_TAGS:
            out.append("\n")
        elif not closing and name == "br":
            out.append("\n")
        elif not closing and name == "li":
            out.append("• ")
        # img 及其它标签内容丢弃
        i = gt + 1
    return "".join(out)


def _strip_emoji_placeholders(s: str) -> str:
    """线性去掉 `[cube...]` / `[emoji...]` 占位符。"""
    low = s.lower()
    out: list[str] = []
    i = 0
    n = len(s)
    while i < n:
        a = low.find("[cube", i)
        b = low.find("[emoji", i)
        if a < 0:
            start = b
        elif b < 0:
            start = a
        else:
            start = a if a < b else b
        if start < 0:
            out.append(s[i:])
            break
        out.append(s[i:start])
        close = s.find("]", start + 1, min(n, start + 257))
        if close < 0:
            out.append(s[start])
            i = start + 1
            continue
        i = close + 1
    return "".join(out)


def html_to_text(raw: str) -> str:
    s = _strip_html_markup((raw or "")[:MAX_RAW_HTML])
    s = html.unescape(s)
    s = s.replace("\u00a0", " ").replace("\u200b", "").replace("\ufeff", "")
    s = _strip_emoji_placeholders(s)
    lines: list[str] = []
    for line in s.splitlines():
        line = re.sub(r"[ \t]+", " ", line).strip()
        lines.append(line)
    out: list[str] = []
    blank = False
    for line in lines:
        if not line:
            if out and not blank:
                out.append("")
            blank = True
        else:
            out.append(line)
            blank = False
    return "\n".join(out).strip()


_PARAM_KEY = (
    r"(?:steps?|sampler(?:\s*name)?|schedule(?:\s*type)?|scheduler|sampling|cfg(?:\s*scale)?|guidance(?:\s*scale)?|"
    r"seed(?:\s*resize)?|size|width|height|resolution|aspect\s*ratio|model(?:\s*hash)?|model\s*name|checkpoint|"
    r"clip\s*skip|lora(?:\s*hash)?|vae(?:\s*hash)?|denois(?:ing|e)(?:\s*strength)?|distilled\s*cfg|shift|"
    r"batch(?:\s*size)?|hires\s*\w+|upscal\w*|version|ensd|eta|sigma\s*min|sigma\s*max|pad\s*cond|cfg\s*rescale|"
    r"conditioning|noise|weird|prompt\s*style|negative\s*prompt\s*style|face\s*restoration|tiling|"
    r"复杂度|采样器|采样方法|采样算法|调度器|步数|迭代步数|提示词引导系数|引导系数|种子|随机种子|尺寸|分辨率|"
    r"宽高|图片尺寸|模型|大模型|底模|基础模型|模型哈希|vae|跳过层数|跳过层|降噪|降噪强度|重绘幅度|批量|"
    r"批量大小|张数|生成数量|高清修复|放大倍数|版本|权重|采样步数)"
)
_PARAM_SEG_RE = re.compile(rf"^\s*(?:[-*]\s*)?{_PARAM_KEY}\s*[:：=]\s*\S.*$", re.I)

_BOILERPLATE_RES = [
    re.compile(r"^(?:来源|原文|出处|帖子链接|原文链接|参考链接|传送门)\s*[:：]", re.I),
    re.compile(r"^(?:喜欢|觉得不错|觉得有用|有用).{0,14}(?:点赞|收藏|关注|三连|转发)"),
    re.compile(r"^(?:求|记得|欢迎|别忘了|可以).{0,10}(?:点赞|关注|收藏|转发|三连)"),
    re.compile(r"^关注.{0,14}(?:不迷路|解锁|更多|看更多)"),
    re.compile(r"^(?:仅供学习|仅供交流|禁止商用|侵权|侵删|转载请注明|转载请联系|credit\s*[:：]|cr\s*[:：])", re.I),
    re.compile(r"^(?:评论区|置顶|往期|更多(?:教程|提示词|作品)|下期|点赞|收藏|关注)[^,，。]{0,28}$"),
    re.compile(r"^(?:模型|LoRA|工作流|网盘|教程)(?:下载|链接|地址|分享)\s*[:：]?", re.I),
]
_TRAILING_TAGS_RE = re.compile(r"(?:\s*#[^\s#，。,]+)+\s*$")
_URL_RE = re.compile(r"https?://\S+", re.I)
_PURE_MD_RE = re.compile(r"^[\s\-—=_*~·`]{3,}$")
# 小黑盒客户端会把本地图片缓存路径（如 /data/user/0/com.max.xiaoheihe/cache/
# ucrop.../0_1797340223981.png）误粘进正文，识别提示词前要清掉这些路径/图片名。
_MEDIA_URL_RE = re.compile(
    r"(?i)(?:(?:https?|file|content)://|/data/|/storage/|/sdcard/|/mnt/|/home/|"
    r"/Users/|/tmp/|/var/|[A-Za-z]:[\\/])[^\s<>\"']*"
)
_MEDIA_EXT_RE = re.compile(r"\.(?:png|jpe?g|webp|gif|bmp)(?:\?[^\s<>\"']*)?", re.I)
_MEDIA_PATH_CHARS = frozenset(
    "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.\\/-"
)
_TOKEN_DELIMS = frozenset("<>\"'")


def _remove_md_images(line: str) -> str:
    """线性去掉 `![alt](url)`，不触发 `!\\[[^\\]]*\\]\\([^)]*\\)` 的二次回溯。"""
    out: list[str] = []
    i = 0
    n = len(line)
    while i < n:
        start = line.find("![", i)
        if start < 0:
            out.append(line[i:])
            break
        out.append(line[i:start])
        close = line.find("]", start + 2, min(n, start + 514))
        if close < 0 or close + 1 >= n or line[close + 1] != "(":
            out.append("![")
            i = start + 2
            continue
        end = line.find(")", close + 2, min(n, close + 2 + 2050))
        if end < 0:
            out.append("![")
            i = start + 2
            continue
        i = end + 1
    return "".join(out)


def _remove_media_image_paths(line: str) -> str:
    """线性去掉带路径/独立成词的图片文件名（旧正则 [A-Za-z0-9_.\\-/]+\\.png 等在 8KB 行上会平方回溯）。"""
    out: list[str] = []
    pos = 0
    for match in _MEDIA_EXT_RE.finditer(line):
        start, end = match.start(), match.end()
        if start < pos:
            continue
        j = start
        while j > pos and line[j - 1] in _MEDIA_PATH_CHARS:
            j -= 1
        if j == start:
            continue
        prefix = line[j:start]
        if "/" in prefix or "\\" in prefix:
            # 形如 image/2026/a.png：从路径开头整段删掉
            out.append(line[pos:j])
            pos = end
            continue
        # 形如单独一个 foo.png（只允许在空白/行首边界，允许带 ?query）
        if end < len(line) and not line[end].isspace():
            continue
        token_start = j
        while (
            token_start > pos
            and not line[token_start - 1].isspace()
            and line[token_start - 1] not in _TOKEN_DELIMS
        ):
            token_start -= 1
        out.append(line[pos:token_start])
        pos = end
    out.append(line[pos:])
    return "".join(out)


def _remove_ucrop_tokens(line: str) -> str:
    """线性去掉包含 ucrop..._output 的整段 token。"""
    out: list[str] = []
    i = 0
    n = len(line)
    while i < n:
        start = i
        while i < n and not line[i].isspace() and line[i] not in _TOKEN_DELIMS:
            i += 1
        token = line[start:i]
        if token and "ucropplus_output" in token.lower():
            pass
        else:
            out.append(token)
        if i < n:
            out.append(line[i])
            i += 1
    return "".join(out)


def _strip_media_noise(line: str) -> str:
    line = _remove_md_images(line)
    line = _MEDIA_URL_RE.sub("", line)
    line = _remove_media_image_paths(line)
    line = _remove_ucrop_tokens(line)
    return re.sub(r"[ \t]{2,}", " ", line).strip()


def _strip_param_segments(line: str) -> str:
    if ":" not in line and "：" not in line and "=" not in line:
        return line
    parts = re.split(r"([,，;；])", line)
    kept: list[str] = []
    removed = False
    for i in range(0, len(parts), 2):
        seg = parts[i].strip()
        if not seg:
            continue
        if _PARAM_SEG_RE.match(seg):
            removed = True
            continue
        kept.append(seg)
    if not removed:
        return line
    return ", ".join(kept)


def _clean_lines(text: str) -> list[str]:
    """去空行、图片/链接、参数行、常见社交废话；保留段落结构（空行）。"""
    out: list[str] = []
    for raw in (text or "")[:MAX_PROMPT_TEXT].splitlines()[:MAX_LINES]:
        line = raw[:MAX_LINE_CHARS].replace("**", "").replace("__", "").strip()
        line = re.sub(r"^\d+\s*[.、．)）]\s*", "", line)
        line = re.sub(r"^[>\-•·]+\s*", "", line).strip()
        if not line:
            if out and out[-1] != "":
                out.append("")
            continue
        if _PURE_MD_RE.fullmatch(line):
            continue
        line = _URL_RE.sub("", line).strip()
        line = _strip_media_noise(line)
        if not line:
            continue
        if line.startswith("```") or line.endswith("```"):
            line = line.strip("`").strip()
        if not line:
            continue
        line = _strip_param_segments(line).strip()
        if not line:
            continue
        if any(rx.search(line) for rx in _BOILERPLATE_RES):
            continue
        # 只有话题标签的行（常见于帖子结尾）
        if re.fullmatch(r"(?:#[^\s#]+[\s，,]*)+", line):
            continue
        if re.match(r"^#", line) and not re.search(r"[,，]", line) and len(line) <= 40:
            continue
        line = _TRAILING_TAGS_RE.sub("", line).strip()
        if not line:
            continue
        out.append(line)
    while out and out[-1] == "":
        out.pop()
    while out and out[0] == "":
        out.pop(0)
    return out


# --------------------------------------------------------------------------
# 正反向提示词识别
# --------------------------------------------------------------------------

_NEG_TERMS: tuple[str, ...] = tuple(
    sorted(
        {
            # English / booru
            "lowres", "bad anatomy", "bad hands", "bad proportions", "bad perspective",
            "extra fingers", "extra digit", "extra digits", "fewer digits", "missing fingers",
            "deformed", "disfigured", "mutation", "mutated", "malformed", "ugly", "blurry",
            "worst quality", "low quality", "normal quality", "jpeg artifacts", "watermark",
            "signature", "username", "logo", "error", "cropped", "out of frame", "out of focus",
            "duplicate", "cloned face", "extra limbs", "extra arms", "extra legs", "extra feet",
            "fused fingers", "too many fingers", "long neck", "blurry eyes", "poorly drawn",
            "poorly drawn face", "poorly drawn hands", "gross proportions", "low resolution",
            "pixelated", "aliasing", "text", "nsfw", "monochrome", "grayscale", "low detail",
            "worst", "blur", "noise", "oversaturated", "overexposed", "underexposed",
            # 中文
            "低清晰度", "低质量", "低分辨率", "低画质", "极低画质", "最差质量", "画质差", "画质劣化",
            "模糊", "模糊不清", "模糊失真", "水印", "文字", "签名", "多余手指", "多余的手",
            "手指畸形", "手部畸形", "手崩", "肢体畸形", "四肢畸形", "畸形", "崩坏", "脸崩",
            "五官变形", "面部变形", "脸部变形", "歪脸", "斗鸡眼", "眼睛畸形", "大小眼",
            "多余肢体", "多余腿", "多手多脚", "比例失调", "身体比例失调", "截断", "移出画面",
            "过曝", "严重过曝", "曝光过度", "欠曝", "噪点", "颗粒感", "塑料皮肤", "过度磨皮",
            "油画感", "重影", "克隆脸", "重复", "杂乱背景", "背景杂乱", "像素化", "锯齿",
            "锯齿感", "颜色错误", "惨不忍睹", "丑陋", "难看", "不自然", "不协调", "错误",
            "失去焦点", "失焦", "低细节", "缺乏细节", "粗糙", "变形", "扭曲", "拼接痕迹",
            "截屏感", "不完整", "残缺", "缺陷", "瑕疵", "不清晰", "糊", "歪斜",
        },
        key=len,
        reverse=True,
    )
)
_NEG_TOKEN_SKIP_RE = re.compile(
    r"^(?:(?:no|without|avoid|not)\b|(?:不要|没有|去除|避免|禁止|不含|无需))", re.I
)
_NEG_ASCII_TERMS = tuple(term for term in _NEG_TERMS if term.isascii())
_NEG_CJK_TERMS = tuple(term for term in _NEG_TERMS if not term.isascii())
# 单次合并匹配，避免每个 token 对 100+ 个英文词逐个跑正则（原实现是 O(tokens × terms)）。
_NEG_ASCII_RE = re.compile(
    r"(?<![a-z0-9])(?:"
    + "|".join(re.escape(term) for term in _NEG_ASCII_TERMS)
    + r")(?![a-z0-9])"
)


def _tokens(line: str) -> list[str]:
    return [t.strip() for t in re.split(r"[,，;；、]+", line) if t.strip()]


def _negative_score(line: str) -> tuple[int, int, int]:
    """返回 (命中 token 数, 总 token 数, 命中的不同负向词数)。"""
    tokens = _tokens(line)
    if not tokens:
        return 0, 0, 0
    hits = 0
    terms: set[str] = set()
    for token in tokens:
        low = re.sub(r"[_\-]+", " ", token.lower())
        if _NEG_TOKEN_SKIP_RE.match(low):
            continue
        matched = set(_NEG_ASCII_RE.findall(low))
        for term in _NEG_CJK_TERMS:
            if term in low:
                matched.add(term)
        if matched:
            hits += 1
            for term in sorted(matched, key=len, reverse=True)[:2]:
                terms.add(term)
    return hits, len(tokens), len(terms)


def _line_is_negative(line: str) -> bool:
    hits, total, terms = _negative_score(line)
    if hits < 2 or total == 0:
        return False
    ratio = hits / total
    return ratio >= 0.45 or (hits >= 3 and terms >= 3 and ratio >= 0.25) or terms >= 4


# 标签：长标签（提示词）或带冒号/括号/独立成行的短标签才算，避免正文里的「正向/反向」误伤
_NEG_LABEL = (
    r"(?:反向提示词|负面提示词|负向提示词|反向词|负面词|负向词|negative\s*prompt|negative|"
    r"反向\s*prompt|反向|负面|负向)"
)
_POS_LABEL = (
    r"(?:正向提示词|正面提示词|正像提示词|正向词|正面词|positive\s*prompt|positive|"
    r"正向\s*prompt|prompt|正向|正面)"
)
_DELIM_TAIL = r"(?P<tail>(?:\s*[】\]）)])?\s*(?:[:：]\s*|\s+|$))(?P<rest>.*)$"


def _label_matcher(label: str, allow_bare_short: bool) -> re.Pattern[str]:
    # 先匹配带冒号/括号/行尾的长标签；positive/prompt/短词中文只有在冒号/括号/行尾或
    # 后面接空白时才算，避免「正向思考」「prompt engineering」这种正文误判。
    prefix = r"^\s*(?:[>\-*•·]+\s*)?(?:[【\[（(]\s*)?"
    return re.compile(prefix + r"(?P<label>" + label + r")(?P<after>[】\]）)]?\s*[:：]?\s*)(?P<rest>.*)$", re.I)


_NEG_LINE_RE = re.compile(
    r"^\s*(?:[>\-*•·]+\s*)?(?:[【\[（(]\s*)?"
    r"(?P<label>反向提示词|负面提示词|负向提示词|反向词|负面词|负向词|negative\s*prompt|reverse\s*prompt|"
    r"negative|反向\s*prompt|反向|负面|负向)"
    r"(?P<close>[】\]）)])?(?P<sep>\s*[:：]|\s+|$)(?P<rest>.*)$",
    re.I,
)
_POS_LINE_RE = re.compile(
    r"^\s*(?:[>\-*•·]+\s*)?(?:[【\[（(]\s*)?"
    r"(?P<label>正向提示词|正面提示词|正像提示词|正向词|正面词|positive\s*prompt|prompt\s*prompt|"
    r"positive|正向\s*prompt|prompt|正向|正面)"
    r"(?P<close>[】\]）)])?(?P<sep>\s*[:：]|\s+|$)(?P<rest>.*)$",
    re.I,
)

# 行内第二个标签：只在有冒号/括号的完整标签处切
_NEG_INLINE_RE = re.compile(
    r"(?:^|[\s，,。；;|])(?:【\s*)?(?:反向提示词|负面提示词|负向提示词|reverse\s*prompt|negative\s*prompt|negative)"
    r"\s*(?:】|\])?\s*[:：]\s*",
    re.I,
)
_POS_INLINE_RE = re.compile(
    r"(?:^|[\s，,。；;|])(?:【\s*)?(?:正向提示词|正面提示词|positive\s*prompt|positive)"
    r"\s*(?:】|\])?\s*[:：]\s*",
    re.I,
)


_SHORT_LABELS = {"正向", "正面", "反向", "负面", "负向", "positive", "negative", "prompt"}


def _label_of(line: str) -> tuple[str | None, str]:
    """识别整行开头的标签，返回 (kind, 同行剩余内容)。"""
    for kind, rx in (("negative", _NEG_LINE_RE), ("positive", _POS_LINE_RE)):
        m = rx.match(line)
        if not m:
            continue
        label = (m.group("label") or "").strip().lower()
        close = m.group("close") or ""
        sep = m.group("sep") or ""
        rest = (m.group("rest") or "").strip()
        # 短标签（正向/反向/positive/negative/prompt）只接受冒号、右括号、行尾（或后面为空），
        # 避免「prompt engineering」「Positive results ...」这类正文被误判成标签。
        if label in _SHORT_LABELS and not close and not re.search(r"[:：]", sep) and rest:
            continue
        return kind, _clean_label_rest(rest)
    return None, ""


def _clean_label_rest(rest: str) -> str:
    rest = rest.strip()
    rest = re.sub(r"^\*+|\*+$", "", rest).strip()
    rest = re.sub(r"^[:：\-—|]\s*", "", rest).strip()
    return rest


def _clean_value(lines: list[str]) -> str:
    while lines and not lines[0]:
        lines = lines[1:]
    while lines and not lines[-1]:
        lines = lines[:-1]
    text = "\n".join(lines)
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    text = text.strip(" \t\n\r|｜")
    # 去掉包住整个值的一层引号
    if len(text) >= 2 and ((text[0] == text[-1] and text[0] in "\"'“”‘’") or (text[0] == "【" and text[-1] == "】")):
        text = text[1:-1].strip()
    return text[:MAX_PROMPT].strip()


def _split_lines_from_rest(rest: str, kind: str, out: dict[str, list[str]]) -> None:
    """处理一行标签后的剩余内容：可能同一行还带着另一个标签（正向…反向…）。"""
    rest = rest.strip()
    if not rest:
        return
    other_re = _NEG_INLINE_RE if kind == "positive" else _POS_INLINE_RE
    other_kind = "negative" if kind == "positive" else "positive"
    m = other_re.search(rest)
    if not m:
        out[kind].append(rest)
        return
    before = rest[: m.start()].strip(" \t，,。；;|")
    after = rest[m.end():].strip()
    if before:
        out[kind].append(before)
    if after:
        _split_lines_from_rest(after, other_kind, out)


def extract_prompt_fields(text: str) -> dict[str, Any]:
    """从帖子纯文本里识别正向 / 反向提示词。

    规则：
      1. 显式标签（正向提示词 / 反向提示词 / Positive prompt / Negative prompt ...）优先，
         按标签区间切分；同一行出现两个标签也能切开。
      2. 没有标签时按行/段做负向特征打分：只有集中出现多个常见负向词才判为反向；
         没有明显负向块时，整段正文都当作正向，反向留空。
      3. 只有反向标签时，标签前的正文当作正向（有内容的话）。
    """
    text = (text or "")[:MAX_PROMPT_TEXT]
    lines = _clean_lines(text)
    if not lines:
        return {"positive": "", "negative": "", "method": "empty"}

    pos_lines: list[str] = []
    neg_lines: list[str] = []
    preamble: list[str] = []
    current: str | None = None
    saw_label = False
    sections: dict[str, list[str]] = {"positive": [], "negative": []}

    for line in lines:
        if not line:
            if current == "positive":
                sections["positive"].append("")
            elif current == "negative":
                sections["negative"].append("")
            elif preamble and preamble[-1] != "":
                preamble.append("")
            continue
        kind, rest = _label_of(line)
        if kind:
            saw_label = True
            current = kind
            _split_lines_from_rest(rest, kind, sections)
            continue
        if current is None:
            preamble.append(line)
        else:
            # 行内第二标签（无行首标签时）也可能出现在普通行里，如「反向提示词：…」
            sections[current].append(line)

    if saw_label:
        pos_text = _clean_value(sections["positive"])
        neg_text = _clean_value(sections["negative"])

        if not pos_text and not neg_text:
            # 只有标签没有内容：直接当作没识别到，别把标签本身当提示词
            return {"positive": "", "negative": "", "method": "empty"}
        if not pos_text and preamble:
            # 反向标签在前、正向正文没写标签的情况
            pre = _clean_value(preamble)
            if pre:
                pos_text = pre
        method = "label"
        # 标签只标了正向，但后面跟着一整段明显负向 tag 列表时，再把负向分出来
        if pos_text and not neg_text:
            moved_neg: list[str] = []
            stay: list[str] = []
            for line in pos_text.splitlines():
                if line.strip() and _line_is_negative(line):
                    moved_neg.append(line.strip())
                else:
                    stay.append(line)
            if moved_neg:
                candidate = _clean_value(stay)
                if candidate:
                    pos_text = candidate
                    neg_text = _clean_value(moved_neg)
        return {"positive": pos_text, "negative": neg_text, "method": method}

    # 没有标签（或标签为空）：按行做负向特征判断，其余归正向
    pos_lines = []
    neg_lines = []
    for line in lines:
        if not line:
            continue
        if _line_is_negative(line):
            neg_lines.append(line)
        else:
            pos_lines.append(line)
    pos_text = _clean_value(pos_lines)
    neg_text = _clean_value(neg_lines)
    if not pos_text and not neg_text:
        pos_text = _clean_value(lines)
    if neg_text:
        method = "heuristic" if pos_text else "negative_only"
    else:
        method = "positive_only" if pos_text else "empty"
    return {"positive": pos_text, "negative": neg_text, "method": method}


def parse_tree_payload(data: dict[str, Any], post_url: str = "") -> dict[str, Any]:
    """解析 `/bbs/app/link/tree` 的 JSON，返回帖子信息 + 提示词。"""
    status = str(data.get("status") or "").strip().lower()
    msg = str(data.get("msg") or "").strip()
    if status == "show_captcha":
        raise XhhError("小黑盒要求人机验证，请先登录小黑盒后再试", "need_login", 401)
    if status in ("login", "relogin", "need_login", "lack_token") or "请登录" in msg:
        raise XhhError("需要先登录小黑盒", "need_login", 401)
    if status in ("failed", "fail", "error") and msg:
        raise XhhError(msg if len(msg) <= 60 else "小黑盒返回失败，请稍后重试", "extract_failed", 502)

    result = data.get("result") if isinstance(data.get("result"), dict) else {}
    link = result.get("link") if isinstance(result.get("link"), dict) else {}
    if not link:
        raise XhhError(msg or "帖子不存在或已被删除", "not_found", 404 if msg else 502)

    raw_text = link.get("text")
    html_parts: list[str] = []
    if isinstance(raw_text, str):
        stripped = raw_text.strip()
        parsed: Any = None
        if stripped.startswith("[") or stripped.startswith("{"):
            try:
                parsed = json.loads(stripped)
            except ValueError:
                parsed = None
        if isinstance(parsed, list):
            for item in parsed:
                if isinstance(item, dict):
                    html_parts.append(str(item.get("text") or item.get("content") or ""))
                elif isinstance(item, str):
                    html_parts.append(item)
        elif isinstance(parsed, dict):
            html_parts.append(str(parsed.get("text") or parsed.get("content") or ""))
        else:
            html_parts.append(raw_text)
    elif isinstance(raw_text, list):
        for item in raw_text:
            if isinstance(item, dict):
                html_parts.append(str(item.get("text") or item.get("content") or ""))
            elif isinstance(item, str):
                html_parts.append(item)

    raw_html = "\n".join(html_parts)[:MAX_RAW_HTML]
    content_text = html_to_text(raw_html)
    if not content_text:
        content_text = html_to_text(str(link.get("description") or "")[:MAX_RAW_HTML])
    content_text = content_text[:MAX_PROMPT_TEXT]
    image_count = len(re.findall(r"<img\b[^>]*data-original", raw_html, flags=re.I))

    user = link.get("user") if isinstance(link.get("user"), dict) else {}
    post = {
        "id": str(link.get("linkid") or "")[:64],
        "title": str(link.get("title") or "").strip()[:300],
        "author": str(user.get("username") or "").strip()[:120],
        "avatar": str(user.get("avatar") or "").strip()[:500],
        "created_at": int(link.get("create_at") or 0),
        "url": post_url,
        "image_count": image_count,
    }
    fields = extract_prompt_fields(content_text)
    return {
        "post": post,
        "positive": fields["positive"],
        "negative": fields["negative"],
        "method": fields["method"],
        "content_length": len(content_text),
        "image_count": image_count,
    }


# --------------------------------------------------------------------------
# 持久化浏览器服务（单个工作线程，Playwright 同步 API 全在里面跑）
# --------------------------------------------------------------------------

def _search_text(raw: Any, limit: int = 600) -> str:
    text = html.unescape(str(raw or ""))
    text = _strip_html_markup(text)
    return re.sub(r"\s+", " ", text).strip()[:limit]


def parse_search_items(data: dict[str, Any]) -> list[dict[str, Any]]:
    """解析小黑盒搜索接口 `/bbs/app/api/general/search/v1` 里的 link 帖子。"""
    result = data.get("result") if isinstance(data, dict) else None
    if not isinstance(result, dict):
        return []
    items = result.get("items")
    if not isinstance(items, list):
        return []
    out: list[dict[str, Any]] = []
    for item in items[:200]:
        if not isinstance(item, dict) or item.get("type") != "link":
            continue
        info = item.get("info")
        if not isinstance(info, dict):
            continue
        link_id = str(info.get("linkid") or "").strip()
        if not _POST_ID_RE.fullmatch(link_id):
            continue
        title = _search_text(info.get("title"), 300)
        description = _search_text(info.get("description"), 600)
        topics: list[str] = []
        raw_topics = info.get("topics")
        if isinstance(raw_topics, list):
            for topic in raw_topics[:8]:
                if isinstance(topic, dict):
                    name = _search_text(topic.get("name"), 40)
                    if name:
                        topics.append(name)
        user = info.get("user") if isinstance(info.get("user"), dict) else {}
        author = _search_text(user.get("username"), 80)
        try:
            created_at = int(info.get("create_at") or 0)
        except (TypeError, ValueError):
            created_at = 0
        imgs = info.get("imgs") if isinstance(info.get("imgs"), list) else info.get("thumbs")
        image_count = len(imgs) if isinstance(imgs, list) else 0
        out.append({
            "id": link_id,
            "title": title,
            "description": description,
            "author": author,
            "created_at": created_at,
            "topics": topics,
            "image_count": min(image_count, 99),
            "url": normalize_post_url(link_id),
        })
    return out


def is_ai_prompt_post(post: dict[str, Any]) -> bool:
    """只保留和 AI 生图提示词相关的帖子，过滤普通 AI 闲聊/新闻。"""
    title = str(post.get("title") or "")
    desc = str(post.get("description") or "")
    topics = " ".join(str(item) for item in (post.get("topics") or [])[:8])
    text = f"{title}\n{desc}"
    scope = f"{text}\n{topics}"
    has_prompt = bool(_FEED_AI_PROMPT_RE.search(text))
    has_model = bool(_FEED_AI_MODEL_RE.search(scope))
    has_visual = bool(_FEED_VISUAL_RE.search(scope))
    if _FEED_STRONG_PROMPT_RE.search(text) and (has_visual or has_model or len(desc) >= 80):
        return True
    if has_prompt and (has_model or has_visual):
        return True
    if has_model and has_visual and len(desc) >= 60:
        return True
    return False


class XhhService:
    MAX_PENDING_TOTAL = 8
    MAX_PENDING_PER_OWNER = 2
    MAX_CONTEXTS = 4
    MAX_PROFILES = 32

    def __init__(self, data_dir: str):
        self._profiles_dir = os.path.join(data_dir, "xhh-profiles")
        self._pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="xhh")
        self._pw = None
        self._contexts: dict[str, Any] = {}
        self._login_pages: dict[str, Any] = {}
        self._qr_sessions: dict[str, dict[str, Any]] = {}
        self._feed_sessions: dict[str, dict[str, Any]] = {}
        self._closed = False
        self._queue_lock = threading.Lock()
        self._pending_total = 0
        self._pending_owner: dict[str, int] = {}
        self._rate_lock = threading.Lock()
        self._rate_events: dict[str, list[float]] = {}
        # (owner, phone) -> 最近一次成功 send_code 的时间；verify_code 必须对应一次本 owner 的发送请求
        self._code_sessions: dict[tuple[str, str], float] = {}
        atexit.register(self.close)

    # ── 调度 ──────────────────────────────────────────────────────────

    def _release_pending(self, owner: str) -> None:
        with self._queue_lock:
            self._pending_total = max(0, self._pending_total - 1)
            left = self._pending_owner.get(owner, 0) - 1
            if left > 0:
                self._pending_owner[owner] = left
            else:
                self._pending_owner.pop(owner, None)

    def _submit(self, owner_key: str, fn, *args, timeout: float = 40.0) -> Any:
        if self._closed:
            raise XhhError("服务已关闭", "closed", 503)
        owner = _norm_owner_key(owner_key)
        with self._queue_lock:
            if (
                self._pending_total >= self.MAX_PENDING_TOTAL
                or self._pending_owner.get(owner, 0) >= self.MAX_PENDING_PER_OWNER
            ):
                raise XhhError("小黑盒服务繁忙，请稍后重试", "busy", 429)
            self._pending_total += 1
            self._pending_owner[owner] = self._pending_owner.get(owner, 0) + 1
        released = False

        def release(_future: Any = None) -> None:
            nonlocal released
            if released:
                return
            released = True
            self._release_pending(owner)

        try:
            future = self._pool.submit(fn, *args)
        except Exception:
            release()
            raise XhhError("小黑盒服务繁忙，请稍后重试", "busy", 503)
        future.add_done_callback(release)
        try:
            return future.result(timeout=timeout)
        except FutureTimeout:
            future.cancel()
            raise XhhError("操作超时，请稍后重试", "timeout", 504)
        except XhhError:
            raise
        except Exception as exc:  # noqa: BLE001
            raise XhhError(f"小黑盒操作失败：{_short_err(exc)}", "internal", 500)

    def _rate_hit(self, keys: list[str], limit: int, window: float) -> None:
        now = time.time()
        with self._rate_lock:
            for key in keys:
                fresh = [stamp for stamp in self._rate_events.get(key, []) if now - stamp < window]
                if fresh:
                    self._rate_events[key] = fresh
                else:
                    self._rate_events.pop(key, None)
                if len(fresh) >= limit:
                    raise XhhError("操作太频繁，请稍后再试", "rate_limited", 429)
            for key in keys:
                self._rate_events.setdefault(key, []).append(now)

    def _rate_clear(self, keys: list[str]) -> None:
        with self._rate_lock:
            for key in keys:
                self._rate_events.pop(key, None)

    # 每个 owner 的浏览器操作限速：单线程 worker + 全局 8 个排队位，
    # 没有 owner 级配额时一个（或几个）账号就能用 extract/qr 把队列长期占满。
    def status(self, owner_key: str) -> bool:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"status:owner:{owner}"], 30, 600.0)
        return bool(self._submit(owner, self._status_worker, owner, timeout=25.0))

    def extract(self, owner_key: str, raw_input: str) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        url = parse_post_input(raw_input)
        self._rate_hit([f"extract:owner:{owner}"], 20, 600.0)
        return self._submit(owner, self._extract_worker, owner, url, timeout=55.0)

    def feed(self, owner_key: str, cursor: str = "", limit: int = 12) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"feed:owner:{owner}"], 120, 600.0)
        return self._submit(
            owner, self._feed_worker, owner, str(cursor or ""), int(limit or 12), timeout=32.0
        )

    def qr_start(self, owner_key: str, force: bool = False) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"qr:owner:{owner}"], 10, 600.0)
        return self._submit(owner, self._qr_start_worker, owner, bool(force), timeout=45.0)

    def qr_poll(self, owner_key: str, qr_id: str) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"qr-poll:owner:{owner}"], 180, 600.0)
        return self._submit(owner, self._qr_poll_worker, owner, qr_id, timeout=20.0)

    def send_code(self, owner_key: str, phone: str, force: bool = False) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        phone = self._normalize_phone(phone)
        return self._submit(owner, self._send_code_worker, owner, phone, bool(force), timeout=45.0)

    def verify_code(self, owner_key: str, phone: str, code: str, force: bool = False) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        phone = self._normalize_phone(phone)
        result = self._submit(
            owner, self._verify_code_worker, owner, phone, code, bool(force), timeout=45.0
        )
        # 只有真正用本次手机号+验证码登录成功才清当前 owner 自己的计数。
        if result.get("fresh_login"):
            self._rate_clear([f"verify:owner:{owner}", f"verify:phone:{owner}:{phone}"])
        return result

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        try:
            self._pool.submit(self._close_worker).result(timeout=8.0)
        except Exception:
            pass
        try:
            self._pool.shutdown(wait=False, cancel_futures=True)
        except Exception:
            pass

    # ── 浏览器上下文 ──────────────────────────────────────────────────

    @staticmethod
    def profile_id(owner_key: str) -> str:
        # owner_key 来自会话/设备身份（如 acct:<id>），不直接用客户端传入的字符串当目录名
        return hashlib.sha1(_norm_owner_key(owner_key).encode("utf-8")).hexdigest()[:20]

    _profile_id = profile_id

    def _profile_dir(self, owner_key: str) -> str:
        return os.path.join(self._profiles_dir, self.profile_id(owner_key))

    def _remove_profile_dir(self, owner_key: str) -> None:
        path = self._profile_dir(owner_key)
        try:
            root = os.path.realpath(self._profiles_dir)
            target = os.path.realpath(path)
            if os.path.commonpath([root, target]) != root or target == root:
                return
            if os.path.isdir(target):
                shutil.rmtree(target, ignore_errors=True)
        except (OSError, ValueError):
            pass

    def _forget_worker(self, owner_key: str) -> None:
        """彻底注销某个 owner 的小黑盒登录态：关上下文和登录页，并删掉持久化 profile。"""
        for key in [key for key in self._code_sessions if key[0] == owner_key]:
            self._code_sessions.pop(key, None)
        try:
            self._close_login_page(owner_key)
        except Exception:
            pass
        try:
            self._close_feed_page(owner_key)
        except Exception:
            pass
        ctx = self._contexts.pop(owner_key, None)
        if ctx is not None:
            try:
                ctx.close()
            except Exception:
                pass
        self._remove_profile_dir(owner_key)

    def forget(self, owner_key: str) -> None:
        """账号改密/禁用/角色变化/删除，或设备被撤销/删除时调用。"""
        if not str(owner_key or "").strip():
            return
        owner = _norm_owner_key(owner_key)
        if self._closed:
            self._remove_profile_dir(owner)
            return
        try:
            future = self._pool.submit(self._forget_worker, owner)
            future.result(timeout=8.0)
        except Exception:  # noqa: BLE001 - 清理失败也尽量把磁盘目录删掉
            self._remove_profile_dir(owner)

    def _ensure_pw(self):
        if self._pw is not None:
            return self._pw
        try:
            from playwright.sync_api import sync_playwright
        except Exception as exc:  # noqa: BLE001
            raise XhhError(
                "服务端未安装 playwright，请先运行 pip install playwright",
                "no_playwright",
                503,
            ) from exc
        try:
            self._pw = sync_playwright().start()
        except Exception as exc:  # noqa: BLE001
            raise XhhError(f"启动 Playwright 失败：{_short_err(exc)}", "browser", 503) from exc
        return self._pw

    def _launch_args(self) -> list[str]:
        # 本机若开着系统代理（如 Clash），Chromium 访问 www.xiaoheihe.cn 会被代理重置；
        # 默认不走系统代理，需要代理时用环境变量显式打开。
        args = ["--disable-blink-features=AutomationControlled"]
        if os.environ.get("XHH_USE_SYSTEM_PROXY") != "1":
            args.append("--no-proxy-server")
        return args

    def _evict_contexts_for(self, owner_key: str) -> None:
        while len(self._contexts) >= self.MAX_CONTEXTS:
            oldest = next((key for key in self._contexts if key != owner_key), None)
            if oldest is None:
                break
            ctx = self._contexts.pop(oldest, None)
            try:
                self._close_login_page(oldest)
            except Exception:
                pass
            try:
                self._close_feed_page(oldest)
            except Exception:
                pass
            if ctx is not None:
                try:
                    ctx.close()
                except Exception:
                    pass

    def _prune_profiles(self) -> None:
        try:
            if not os.path.isdir(self._profiles_dir):
                return
            active = {self.profile_id(key) for key in self._contexts}
            entries = []
            for name in os.listdir(self._profiles_dir):
                full = os.path.join(self._profiles_dir, name)
                if not os.path.isdir(full) or name in active:
                    continue
                try:
                    entries.append((os.path.getmtime(full), full))
                except OSError:
                    continue
            total = len(os.listdir(self._profiles_dir))
            overflow = total - self.MAX_PROFILES
            if overflow <= 0:
                return
            for _mtime, full in sorted(entries)[:overflow]:
                shutil.rmtree(full, ignore_errors=True)
        except OSError:
            pass

    def _register_context(self, owner_key: str, ctx: Any) -> Any:
        try:
            _install_xhh_request_guard(ctx)
        except Exception:
            try:
                ctx.close()
            except Exception:
                pass
            raise
        self._evict_contexts_for(owner_key)
        self._contexts[owner_key] = ctx
        self._prune_profiles()
        return ctx

    def _ensure_context(self, owner_key: str):
        ctx = self._contexts.get(owner_key)
        if ctx is not None:
            try:
                ctx.cookies()
                return ctx
            except Exception:
                self._contexts.pop(owner_key, None)
                self._login_pages.pop(owner_key, None)
                self._feed_sessions.pop(owner_key, None)
        pw = self._ensure_pw()
        profile_dir = self._profile_dir(owner_key)
        os.makedirs(profile_dir, exist_ok=True)
        last_error: Exception | None = None
        for channel in ("msedge", "chrome"):
            try:
                ctx = pw.chromium.launch_persistent_context(
                    profile_dir,
                    channel=channel,
                    headless=True,
                    args=self._launch_args(),
                    service_workers="block",
                    viewport={"width": 1280, "height": 900},
                    device_scale_factor=2,
                    locale="zh-CN",
                )
                return self._register_context(owner_key, ctx)
            except Exception as exc:  # noqa: BLE001
                last_error = exc
        try:
            ctx = pw.chromium.launch_persistent_context(
                profile_dir,
                headless=True,
                args=self._launch_args(),
                service_workers="block",
                viewport={"width": 1280, "height": 900},
                locale="zh-CN",
            )
            return self._register_context(owner_key, ctx)
        except Exception as exc:  # noqa: BLE001
            last_error = exc if last_error is None else last_error
        raise XhhError(
            f"找不到可用浏览器（Edge / Chrome），无法读取小黑盒：{_short_err(last_error or '')}",
            "browser",
            503,
        )

    @staticmethod
    def _is_logged_in(ctx: Any) -> bool:
        try:
            cookies = ctx.cookies()
        except Exception:
            return False
        for cookie in cookies:
            name = str(cookie.get("name") or "").lower()
            if name in ("pkey", "user_pkey", "heybox_id") and str(cookie.get("value") or "").strip():
                return True
        return False

    def _close_login_page(self, owner_key: str) -> None:
        page = self._login_pages.pop(owner_key, None)
        if page is not None:
            try:
                page.close()
            except Exception:
                pass
        self._qr_sessions.pop(owner_key, None)

    def _close_feed_page(self, owner_key: str) -> None:
        session = self._feed_sessions.pop(owner_key, None)
        if isinstance(session, dict):
            page = session.get("page")
            if page is not None:
                try:
                    page.close()
                except Exception:
                    pass

    # ── 各操作（都在工作线程里执行） ──────────────────────────────────

    def _status_worker(self, owner_key: str) -> bool:
        ctx = self._contexts.get(owner_key)
        if ctx is not None:
            return self._is_logged_in(ctx)
        # 没缓存上下文时：没有配置目录 → 肯定没登录过，不用启动浏览器
        if not os.path.isdir(self._profile_dir(owner_key)):
            return False
        # 有历史配置目录（可能登录过）：启动一下检查 Cookie 是否还有效
        try:
            ctx = self._ensure_context(owner_key)
            return self._is_logged_in(ctx)
        except XhhError:
            return False

    def _extract_worker(self, owner_key: str, url: str) -> dict[str, Any]:
        ctx = self._ensure_context(owner_key)
        page = ctx.new_page()
        captured: list[tuple[int, str]] = []

        def on_response(resp: Any) -> None:
            try:
                if not _allowed_xhh_url(resp.url):
                    return
                if "/bbs/app/link/tree" not in resp.url or len(captured) >= 4:
                    return
                headers = resp.headers if isinstance(resp.headers, dict) else {}
                try:
                    declared = int(headers.get("content-length") or 0)
                except (TypeError, ValueError):
                    declared = 0
                if declared > MAX_RESPONSE_CHARS:
                    return
                body = resp.text()
                if len(body) > MAX_RESPONSE_CHARS:
                    return
                captured.append((int(resp.status), body))
            except Exception:
                pass

        page.on("response", on_response)
        try:
            try:
                page.goto(url, wait_until="domcontentloaded", timeout=20000)
            except Exception as exc:  # noqa: BLE001
                # 页面脚本还没发请求时偶发连接关闭，重试一次
                if "ERR_CONNECTION_CLOSED" in str(exc) or "ERR_ABORTED" in str(exc):
                    try:
                        page.goto(url, wait_until="domcontentloaded", timeout=15000)
                    except Exception:
                        pass
                else:
                    raise XhhError(f"打开帖子失败：{_short_err(exc)}", "extract_failed", 502)
            deadline = time.time() + 15.0
            while time.time() < deadline and not captured:
                try:
                    page.wait_for_timeout(250)
                except Exception:
                    break
            if not captured:
                # 没截到接口：页面可能要求登录/验证或改版
                raise XhhError("没有读到帖子内容，请稍后重试或先登录小黑盒", "extract_failed", 502)

            last_err: XhhError | None = None
            for _status, body in captured:
                try:
                    data = json.loads(body or "{}")
                except ValueError:
                    continue
                try:
                    return parse_tree_payload(data, url)
                except XhhError as exc:
                    last_err = exc
                    # 登录/验证类错误记下来，继续看看有没有正常响应；都没有再报
                    if exc.code == "need_login":
                        break
            raise last_err or XhhError("没有读到帖子内容", "extract_failed", 502)
        finally:
            try:
                page.close()
            except Exception:
                pass

    def _feed_open_query(self, owner_key: str, ctx: Any, session: dict[str, Any], query_index: int) -> None:
        old_page = session.get("page")
        if old_page is not None:
            try:
                old_page.close()
            except Exception:
                pass
        session["page"] = None
        captured: list[dict[str, Any]] = []
        session["captured"] = captured
        session["harvest_index"] = 0
        session["query_index"] = int(query_index) % len(FEED_QUERIES)
        query = FEED_QUERIES[session["query_index"]]
        page = ctx.new_page()
        session["page"] = page

        def on_response(resp: Any) -> None:
            try:
                if resp.status != 200 or _SEARCH_API_MARK not in resp.url or not _allowed_xhh_url(resp.url):
                    return
                if len(captured) >= 40:
                    return
                headers = resp.headers if isinstance(resp.headers, dict) else {}
                try:
                    declared = int(headers.get("content-length") or 0)
                except (TypeError, ValueError):
                    declared = 0
                if declared > MAX_RESPONSE_CHARS:
                    return
                body = resp.text()
                if len(body) > MAX_RESPONSE_CHARS:
                    return
                data = json.loads(body)
                if isinstance(data, dict):
                    captured.append(data)
            except Exception:
                pass

        page.on("response", on_response)
        url = _SEARCH_PAGE_URL.format(query=quote(query))
        try:
            try:
                page.goto(url, wait_until="domcontentloaded", timeout=20000)
            except Exception as exc:  # noqa: BLE001
                if "ERR_CONNECTION_CLOSED" in str(exc) or "ERR_ABORTED" in str(exc):
                    try:
                        page.goto(url, wait_until="domcontentloaded", timeout=15000)
                    except Exception:
                        pass
                else:
                    raise XhhError(f"打开小黑盒推荐失败：{_short_err(exc)}", "feed_failed", 502) from exc
            deadline = time.time() + 12.0
            while time.time() < deadline and not captured:
                try:
                    page.wait_for_timeout(200)
                except Exception:
                    break
            if not captured:
                raise XhhError("没有读到小黑盒推荐内容，请稍后重试", "feed_failed", 502)
            self._feed_harvest(session)
        except XhhError:
            raise
        except Exception as exc:  # noqa: BLE001
            raise XhhError(f"读取小黑盒推荐失败：{_short_err(exc)}", "feed_failed", 502) from exc

    def _feed_harvest(self, session: dict[str, Any]) -> int:
        captured = session.get("captured") or []
        start = int(session.get("harvest_index") or 0)
        if start >= len(captured):
            return 0
        added = 0
        raw_seen: set[str] = session["raw_seen"]
        buffer: list[dict[str, Any]] = session["buffer"]
        for data in captured[start:]:
            for post in parse_search_items(data):
                post_id = str(post.get("id") or "")
                if not post_id or post_id in raw_seen:
                    continue
                raw_seen.add(post_id)
                if is_ai_prompt_post(post):
                    buffer.append(post)
                    added += 1
        session["harvest_index"] = len(captured)
        return added

    def _feed_scroll(self, session: dict[str, Any]) -> tuple[int, bool]:
        page = session.get("page")
        if page is None:
            return 0, False
        captured = session.get("captured") or []
        before = len(captured)
        try:
            page.mouse.wheel(0, 5200)
        except Exception:
            try:
                page.evaluate("window.scrollTo(0, document.body.scrollHeight)")
            except Exception:
                pass
        deadline = time.time() + 5.0
        while time.time() < deadline and len(captured) <= before:
            try:
                page.wait_for_timeout(200)
            except Exception:
                break
        added = self._feed_harvest(session)
        return added, len(captured) > before

    def _feed_worker(self, owner_key: str, cursor: str, limit: int) -> dict[str, Any]:
        ctx = self._ensure_context(owner_key)
        if not self._is_logged_in(ctx):
            self._close_feed_page(owner_key)
            raise XhhError("需要先登录小黑盒", "need_login", 401)
        try:
            wanted = max(4, min(int(limit or 12), 30))
        except (TypeError, ValueError):
            wanted = 12
        session = self._feed_sessions.get(owner_key)
        if not str(cursor or "").strip() or not isinstance(session, dict) or session.get("token") != cursor:
            self._close_feed_page(owner_key)
            session = {
                "token": uuid.uuid4().hex[:12],
                "buffer": [],
                "raw_seen": set(),
                "captured": [],
                "harvest_index": 0,
                "page": None,
                "query_index": 0,
                "no_progress": 0,
            }
            self._feed_sessions[owner_key] = session
            try:
                self._feed_open_query(owner_key, ctx, session, 0)
            except Exception:
                self._close_feed_page(owner_key)
                raise
        elif session.get("page") is None:
            self._feed_open_query(owner_key, ctx, session, int(session.get("query_index") or 0))

        out: list[dict[str, Any]] = []
        deadline = time.time() + max(8.0, min(18.0, 5.0 + wanted * 0.4))
        while len(out) < wanted and time.time() < deadline:
            while session["buffer"] and len(out) < wanted:
                out.append(session["buffer"].pop(0))
            if len(out) >= wanted:
                break
            added, got_response = self._feed_scroll(session)
            if added > 0:
                session["no_progress"] = 0
                continue
            session["no_progress"] = int(session.get("no_progress") or 0) + 1
            threshold = 2 if not got_response else 3
            if int(session["no_progress"]) >= threshold:
                next_index = (int(session.get("query_index") or 0) + 1) % len(FEED_QUERIES)
                if next_index == 0:
                    # 所有关键词都轮完一遍后清空去重集合，继续下一轮推荐流。
                    session["raw_seen"].clear()
                self._feed_open_query(owner_key, ctx, session, next_index)
                session["no_progress"] = 0
        return {"posts": out, "cursor": session["token"], "has_more": True}

    def _open_login_modal(self, owner_key: str, ctx: Any):
        page = self._login_pages.get(owner_key)
        if page is not None:
            try:
                if not page.is_closed():
                    panel = page.locator(".website-login__panel")
                    if panel.count() > 0 and panel.first.is_visible():
                        return page
                    # 页面还在但没有弹窗：重新点登录
                    btn = page.locator(".login-btn")
                    if btn.count() > 0 and btn.first.is_visible():
                        btn.first.click(timeout=5000)
                        page.locator(".website-login__panel").first.wait_for(state="visible", timeout=12000)
                        return page
            except Exception:
                pass
            self._close_login_page(owner_key)
        page = ctx.new_page()
        self._login_pages[owner_key] = page
        try:
            page.goto("https://www.xiaoheihe.cn/", wait_until="domcontentloaded", timeout=30000)
            btn = page.locator(".login-btn")
            btn.first.wait_for(state="visible", timeout=15000)
            btn.first.click(timeout=5000)
            page.locator(".website-login__panel").first.wait_for(state="visible", timeout=15000)
            return page
        except Exception as exc:  # noqa: BLE001
            self._close_login_page(owner_key)
            raise XhhError(f"打开小黑盒登录页失败：{_short_err(exc)}", "login_failed", 502) from exc

    def _qr_start_worker(self, owner_key: str, force: bool = False) -> dict[str, Any]:
        ctx = self._ensure_context(owner_key)
        self._close_login_page(owner_key)
        if force:
            # 切换账号：清掉当前小黑盒登录态，重新出二维码
            try:
                ctx.clear_cookies()
            except Exception:
                pass
        elif self._is_logged_in(ctx):
            return {"logged_in": True}
        try:
            page = ctx.new_page()
            self._login_pages[owner_key] = page
            page.goto("https://www.xiaoheihe.cn/", wait_until="domcontentloaded", timeout=30000)
            btn = page.locator(".login-btn")
            btn.first.wait_for(state="visible", timeout=15000)
            btn.first.click(timeout=5000)
            page.locator(".website-login__qr-canvas").first.wait_for(state="visible", timeout=15000)
            data_url = ""
            deadline = time.time() + 12.0
            while time.time() < deadline:
                info = page.evaluate(
                    "() => { const c = document.querySelector('.website-login__qr-canvas');"
                    " if (!c) return {url: '', dark: 0};"
                    " const url = c.toDataURL('image/png');"
                    " let dark = 0;"
                    " try { const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;"
                    " for (let i = 0; i < d.length; i += 4) {"
                    " if (d[i + 3] > 10 && d[i] < 100) dark++; } } catch (e) {}"
                    " return {url, dark}; }"
                ) or {}
                candidate = str(info.get("url") or "")
                if candidate.startswith("data:image/png;base64,") and int(info.get("dark") or 0) > 200:
                    data_url = candidate
                    break
                page.wait_for_timeout(250)
            if not data_url.startswith("data:image/png;base64,"):
                raise XhhError("获取小黑盒登录二维码失败，请重试", "qr_failed", 502)
            qr_id = uuid.uuid4().hex
            self._qr_sessions[owner_key] = {"id": qr_id, "started": time.time()}
            return {"logged_in": False, "image": data_url, "qr_id": qr_id, "expires_in": 120}
        except XhhError:
            self._close_login_page(owner_key)
            raise
        except Exception as exc:  # noqa: BLE001
            self._close_login_page(owner_key)
            raise XhhError(f"获取登录二维码失败：{_short_err(exc)}", "qr_failed", 502) from exc

    def _qr_poll_worker(self, owner_key: str, qr_id: str) -> dict[str, Any]:
        session = self._qr_sessions.get(owner_key)
        if not session or session.get("id") != qr_id:
            return {"status": "expired"}
        ctx = self._contexts.get(owner_key)
        if ctx is not None and self._is_logged_in(ctx):
            self._close_login_page(owner_key)
            return {"status": "confirmed"}
        page = self._login_pages.get(owner_key)
        if page is None:
            return {"status": "expired"}
        try:
            if page.is_closed():
                return {"status": "error", "error": "登录页面已关闭"}
        except Exception:
            return {"status": "error", "error": "登录页面不可用"}
        status = "waiting"
        try:
            overlay = page.locator(".website-login__qr-overlay-title")
            if overlay.count() > 0 and overlay.first.is_visible():
                text = (overlay.first.inner_text() or "").strip()
                if "扫描成功" in text:
                    status = "scanned"
                elif "失效" in text:
                    status = "expired"
                elif "取消" in text:
                    status = "cancelled"
                elif "失败" in text:
                    status = "error"
                elif "登录成功" in text:
                    status = "confirmed"
        except Exception:
            pass
        if status == "confirmed":
            self._close_login_page(owner_key)
            return {"status": "confirmed"}
        if time.time() - float(session.get("started") or 0) > 125 and status in ("waiting", "scanned"):
            status = "expired"
        if status in ("expired", "cancelled", "error"):
            self._close_login_page(owner_key)
        out = {"status": status}
        if status == "error":
            out["error"] = "二维码加载失败，请刷新重试"
        return out

    @staticmethod
    def _normalize_phone(phone: str) -> str:
        digits = re.sub(r"\D", "", phone or "")
        if len(digits) == 13 and digits.startswith("86"):
            digits = digits[2:]
        if not re.fullmatch(r"1\d{10}", digits):
            raise XhhError("请输入正确的手机号", "bad_input", 400)
        return digits

    @staticmethod
    def _api_error(data: dict[str, Any], fallback: str) -> str:
        if not isinstance(data, dict):
            return fallback
        for key in ("msg", "message", "error_msg"):
            msg = data.get(key)
            if isinstance(msg, str) and msg.strip():
                return msg.strip()[:120]
        err = data.get("error")
        if isinstance(err, str) and err.strip():
            return err.strip()[:120]
        if isinstance(err, dict):
            for key in ("message", "msg"):
                msg = err.get(key)
                if isinstance(msg, str) and msg.strip():
                    return msg.strip()[:120]
        result = data.get("result")
        if isinstance(result, dict):
            for key in ("error_msg", "msg", "message"):
                msg = result.get(key)
                if isinstance(msg, str) and msg.strip():
                    return msg.strip()[:120]
        return fallback

    def _login_page_for_phone(self, owner_key: str, ctx: Any):
        page = self._open_login_modal(owner_key, ctx)
        try:
            tab = page.locator(".website-login__tab", has_text="验证码登录")
            if tab.count() > 0:
                cls = tab.first.get_attribute("class") or ""
                if "is-active" not in cls:
                    tab.first.click(timeout=4000)
            # 勾选用户协议（没勾会导致按钮点击无反应/提示）
            choose = page.locator(".website-login__agreement-choose")
            if choose.count() > 0:
                checked = (choose.first.get_attribute("aria-checked") or "").lower() == "true"
                if not checked:
                    page.locator(".website-login__agreement").first.click(timeout=4000)
            return page
        except Exception as exc:  # noqa: BLE001
            raise XhhError(f"登录页面操作失败：{_short_err(exc)}", "login_failed", 502) from exc

    def _send_code_worker(self, owner_key: str, phone: str, force: bool = False) -> dict[str, Any]:
        phone = self._normalize_phone(phone)
        ctx = self._ensure_context(owner_key)
        if force and self._is_logged_in(ctx):
            self._close_login_page(owner_key)
            try:
                ctx.clear_cookies()
            except Exception:
                pass
        if self._is_logged_in(ctx):
            self._close_login_page(owner_key)
            return {"logged_in": True, "remain_seconds": 0, "message": "已登录"}
        # 限速放在确认「当前 owner 尚未登录」之后，且手机号桶带上 owner 维度，
        # 别的账号无法消耗/占满目标手机号的发送额度。
        self._rate_hit(
            [f"send:owner:{owner_key}", f"send:phone:{owner_key}:{phone}"], 3, 600.0
        )
        page = self._login_page_for_phone(owner_key, ctx)
        try:
            phone_input = page.locator(".website-login__input[placeholder='请输入手机号码']")
            phone_input.first.click(timeout=4000)
            phone_input.first.fill(phone)
            with page.expect_response(lambda r: "/account/get_login_code" in r.url, timeout=18000) as info:
                page.locator(".website-login__code-button").first.click(timeout=5000)
            resp = info.value
            try:
                data = json.loads(resp.text() or "{}")
            except ValueError:
                data = {}
            if str(data.get("status") or "").lower() == "ok":
                result = data.get("result") if isinstance(data.get("result"), dict) else {}
                remain = result.get("remainSeconds", result.get("remain_seconds", 60))
                try:
                    remain = max(1, min(300, int(remain)))
                except (TypeError, ValueError):
                    remain = 60
                # 绑定本次「owner + 手机号」的验证码会话：verify_code 必须由同一个 owner 先成功发送过验证码
                self._code_sessions[(owner_key, phone)] = time.time()
                return {"logged_in": False, "remain_seconds": remain, "message": "验证码已发送"}
            raise XhhError(self._api_error(data, "验证码发送失败，请稍后重试或改用扫码登录"), "login_failed", 400)
        except XhhError:
            raise
        except Exception as exc:  # noqa: BLE001
            raise XhhError(
                f"发送验证码失败：{_short_err(exc) or '请稍后重试或改用扫码登录'}",
                "login_failed",
                502,
            ) from exc

    def _verify_code_worker(self, owner_key: str, phone: str, code: str, force: bool = False) -> dict[str, Any]:
        phone = self._normalize_phone(phone)
        code = re.sub(r"\D", "", code or "")
        if not re.fullmatch(r"\d{4,6}", code):
            raise XhhError("请输入验证码", "bad_input", 400)
        ctx = self._ensure_context(owner_key)
        if force and self._is_logged_in(ctx):
            self._close_login_page(owner_key)
            try:
                ctx.clear_cookies()
            except Exception:
                pass
        if self._is_logged_in(ctx):
            self._close_login_page(owner_key)
            return {"logged_in": True, "fresh_login": False, "message": "已登录"}
        # 必须由同一个 owner 最近成功请求过该手机号的验证码，防止别的账号直接拿手机号刷校验。
        sent_at = self._code_sessions.get((owner_key, phone), 0.0)
        if time.time() - sent_at > 600.0:
            self._code_sessions.pop((owner_key, phone), None)
            raise XhhError("请先获取验证码", "login_failed", 400)
        # 只按 owner 维度限速：跨 owner 的共享手机号桶会被任意账号故意打满，
        # 从而把受害者自己的验证码登录锁死 10 分钟（DoS），不能作为硬拦截。
        self._rate_hit(
            [
                f"verify:owner:{owner_key}",
                f"verify:phone:{owner_key}:{phone}",
            ],
            5,
            600.0,
        )
        page = self._login_page_for_phone(owner_key, ctx)
        try:
            phone_input = page.locator(".website-login__input[placeholder='请输入手机号码']")
            phone_input.first.click(timeout=4000)
            phone_input.first.fill(phone)
            code_input = page.locator(".website-login__input[placeholder='请输入验证码']")
            code_input.first.click(timeout=4000)
            code_input.first.fill(code)
            with page.expect_response(lambda r: "/account/login_code" in r.url, timeout=20000) as info:
                page.locator(".website-login__submit").first.click(timeout=5000)
            resp = info.value
            try:
                data = json.loads(resp.text() or "{}")
            except ValueError:
                data = {}
            status = str(data.get("status") or "").lower()
            result = data.get("result") if isinstance(data.get("result"), dict) else {}
            if status == "ok" and not result.get("error_code") and not result.get("error_msg"):
                # 成功后 Cookie 可能稍后才写入，轮询确认
                deadline = time.time() + 6.0
                while time.time() < deadline:
                    if self._is_logged_in(ctx):
                        break
                    try:
                        page.wait_for_timeout(250)
                    except Exception:
                        break
                if self._is_logged_in(ctx):
                    self._close_login_page(owner_key)
                    self._code_sessions.pop((owner_key, phone), None)
                    return {"logged_in": True, "fresh_login": True, "message": "登录成功"}
                raise XhhError("登录响应异常，请重试或改用扫码登录", "login_failed", 502)
            msg = self._api_error(data, "验证码登录失败")
            if "2fa" in json.dumps(data, ensure_ascii=False).lower() or "谷歌" in msg:
                msg = "该账号需要谷歌验证，请改用扫码登录"
            raise XhhError(msg, "login_failed", 400)
        except XhhError:
            raise
        except Exception as exc:  # noqa: BLE001
            raise XhhError(f"验证码登录失败：{_short_err(exc)}", "login_failed", 502) from exc

    def _close_worker(self) -> None:
        for key in list(self._login_pages):
            try:
                self._close_login_page(key)
            except Exception:
                pass
        for key in list(self._feed_sessions):
            try:
                self._close_feed_page(key)
            except Exception:
                pass
        for ctx in list(self._contexts.values()):
            try:
                ctx.close()
            except Exception:
                pass
        self._contexts.clear()
        if self._pw is not None:
            try:
                self._pw.stop()
            except Exception:
                pass
            self._pw = None
