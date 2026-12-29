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
import logging
import os
import re
import shutil
import sys
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from concurrent.futures import TimeoutError as FutureTimeout
from typing import Any
from urllib.parse import parse_qs, parse_qsl, quote, urlencode, urlsplit, urlunsplit

LOGGER = logging.getLogger("comfyui-workbench.xhh")

MAX_INPUT = 4000
MAX_PROMPT = 8000
# 解析上限：帖子正文/接口响应来自外部站点，必须限量后再做 HTML/正则/分词扫描，
# 否则超长正文会把单线程 Playwright worker 长时间占住（其他账号全部排队）。
MAX_RESPONSE_CHARS = 512_000
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
MAX_CAPTURED_RESPONSES = 12
MAX_CAPTURED_CHARS = 2 * 1024 * 1024
MAX_RAW_HTML = 100_000
MAX_PROMPT_TEXT = 32_000
MAX_LINE_CHARS = 8_000
MAX_LINES = 2_000

# 小黑盒提示词推荐流：按这些关键词轮换搜索并只筛出 AI 生图提示词相关帖子。
FEED_QUERIES: tuple[str, ...] = (
    "AI提示词",
    "AI生图 提示词",
    "AI绘画 提示词",
    "正向提示词",
    "负面提示词",
    "豆包 生图 提示词",
    "GPT 生图 提示词",
    "人像 提示词",
    "AI写真 提示词",
    "Midjourney 提示词",
    "Stable Diffusion 提示词",
    "AI绘画",
)
_SEARCH_PAGE_URL = "https://www.xiaoheihe.cn/app/search/list?q={query}"
_SEARCH_API_MARK = "/bbs/app/api/general/search/v1"

# 搜索接口会按关键词宽松召回：除了真正的生图提示词，还会混入 AI 聊天/写作/编程/视频/工具推荐等帖子。
# 这里先判断“图片生成语境”，再用“提示词结构 + 视觉描述密度”判断是否真的在分享生图提示词，
# 最后排除明确的非生图任务/视频/广告导流/求词帖，避免只靠一个“提示词”关键词就放行。
_FEED_IMAGE_CONTEXT_RE = re.compile(
    r"AI\s*生图|Ai\s*生图|ai生图|(?:AI|Ai|ai)\s*绘(?:画|图)|AI\s*画图|AI\s*图像|AI\s*图片|"
    r"文生图|图生图|生图模型|绘图模型|出图|跑图|炼丹|"
    r"(?:图片|图像|画面)生成|生成(?:图片|图像)|"
    r"GPT\s*生图|ChatGPT\s*Image|豆包\s*(?:生图|画图|绘图|图片生成)|即梦\s*(?:生图|画图|绘图|图片生成)|"
    r"AI\s*写真|AI\s*人像|AI\s*头像|AI\s*壁纸|AI\s*插画|"
    r"(?<![A-Za-z0-9])(?:Midjourney|MJ|Stable\s*Diffusion|SDXL|SD(?:1\.5|2\.\d|3(?:\.\d)?)?|"
    r"Flux|ComfyUI|Fooocus|NovelAI|NAI|DALL.?E|Nano\s*Banana|Seedream|Ideogram|Leonardo|Liblib|"
    r"Krea2?|Qwen.?Image|GPT.?Image|Image\s*2(?:\.\d)?)(?![A-Za-z0-9])|"
    r"通义万相|文心一格",
    re.I,
)
_FEED_PROMPT_FORMAT_RE = re.compile(
    r"(?:正向|负向|反向|负面|正面)\s*(?:主|完整)?\s*(?:提示词|词|prompt)|"
    r"(?:正|负)(?:prompt|词)|"
    r"positive\s*prompt|negative\s*prompt|(?<![A-Za-z0-9])(?:pos|neg)\s*prompt|"
    r"(?:完整|通用|中文|英文|主|核心|生图|绘图|绘画|图像生成|图片生成)\s*(?:提示词|prompt)|"
    r"(?:主)?提示词\s*[:：]|prompt\s*[:：]|提示词\s*如下\s*[:：]?|"
    r"只使用提示词进行生图|唯一生图输入|本提示词作为唯一生图输入",
    re.I,
)
_FEED_PROMPT_WORD_RE = re.compile(r"提示词|提示\s*词|咒语|(?<![A-Za-z])prompt(?![A-Za-z])", re.I)
_FEED_ASK_RE = re.compile(
    r"有无|有没有|求一点|求推荐|求个|求大佬|怎么(?:写|做|用|选|弄)|如何|哪里(?:有|找)|"
    r"问下|请问|解惑|推荐(?:点|下|个|什么)|有没有什么|谁能|大佬们.{0,10}(?:吗|求|推荐)|"
    r"需要什么|想找|给我推荐|什么模型|哪个模型|哪些模型|什么软件|什么工具|什么插件|什么平台|"
    r"怎么选|好用吗|能用吗|有什么(?:推荐|好用)|求(?:推荐|分享)?(?:模型|软件|插件|工作流)|"
    r"谁(?:知道|有)|大佬.{0,8}(?:什么|吗|推荐|求)",
    re.I,
)
_FEED_NON_IMAGE_RE = re.compile(
    r"系统提示词|system\s*prompt|提示词工程|prompt\s*engineering|角色扮演|人设|回答偏好|"
    r"长期(?:记忆|偏好)|长期回答|"
    r"写(?:一)?(?:篇|段|封|个)?(?:文章|文案|小说|论文|信|周报|作文|报告)|写信|润色|改写|翻译|"
    r"去\s*AI\s*味|AI味太重|太有AI味|AI率|文风|写作|文案|学术|科研|文献|论文|课题|"
    r"代码|编程|程序员|python|javascript|typescript|前端|后端|算法|数据库|正则|sql|"
    r"codex|agent|智能体|skill|游戏开发(?!部)|做游戏|独立游戏|unity|unreal|godot|"
    r"(?:程序|软件|应用|插件|脚本|网站|前端|后端|工具)开发|开发(?:相关|教程|文档|工具)|"
    r"音效|语音|配乐|音乐|歌曲|工资条|薪资|简历|面试|表格|excel|ppt|学习计划|助教|考试|复习",
    re.I,
)
_FEED_VIDEO_RE = re.compile(
    r"(?:AI|ai)\s*视频|视频提示词|视频生成|生成视频|文生视频|图生视频|ai视频|Seedance|Kling|"
    r"可灵|即梦.{0,8}视频|视频模型|短视频(?:素材|脚本)|首尾帧|运镜|分镜脚本|视频时长",
    re.I,
)
_FEED_PROMO_RE = re.compile(
    r"资源分享|懒人包|整合包|一键包|本地部署|部署|开源提示词库|提示词库|看图查提示词|提示词包|"
    r"免费搜|网站|小程序|插件|软件|工具|客户端|机器人|bot|平台|工作流|脚本|开箱即用|导入导出",
    re.I,
)
_FEED_NEGATIVE_TERMS = (
    "AI痕迹", "塑料感", "五官畸变", "五官扭曲", "表情僵硬", "背景杂乱", "多余装饰", "强烈阴影",
    "多余手指", "多余肢体", "穿模", "过度磨皮", "过度锐化", "过曝", "欠曝", "水印", "低画质",
    "低清晰度", "低分辨率", "畸形", "扭曲", "粘连", "错位", "脱落", "反折", "泛白", "死黑",
    "网红脸", "腿脚融合", "正面露脸", "手指增生", "透光衣料", "裙摆翻起", "裁掉鞋底",
)
_FEED_NEGATIVE_PROMPT_RE = re.compile(
    "|".join(re.escape(term) for term in sorted(_FEED_NEGATIVE_TERMS, key=len, reverse=True)),
    re.I,
)
_FEED_ENGLISH_PROMPT_RE = re.compile(
    r"(?<![a-z])(?:masterpiece|best quality|high quality|highres|absurdres|photorealistic|realistic|"
    r"ultra detailed|8k|4k|hdr|selfie|portrait|close-up|full body|cowboy shot|low-light|lighting|glow|"
    r"bedroom|room|night|indoor|outdoor|pale|skin|hair|long hair|short hair|black hair|white hair|"
    r"brown hair|blonde|bangs|ponytail|braid|doll|doll-like|makeup|lip|eyes|face|camera|shot|photo|film|"
    r"cinematic|shoot|bokeh|dress|mini dress|skirt|shirt|blouse|jacket|coat|shoes|heels|stockings|"
    r"pantyhose|glasses|hat|headband|choker|ears|bunny|standing|sitting|looking at viewer|smile|blush|"
    r"pose|1girl|1boy|solo|white|black|red|blue|pink|silver|gold|strapless)(?![a-z])",
    re.I,
)

# 视觉提示词词汇表：用于衡量标题+摘要里是否包含足够密集的摄影/人物/服饰/场景/画风/负面词。
# 只用于给候选帖子打分，不要求每个词都命中；中文词按长度倒序构造，避免“背景”抢先匹配“背景杂乱”。
_FEED_VISUAL_CN_TERMS = (
    "竖版", "横版", "竖屏", "横屏", "竖幅", "横幅", "画幅", "构图", "取景", "视角", "机位", "视线", "镜头",
    "特写", "半身", "全身", "近景", "中景", "远景", "前景", "背景", "仰拍", "俯拍", "平视", "广角", "长焦",
    "微距", "鱼眼", "景深", "虚化", "对焦", "曝光", "光圈", "快门", "焦距", "光影", "光线", "自然光", "侧光",
    "逆光", "柔光", "补光", "闪光灯", "明暗", "高光", "阴影", "投影", "色调", "冷调", "暖调", "冷暖", "饱和度",
    "低饱和", "对比度", "胶片", "胶卷", "电影感", "电影级", "氛围感", "滤镜", "通透", "氛围", "高级感",
    "真实感", "质感", "肌理", "纹理", "细节", "颗粒感", "颗粒", "噪点", "人物", "女性", "男性", "少女", "少年",
    "女孩", "男孩", "女子", "男子", "模特", "角色", "主体", "五官", "鹅蛋脸", "脸型", "脸颊", "下巴", "下颌",
    "眼睛", "眼神", "瞳孔", "眼妆", "睫毛", "眉毛", "鼻子", "鼻梁", "嘴唇", "唇妆", "耳朵", "耳廓", "发型",
    "发色", "发丝", "发梢", "长发", "短发", "卷发", "直发", "刘海", "马尾", "辫子", "发髻", "盘发", "碎发",
    "鬓角", "额头", "额前", "侧脸", "正脸", "面庞", "面部", "皮肤", "肌肤", "肤色", "白皙", "身材", "曲线",
    "姿势", "坐姿", "站姿", "动作", "表情", "神情", "双手", "右手", "左手", "手指", "指尖", "手臂", "手腕",
    "双腿", "大腿", "膝盖", "小腿", "脚踝", "赤脚", "赤足", "腿脚", "锁骨", "肩线", "肩膀", "肩头", "后腰",
    "腰线", "腰胯", "髋", "身体", "身姿", "轮廓", "透视", "姿态", "体态", "遮挡", "剪影", "服装", "穿搭",
    "穿着", "身穿", "上身", "外套", "上衣", "衬衫", "衬衣", "西装", "针织", "毛衣", "夹克", "风衣", "短袖",
    "长袖", "吊带", "抹胸", "背心", "制服", "校服", "连衣裙", "短裙", "长裙", "半身裙", "裙摆", "裙腰",
    "牛仔裤", "短裤", "丝袜", "连裤袜", "长袜", "过膝袜", "运动鞋", "皮鞋", "靴子", "高跟鞋", "凉鞋", "丝巾",
    "围巾", "手套", "戒指", "手链", "项链", "耳环", "耳钉", "手表", "背包", "眼镜", "墨镜", "服饰", "饰品",
    "面料", "材质", "蕾丝", "绸缎", "皮革", "毛绒", "花瓣", "荷叶", "树叶", "枝叶", "树枝", "花朵", "草地",
    "树林", "森林", "山脉", "山谷", "湖面", "水面", "海面", "海水", "沙滩", "瀑布", "河流", "天空", "云朵",
    "夕阳", "日落", "日出", "晚霞", "夜景", "星空", "月亮", "阳光", "晨光", "灯光", "霓虹", "路灯", "窗外",
    "窗框", "窗台", "窗边", "窗帘", "门框", "墙面", "墙壁", "内壁", "地板", "地砖", "瓷砖", "台阶", "栏杆",
    "石栏", "扶手", "屋顶", "天花板", "喷泉", "树荫", "室内", "室外", "街道", "城市", "公园", "海边", "房间",
    "卧室", "客厅", "书房", "咖啡", "餐厅", "厨房", "浴室", "桌子", "桌面", "沙发", "椅子", "镜子", "镜面",
    "地毯", "笔记本", "电脑", "手机", "相框", "画框", "插画", "动漫", "二次元", "油画", "水彩", "素描", "手绘",
    "厚涂", "赛璐璐", "像素", "版画", "丝网", "渲染", "建模", "次世代", "虚幻引擎", "虚幻", "纳米", "风格",
    "画风", "海报", "壁纸", "头像", "封面", "艺术", "超写实", "写实", "逼真", "高清", "超清", "超高清", "杰作",
    "高质量", "高画质", "最佳质量", "畸形", "穿模", "多余手指", "多余肢体", "水印", "低画质", "塑料皮肤",
    "塑料感", "过度磨皮", "过度锐化", "网红脸", "背景杂乱", "五官畸变", "五官扭曲", "表情僵硬", "僵硬", "畸变",
    "扭曲", "变形", "杂乱", "粘连", "错位", "溢出", "脱落", "反折", "过曝", "欠曝", "泛白", "死黑", "AI感",
    "AI塑料感", "AI痕迹", "低清晰度", "低分辨率", "关节", "腿脚融合", "悬浮", "模糊", "失真", "暗部", "亮部",
    "正面露脸", "手指增生", "裙摆翻起", "透光衣料", "双腿粘连", "膝踝反折", "草履脱落", "多余鞋脚", "裁掉鞋底",
    "多余装饰", "强烈阴影", "照片", "摄影", "自拍", "快照", "肖像", "写生", "写真", "拍摄", "抓拍", "随拍",
    "国风", "古风", "日系", "韩系", "欧美", "赛博", "奇幻", "科幻", "复古", "清新", "唯美", "可爱", "优雅",
    "温柔", "冷艳", "清冷", "浪漫", "白色", "黑色", "红色", "蓝色", "绿色", "黄色", "粉色", "灰色", "金色",
    "银色", "紫色", "棕色", "米色", "透明", "半透明", "浅色", "深色", "渐变", "暖白", "冷灰", "灰白", "浅灰",
    "深蓝", "宝蓝",
)
_FEED_VISUAL_EN_TERMS = (
    "9:16", "16:9", "3:4", "4:3", "2:3", "3:2", "1:1", "4:5", "5:4", "8k", "4k", "hdr", "ccd", "3d", "cg",
    "pbr", "coser", "cosplay", "masterpiece", "best quality", "high quality", "photorealistic", "realistic",
    "highres", "absurdres", "detailed", "selfie", "portrait", "close-up", "full body", "lighting", "bedroom",
    "night", "pale", "skin", "hair", "dress", "skirt", "shirt", "shoes", "heels", "standing", "sitting",
    "looking at viewer", "blush", "bangs", "ponytail", "makeup", "choker", "headband", "strapless", "mini dress",
    "1girl", "1boy", "solo", "outdoors", "indoors", "blur", "bokeh", "camera", "cinematic", "film", "photo", "shot",
)
_FEED_VISUAL_RE = re.compile(
    "|".join(re.escape(term) for term in sorted(set(_FEED_VISUAL_CN_TERMS), key=len, reverse=True))
    + "|(?<![A-Za-z0-9])(?:"
    + "|".join(re.escape(term) for term in sorted(set(_FEED_VISUAL_EN_TERMS), key=len, reverse=True))
    + ")(?![A-Za-z0-9])",
    re.I,
)


def _norm_owner_key(owner_key: str | None) -> str:
    """统一 owner 键：空值按本机 'local' 处理，避免同一份 profile 被拆成两份内存状态。"""
    return str(owner_key or "").strip() or "local"


def install_owner_key(account_id: str, install_id: str) -> str:
    """按 App 安装身份隔离小黑盒浏览器档案：同一手机重登工作台保留，卸载/清数据后重新登录。"""
    return f"acct:{str(account_id or '').strip()}:inst:{str(install_id or '').strip().lower()}"


def session_owner_key(account_id: str, session_token: str) -> str:
    """旧版 App 未携带安装身份时的回退：仅按工作台会话临时隔离，不继承账号共享登录态。"""
    digest = hashlib.sha256((session_token or "").strip().encode("utf-8")).hexdigest()[:24]
    return f"acct:{str(account_id or '').strip()}:sess:{digest}"


def local_owner_key(account_id: str) -> str:
    """本机直连管理员按账号隔离小黑盒档案，不再共用旧的 local 档案。"""
    return f"local:{str(account_id or '').strip()}"


def _account_scope(owner_key: str) -> str:
    raw = _norm_owner_key(owner_key)
    if raw.startswith("acct:"):
        return "acct:" + raw[5:].split(":", 1)[0]
    if raw.startswith("local:"):
        return raw
    return "local"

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
            if not _allowed_xhh_url(url):
                route.abort()
                return
            target = _xhh_feed_sort_url(url)
            if target != url:
                route.continue_(url=target)
            else:
                route.continue_()
        except Exception:
            try:
                route.abort()
            except Exception:
                pass

    try:
        ctx.route("**/*", guard)
    except Exception:
        raise XhhError("无法安装浏览器请求拦截规则", "browser", 503)


def _xhh_feed_sort_url(url: str) -> str:
    """小黑盒搜索接口强制按发布时间倒序，保证推荐流能拿到最新帖子且分页单调。

    页面默认搜索排序不是时间倒序（还会混入热度/相关度），只改这一个接口的查询参数，
    保留其它参数和值（包括重复键）不动。
    """
    try:
        parts = urlsplit(str(url or ""))
    except ValueError:
        return url
    if _SEARCH_API_MARK not in parts.path:
        return url
    query = [
        (key, value)
        for key, value in parse_qsl(parts.query, keep_blank_values=True)
        if key != "sort_filter"
    ]
    query.append(("sort_filter", "create_date"))
    return urlunsplit((parts.scheme, parts.netloc, parts.path, urlencode(query), parts.fragment))


def _count_data_original_images(raw: str) -> int:
    """线性统计带 data-original 的 <img>，避免对不可信 HTML 使用回溯正则。"""
    low = raw.lower()
    count = 0
    pos = 0
    while True:
        start = low.find("<img", pos)
        if start < 0:
            break
        end = low.find(">", start + 4)
        if end < 0:
            break
        if "data-original" in low[start + 4:end]:
            count += 1
        pos = end + 1
    return count


def _response_text_capped(resp: Any, limit_bytes: int = MAX_RESPONSE_BYTES) -> str | None:
    """读取响应体并限制大小：Content-Length 明确超限时先拒绝，chunked 响应读完后再校验。"""
    headers = resp.headers if isinstance(resp.headers, dict) else {}
    raw_length = None
    for key, value in headers.items():
        if str(key).lower() == "content-length":
            raw_length = value
            break
    if raw_length is not None:
        try:
            declared = int(raw_length)
        except (TypeError, ValueError):
            declared = -1
        if declared > limit_bytes:
            return None
    try:
        body = resp.body()
    except Exception:
        return None
    if not isinstance(body, (bytes, bytearray)) or len(body) > limit_bytes:
        return None
    return bytes(body).decode("utf-8-sig", errors="replace")


def _short_err(exc: BaseException | str, limit: int = 180) -> str:
    text = str(exc or "").strip().replace("\n", " ")
    # playwright 的报错会带一大段 Call log，App 里放不下也没意义
    text = re.split(r"(?i)\s*call log\s*:", text, maxsplit=1)[0].strip()
    return text[:limit] or "未知错误"


class XhhError(Exception):
    def __init__(self, message: str, code: str = "error", status: int = 400, invalidate: bool = False):
        super().__init__(message)
        self.message = message
        self.code = code
        self.status = status
        self.invalidate = invalidate


def _xhh_payload_error(data: Any, fallback_code: str = "feed_failed") -> XhhError | None:
    """识别小黑盒 JSON 里的登录/验证/失败状态，避免把 captcha 当成空列表。"""
    if not isinstance(data, dict):
        return None
    status = str(data.get("status") or "").strip().lower()
    msg = str(data.get("msg") or data.get("message") or "").strip()
    if status in ("show_captcha", "login", "relogin", "need_login", "lack_token", "not_login", "unlogin") or "请登录" in msg or "人机验证" in msg:
        if status == "show_captcha" or "人机验证" in msg:
            return XhhError("小黑盒要求人机验证，请先登录小黑盒后再试", "need_login", 401, invalidate=True)
        return XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
    if status in ("failed", "fail", "error") and msg:
        return XhhError(msg if len(msg) <= 60 else "小黑盒返回失败，请稍后重试", fallback_code, 502)
    return None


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
            try:
                parts = urlsplit(candidate)
            except ValueError:
                continue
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
    """线性去掉 `[cube...]` / `[emoji...]` / `[heygirl...]` 占位符。"""
    low = s.lower()
    out: list[str] = []
    i = 0
    n = len(s)
    marks = ("[cube", "[emoji", "[heygirl")
    while i < n:
        start = -1
        for mark in marks:
            found = low.find(mark, i)
            if found >= 0 and (start < 0 or found < start):
                start = found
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
# 互动引导/作者备注/使用步骤等非提示词文字（导入词库前统一剔除）。
_SOCIAL_LINE_RE = re.compile(
    r"(?:互动一下|评论区|留言区|点+点?关注|不迷路|求关注|求三连|关注我|"
    r"记得.{0,12}(?:点赞|收藏|关注|分享)|喜欢.{0,14}(?:点赞|收藏)|"
    r"欢迎.{0,8}(?:返图|讨论|交流|分享)|交作业|盒友们|喝油们|更多(?:作品|提示词|教程))"
)
_SOCIAL_QUESTION_RE = re.compile(
    r"^(?:如果?是你|你是喜欢|你更喜欢|你会选择|你理想|你觉得|你们|大家).{0,38}[？?]$"
)
_META_LINE_RES = (
    re.compile(r"^[（(]?\s*(?:ps|附注|附|注|备注|说明|叠甲|声明|温馨提示|前排提醒|前排)\s*[）)]?\s*[:：]", re.I),
    re.compile(
        r"^(?:仅供学习|仅供参考|仅供学习参考|禁止倒卖|禁止商用|侵权必删|侵删|"
        r"转载请注明|无不良引导|个人观点|个人想法|不喜勿喷|纯分享|免费分享|无偿分享)"
    ),
    re.compile(r"(?:提示词|配方).{0,12}(?:不包含|选择性搭配|可自行|根据自己需求修改|超过千字|无法发送)"),
    re.compile(r"^(?:以下|下方|下面).{0,12}(?:所有)?(?:图片|作品|提示词).{0,24}(?:生成|制作|来源|均)"),
    re.compile(r"^(?:人物|服饰|五官|动作|背景|表情|发型|体型)[^，。]{0,10}仅供参考"),
    re.compile(r"^.{0,24}(?:直接用|换成|替换).{0,12}替换即可"),
    re.compile(r"^图\s*[一二三四五六七八九十\d]+\s*(?:由|为|使用).{0,24}(?:生成|制作|绘制)"),
    re.compile(r"^[A-Za-z][A-Za-z0-9._+\-]{0,24}\s*(?:由|为|使用).{0,16}(?:生成|制作)"),
    re.compile(
        r"^(?:打开|进入|启动).{0,12}(?:豆包|即梦|微信|小黑盒|ComfyUI|Midjourney|Stable\s*Diffusion|SD).{0,40}(?:→|->)"
    ),
    re.compile(r"^(?:点击|点选|选择).{0,12}(?:→|->).{0,30}$"),
    re.compile(r"^(?:交作业|作业|点+点?关注|关注不迷路|学会了?)[。.!！?？]*$"),
    re.compile(r"^(?:欢迎|记得).{0,12}(?:评论区|讨论|交流|返图|互相学习)"),
    re.compile(r"^(?:图片?生成来自|生成图片来自|生成工具|使用工具|制作工具)\s*[:：]?", re.I),
    re.compile(r"^图片生成来自|^生成图片来自", re.I),
    re.compile(r"^写在前面|^写在前面的话"),
    re.compile(r"^抱歉.{0,14}(?:更新|拖更|断更|没更新|久等)"),
    re.compile(r"^临时更一期|^后面.{0,16}(?:更新|更)"),
    re.compile(r"^粉丝.{0,6}(?:点菜|投稿|返图|催更)"),
    re.compile(r"^[（(]\s*仅供.{0,24}(?:学习|交流|参考).*[）)]$"),
    re.compile(r"^[^\w\u4e00-\u9fff]{0,6}\s*(?:作者|发布时间|更新时间|多语言|No\.?|描述|详情|生成图片)\s*[:：]?", re.I),
)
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
        line = re.sub(r"^#{1,6}\s*", "", line)
        # 中文序号段落（如「七、负面提示词」「一、主体人物」）同样剥掉编号前缀
        line = re.sub(r"^(?:\d+|[一二三四五六七八九十百]{1,3})\s*[.、．)）]\s*", "", line)
        # 「2张：」「图一：」这类分段前缀不属于提示词正文
        line = re.sub(r"^(?:\d+\s*张|图\s*[一二三四五六七八九十\d]+)\s*[:：]\s*(?=\S)", "", line)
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
        if (
            _SOCIAL_LINE_RE.search(line)
            or _SOCIAL_QUESTION_RE.match(line)
            or any(rx.search(line) for rx in _META_LINE_RES)
        ):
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
    r"^(?:(?:no|without|avoid|not|non-)\b|(?:不要|没有|去除|避免|禁止|不含|无需|无(?!数|限|论)))", re.I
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
    """仅把真正的高密度负向标签清单判为反向，避免把含风格词的正向整句/段落误判。"""
    line = (line or "").strip()
    if not line:
        return False
    hits, total, terms = _negative_score(line)
    if total < 3 or hits < 2 or terms < 2:
        return False
    tokens = _tokens(line)
    lengths = [len(re.sub(r"\s+", "", token)) for token in tokens]
    if not lengths:
        return False
    avg_len = sum(lengths) / len(lengths)
    max_len = max(lengths)
    ratio = hits / total
    sentences = line.count("。") + line.count("！") + line.count("？")
    if sentences > 1 or max_len > 40 or avg_len > 18:
        return False
    return (ratio >= 0.6 and terms >= 3) or (
        ratio >= 0.45 and hits >= 4 and terms >= 4 and avg_len <= 15
    )


def _line_is_tag_list(line: str) -> bool:
    """短词堆叠的标签清单（正向/反向都有），用于区分整句画面描述。"""
    tokens = _tokens(line)
    if len(tokens) < 4:
        return False
    lengths = [len(re.sub(r"\s+", "", token)) for token in tokens]
    avg_len = sum(lengths) / len(lengths)
    sentences = line.count("。") + line.count("！") + line.count("？")
    return sentences <= 1 and avg_len <= 12 and max(lengths) <= 24


# 标签词表：覆盖 【负面提示词】/【ChatGPT Image 2.6 完整提示词】/正向提示词（Positive Prompt）/
# 负向提示词使用如下：/图一正向提示词/图二提示词/正文提示词/image2.5提示词：/提示词分享： 等写法。
_NEG_LABEL_TERMS = (
    "反向负面提示词", "负面反向提示词", "反向负面词", "负面反向词",
    "反向主提示词", "负面主提示词", "负向主提示词", "反向词", "负面词", "负向词",
    "负面短词", "负向短词", "反向短词", "负面词汇", "负向词汇", "反向词汇",
    "负面描述", "反向描述", "负面清单", "反向清单", "负面约束词", "反向约束词",
    "反向提示词", "负面提示词", "负向提示词",
    "负面限制", "反向限制", "负面约束", "反向约束",
    "negative prompts", "negative prompt", "reverse prompt",
    "反向 prompt", "反向prompt", "negative", "反向", "负面", "负向",
)
_POS_LABEL_TERMS = (
    "完整图片生成提示词", "完整图片提示词", "完整生成提示词", "完整提示词",
    "图片生成提示词", "图片提示词", "生成图片提示词", "生图提示词", "生成提示词",
    "画图提示词", "文生图提示词", "绘画提示词", "正向主提示词", "正面主提示词", "正向主词",
    "正向提示词", "正面提示词", "正像提示词", "正向词", "正面词",
    "正文提示词", "输入提示词", "提示词分享", "提示词使用如下", "提示词如下",
    "提示词模板", "提示词参考", "提示词", "main prompt", "full prompt",
    "positive prompts", "positive prompt", "prompt prompt", "positive", "prompt",
    "正向描述词", "正面描述词", "正向描述", "正面描述",
    "ai生图提示词", "ai绘画提示词", "ai绘图提示词", "ai写真提示词", "gpt提示词", "豆包提示词",
    "正面提示", "正像提示词", "正向描述词", "positive description",
)
_NEG_BARE = frozenset({"反向", "负面", "负向", "negative"})
_POS_BARE = frozenset({"正向", "正面", "positive", "prompt"})


def _terms_re(terms) -> str:
    return "|".join(re.escape(term) for term in sorted(set(terms), key=len, reverse=True))


_IMAGE_MARK = r"(?:(?:图片|图|第)\s*[0-9一二三四五六七八九十]{1,3}\s*张?\s*[:：]?\s*|[Pp]\d{1,2}\s*[:：.]?\s*)?"
_TOOL_PREFIX = (
    r"(?:(?:chatgpt(?:\s*image)?|gpt(?:\s*image)?|image|ai\s*(?:生图|绘画|绘图|写真)|"
    r"豆包|即梦|seedream|comfyui|midjourney|nano\s*banana)\s*[\d.+\-]*\s*)?"
)
_PAREN_OPT = r"(?:\s*[（(][^）)\n]{1,36}[）)])?"
_SUFFIX_OPT = r"(?:\s*(?:使用)?(?:如下|方法|示例|模板|参考))?"


def _compile_label_regex(terms, bare: frozenset[str]) -> re.Pattern[str]:
    long_terms = [term for term in terms if term not in bare]
    alt = _terms_re(long_terms)
    return re.compile(
        r"^\s*(?:[>\-*•·]+\s*)?"
        + _IMAGE_MARK
        + _TOOL_PREFIX
        + r"(?P<label>"
        + alt
        + r")"
        + _PAREN_OPT
        + _SUFFIX_OPT
        + r"\s*(?P<sep>[:：]|\s+|$)(?P<rest>.*)$",
        re.I,
    )


def _compile_bare_regex(bare: frozenset[str]) -> re.Pattern[str]:
    alt = _terms_re(bare)
    return re.compile(
        r"^\s*(?:[>\-*•·]+\s*)?"
        + _IMAGE_MARK
        + _TOOL_PREFIX
        + r"(?P<label>"
        + alt
        + r")"
        + _PAREN_OPT
        + _SUFFIX_OPT
        + r"\s*(?P<sep>[:：]|$)(?P<rest>.*)$",
        re.I,
    )


_NEG_LABEL_LINE_RE = _compile_label_regex(_NEG_LABEL_TERMS, _NEG_BARE)
_POS_LABEL_LINE_RE = _compile_label_regex(_POS_LABEL_TERMS, _POS_BARE)
_NEG_BARE_LINE_RE = _compile_bare_regex(_NEG_BARE)
_POS_BARE_LINE_RE = _compile_bare_regex(_POS_BARE)

_BRACKET_LINE_RE = re.compile(
    r"^\s*(?:[>\-*•·]+\s*)?[【\[]\s*(?P<head>[^】\]\n]{1,48})\s*[】\]]\s*(?P<rest>.*)$"
)
_NEG_WORD_RE = re.compile(r"反向|负面|负向|negative|reverse", re.I)
_POS_WORD_RE = re.compile(r"正向|正面|正像|positive", re.I)

_NEG_INLINE_TERMS = tuple(
    term for term in _NEG_LABEL_TERMS if term not in _NEG_BARE
) + tuple(sorted(_NEG_BARE, key=len, reverse=True))
_POS_INLINE_TERMS = (
    "完整图片生成提示词", "完整图片提示词", "完整生成提示词", "完整提示词",
    "图片生成提示词", "生成图片提示词", "生图提示词", "生成提示词", "画图提示词",
    "正向主提示词", "正面主提示词", "正向提示词", "正面提示词", "正向词", "正面词",
    "正文提示词", "输入提示词", "正向", "正面", "positive prompt", "positive", "prompt prompt",
    "main prompt", "full prompt", "prompt",
)
_INLINE_BOUNDARY = r"(?:^|(?<=[\s，,。；;|]))"
_NEG_INLINE_RE = re.compile(
    _INLINE_BOUNDARY
    + r"(?:【\s*|\[\s*)?(?:"
    + _terms_re(_NEG_INLINE_TERMS)
    + r")(?:\s*[（(][^）)\n]{1,20}[）)])?\s*(?:】|\])?\s*[:：]\s*",
    re.I,
)
_POS_INLINE_RE = re.compile(
    _INLINE_BOUNDARY
    + r"(?:【\s*|\[\s*)?(?:"
    + _terms_re(_POS_INLINE_TERMS)
    + r")(?:\s*[（(][^）)\n]{1,20}[）)])?\s*(?:】|\])?\s*[:：]\s*",
    re.I,
)


def _bracket_label_kind(head: str) -> str | None:
    low = (head or "").strip().lower()
    if not low:
        return None
    if _NEG_WORD_RE.search(low):
        if re.search(r"提示词|词|prompt|negative|reverse|反向|负面|负向", low):
            return "negative"
        return None
    if re.search(r"提示词|prompt|正向|正面|positive", low):
        return "positive"
    return None


def _clean_label_rest(rest: str) -> str:
    rest = (rest or "").strip()
    rest = re.sub(r"^\*+|\*+$", "", rest).strip()
    rest = re.sub(r"^[:：\-—|]\s*", "", rest).strip()
    return rest


def _label_of(line: str) -> tuple[str | None, str]:
    """识别整行开头的标签，返回 (kind, 同行剩余内容)。"""
    line = (line or "").strip()
    if not line:
        return None, ""
    m = _BRACKET_LINE_RE.match(line)
    if m:
        kind = _bracket_label_kind(m.group("head"))
        if kind:
            return kind, _clean_label_rest(m.group("rest") or "")
    for kind, rx in (
        ("negative", _NEG_LABEL_LINE_RE),
        ("positive", _POS_LABEL_LINE_RE),
        ("negative", _NEG_BARE_LINE_RE),
        ("positive", _POS_BARE_LINE_RE),
    ):
        m = rx.match(line)
        if m:
            return kind, _clean_label_rest(m.group("rest") or "")
    # 口语化引导行：如「AI生图提示词如下：」「提示词很长，我直接放出来：」
    # 只认带「如下/放出来/分享/参考/模板」等引导词的短行，避免把正文中
    # 分段小标题（如「服饰提示词：」「人物提示词：」）误当成顶层标签而丢正文。
    if re.search(r"[:：]\s*$", line) and len(line) <= 40 and not re.search(r"[。！？!?]", line):
        if (
            re.search(r"(?:提示词|prompt)", line, re.I)
            and re.search(r"(?:如下|放出来|直接放|分享|参考|模板|使用)", line)
            and not _NEG_WORD_RE.search(line)
        ):
            return "positive", ""
    return None, ""


_POSITIVE_START_RE = re.compile(
    r"^(?:请|帮我|帮忙|麻烦)?\s*(?:生成|绘制|画|制作|创作|设计|输出|来)(?:一张|一个|一幅|一组|一段)?|"
    r"^(?:一张|一位|一名|一个|一幅|一组|画面中?|主体为?|写实|超写实|真实|摄影|照片)",
    re.I,
)
_EN_POSITIVE_START_RE = re.compile(
    r"^(?:generate|create|a\s+(?:photo|photorealistic|realistic|portrait|woman|girl|man|young)|"
    r"photorealistic|realistic\s+)",
    re.I,
)
_POSITIVE_HEADING_RE = re.compile(
    r"^(?:特别强调|重点强调|强调|补充说明|补充要求|画面要求|生成要求|额外要求|最后要求|注意事项?|"
    r"画面描述|画面内容|场景描述|人物描述|服装描述|动作描述|表情描述|镜头描述|光线描述|风格描述|构图描述)"
    r"\s*[:：]\s*(?P<rest>.*)$"
)
_IMAGE_PROMPT_RE = re.compile(
    r"人物|女性|男性|女孩|男孩|少女|少年|女子|男子|人像|肖像|面部|五官|皮肤|头发|发型|发丝|"
    r"妆容|表情|眼神|姿势|姿态|动作|手势|服装|服饰|穿搭|上衣|衬衫|外套|裙|裤|鞋|靴|袜|"
    r"手套|帽子|配饰|首饰|耳环|项链|背景|场景|环境|构图|取景|视角|机位|镜头|焦段|光圈|"
    r"光线|光影|照明|色调|氛围|色彩|写实|摄影|照片|写真|自拍|相机|手机拍摄|画质|质感|"
    r"高清|分辨率|竖版|竖幅|横版|宽幅|画幅|比例|插画|动漫|二次元|渲染|cosplay|特写|全身|"
    r"半身|中景|远景|景深|虚化|胶片|颗粒|曝光|白平衡|画面|手指|肢体|人体|腿|腰|臂|"
    r"风景|山水|建筑|街道|室内|户外|静物|动物|猫咪|小狗|花草|花卉|鲜花|树木|森林|天空|城市|卧室|客厅|厨房|咖啡|食物|"
    r"教室|校园|微笑|笑容|读书|看书|咖啡厅|咖啡馆|拿着|手机|自拍|裙|衬衫|制服|夜景|街拍|古风|汉服|"
    r"\b(?:photorealistic|portrait|woman|women|girl|girls|man|men|wearing|dress|skirt|shirt|"
    r"pants|shoes|hair|eyes|face|skin|pose|standing|sitting|bedroom|room|background|"
    r"photo|camera|lens|lighting|composition|detailed|masterpiece|highres|absurdres|"
    r"best quality|solo|1girl|1boy|anime|cinematic|landscape|scenery|animal|cat|dog|flower|tree|"
    r"sky|water|mountain|city|street|interior|8k|4k|hdr|uhd|smile|smiling|classroom|school|"
    r"reading|book|holding|cafe|coffee|night|outdoors|indoors|uniform|stockings|thighhighs|"
    r"swimsuit|kimono|hanfu|cosplay|upper body|full body|close-up|from above|from below|"
    r"soft light|sunlight|bokeh|depth of field)\b",
    re.I,
)
_ARTICLE_META_RE = re.compile(
    r"(?:教程|教学|前言|叠甲|本期|上期|下期|我们|本人|大家|盒友|小黑盒|评论区|点赞|收藏|"
    r"关注我|点点?关注|不迷路|转发|三连|返图|安装|下载|解压|文件夹|启动器|浏览器|网站|网址|"
    r"注册|登录|部署|点击|按钮|页面|步骤|懒人包|合集|网盘|up主|UP主|小编|萌新|新手|"
    r"代码基础|个人想法|免费分享|禁止倒卖|本工具|该工具|写作|写代码|代码|官方文档|"
    r"通俗解释|中文翻译|英文原版|自定义指令|模型能力|工具权限|提示词最佳实践|"
    r"图中我|我使用了|我上传了|我添加了|提示词中在|还增加了|接下来|正文复制)"
    r"|\b(?:prompt engineering|write|writing|code|coding|openai|api|user|assistant)\b",
    re.I,
)


def _visual_signal_count(text: str) -> int:
    return len({m.group(0).lower() for m in _IMAGE_PROMPT_RE.finditer(text or "")})


def _looks_like_article_text(text: str) -> bool:
    lines = [line.strip() for line in (text or "").splitlines() if line.strip()]
    if not lines:
        return False
    meta = sum(1 for line in lines if _ARTICLE_META_RE.search(line))
    if len(lines) <= 2:
        return meta >= 1 and meta / len(lines) >= 0.5
    if len(lines) >= 4 and meta >= 3 and meta / len(lines) >= 0.22:
        return True
    return meta >= 2 and meta / len(lines) >= 0.4


def _is_importable_positive_text(text: str) -> bool:
    if not (text or "").strip():
        return False
    if _looks_like_article_text(text):
        return False
    return _visual_signal_count(text) >= 2


def _looks_like_positive_start(line: str) -> bool:
    line = (line or "").strip()
    if len(line) < 24 or _line_is_tag_list(line) or _line_is_negative(line):
        return False
    if not (_POSITIVE_START_RE.match(line) or _EN_POSITIVE_START_RE.match(line)):
        return False
    return _visual_signal_count(line) >= 2


def _looks_like_positive_prose(line: str) -> bool:
    line = (line or "").strip()
    if len(line) < 30 or _line_is_tag_list(line) or _POSITIVE_HEADING_RE.match(line):
        return False
    signals = _visual_signal_count(line)
    if signals < 3:
        return False
    hits, total, _terms = _negative_score(line)
    ratio = hits / total if total else 0.0
    tokens = _tokens(line)
    avg_len = sum(len(re.sub(r"\s+", "", token)) for token in tokens) / max(1, len(tokens))
    if avg_len < 6.5:
        return False
    return ratio <= 0.35 or signals >= 7



def _clean_value(lines: list[str]) -> str:
    while lines and not lines[0]:
        lines = lines[1:]
    while lines and not lines[-1]:
        lines = lines[:-1]
    text = "\n".join(lines)
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    text = text.strip(" \t\n\r|｜")
    # 去掉包住整个值的一层引号
    if len(text) >= 2 and (
        (text[0] == text[-1] and text[0] in "\"'“”‘’") or (text[0] == "【" and text[-1] == "】")
    ):
        text = text[1:-1].strip()
    return text[:MAX_PROMPT].strip()


def _append_inline_line(
    line: str,
    current: str | None,
    sections: dict[str, list[str]],
    preamble: list[str],
) -> tuple[str | None, bool, bool]:
    """把一行按行内标签（如“……写真质感。负面：血腥……”）切成多段追加。"""
    found_pos = False
    found_neg = False
    pos = 0
    n = len(line)
    while pos <= n:
        m_neg = _NEG_INLINE_RE.search(line, pos)
        m_pos = _POS_INLINE_RE.search(line, pos)
        chosen: tuple[re.Match[str], str] | None = None
        if m_neg is not None:
            chosen = (m_neg, "negative")
        if m_pos is not None and (chosen is None or m_pos.start() < chosen[0].start()):
            chosen = (m_pos, "positive")
        if chosen is None:
            tail = line[pos:].strip(" \t，,。；;|")
            if tail:
                if current == "positive":
                    sections["positive"].append(tail)
                elif current == "negative":
                    sections["negative"].append(tail)
                else:
                    preamble.append(tail)
            break
        match, new_kind = chosen
        before = line[pos:match.start()].strip(" \t，,。；;|")
        if before:
            if current == "positive":
                sections["positive"].append(before)
            elif current == "negative":
                sections["negative"].append(before)
            else:
                preamble.append(before)
        if new_kind == "positive":
            found_pos = True
        else:
            found_neg = True
        current = new_kind
        pos = match.end()
    return current, found_pos, found_neg


def extract_prompt_fields(text: str) -> dict[str, Any]:
    """从帖子纯文本里识别正向 / 反向提示词。

    规则：
      1. 先剔除互动引导、作者备注、使用步骤等非提示词文字；
      2. 显式标签（正向提示词 / 反向提示词 / 完整提示词 / 负面限制 / 负面： ...）优先，
         支持括号标题、英文别名、括号补注、行内标签、图一/图二等写法；
      3. 有正向/完整提示词标签时丢弃标签前的帖子引言；只有反向标签时引言按提示词候选检查；
      4. 没有标签时按行判断，只有明显是负向标签清单的行才归反向，带「低清晰度/噪点」等
         风格词的正向整句/段落仍归正向；
      5. 负向标签之后新开始的完整正向段落（如「生成一张……」）或「特别强调：」段落归回正向。
    """
    text = _strip_emoji_placeholders((text or "")[:MAX_PROMPT_TEXT])
    lines = _clean_lines(text)
    if not lines:
        return {"positive": "", "negative": "", "method": "empty"}

    sections: dict[str, list[str]] = {"positive": [], "negative": []}
    preamble: list[str] = []
    current: str | None = None
    saw_positive_label = False
    saw_negative_label = False
    after_blank = False

    for line in lines:
        if not line:
            after_blank = True
            continue
        kind, rest = _label_of(line)
        if kind:
            if kind == "positive":
                saw_positive_label = True
            else:
                saw_negative_label = True
            current = kind
            if rest:
                current, fp, fn = _append_inline_line(rest, current, sections, preamble)
                saw_positive_label = saw_positive_label or fp
                saw_negative_label = saw_negative_label or fn
            after_blank = False
            continue

        if current == "negative":
            m = _POSITIVE_HEADING_RE.match(line)
            if m and (after_blank or len(line) <= 24):
                current = "positive"
                heading_rest = (m.group("rest") or "").strip()
                if heading_rest:
                    current, fp, fn = _append_inline_line(heading_rest, current, sections, preamble)
                    saw_positive_label = saw_positive_label or fp
                    saw_negative_label = saw_negative_label or fn
                after_blank = False
                continue
            if _looks_like_positive_start(line) and (after_blank or len(line) >= 32):
                current = "positive"

        if current == "positive" and not saw_negative_label and _line_is_negative(line):
            sections["negative"].append(line)
        else:
            current, fp, fn = _append_inline_line(line, current, sections, preamble)
            saw_positive_label = saw_positive_label or fp
            saw_negative_label = saw_negative_label or fn
        after_blank = False

    pos_lines = sections["positive"]
    neg_lines = sections["negative"]

    # 被塞进反向区的整句正向描述（长句、多个画面特征、不是短标签清单）放回正向
    if neg_lines:
        kept_neg: list[str] = []
        rescued: list[str] = []
        for line in neg_lines:
            stripped = line.strip()
            if stripped and _looks_like_positive_prose(stripped):
                rescued.append(stripped)
            elif stripped:
                kept_neg.append(stripped)
        neg_lines = kept_neg
        if rescued:
            pos_lines.extend(rescued)

    # 没有正向标签/正向区块时，标签前的引言可能是未加标签的正向提示词；
    # 有正向标签时引言只是帖子文案，直接丢弃。
    if preamble and not saw_positive_label:
        pos_lines = preamble + pos_lines

    pos_text = _clean_value(pos_lines)
    neg_text = _clean_value(neg_lines)

    if pos_text and not _is_importable_positive_text(pos_text):
        # 有明确正向标签时以标签为准，不能因为短提示词里缺少“画面信号词”就整段丢掉。
        if not saw_positive_label or _looks_like_article_text(pos_text):
            pos_text = ""
    if neg_text and _looks_like_article_text(neg_text):
        # 短标签清单里可能出现「播放按钮」「文字」等词，不能把整条负面词误判为教程/文章。
        if not (_line_is_tag_list(neg_text) or _line_is_negative(neg_text)):
            neg_text = ""
    if not pos_text and neg_text and _visual_signal_count(text) < 2:
        tag_like = any(_line_is_negative(line) or _line_is_tag_list(line) for line in neg_text.splitlines())
        if not tag_like:
            neg_text = ""

    if not pos_text and not neg_text:
        method = "empty"
    elif saw_positive_label or saw_negative_label:
        method = "label"
    elif neg_text:
        method = "heuristic" if pos_text else "negative_only"
    else:
        method = "positive_only"
    return {"positive": pos_text, "negative": neg_text, "method": method}



def parse_tree_payload(data: dict[str, Any], post_url: str = "") -> dict[str, Any]:
    """解析 `/bbs/app/link/tree` 的 JSON，返回帖子信息 + 提示词。"""
    if not isinstance(data, dict):
        raise XhhError("小黑盒返回格式异常", "extract_failed", 502)
    status = str(data.get("status") or "").strip().lower()
    msg = str(data.get("msg") or "").strip()
    if status == "show_captcha":
        raise XhhError("小黑盒要求人机验证，请先登录小黑盒后再试", "need_login", 401, invalidate=True)
    if status in ("login", "relogin", "need_login", "lack_token") or "请登录" in msg:
        raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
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
    elif isinstance(raw_text, dict):
        html_parts.append(str(raw_text.get("text") or raw_text.get("content") or ""))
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
    image_count = _count_data_original_images(raw_html)

    user = link.get("user") if isinstance(link.get("user"), dict) else {}
    post = {
        "id": str(link.get("linkid") or "")[:64],
        "title": str(link.get("title") or "").strip()[:300],
        "author": str(user.get("username") or "").strip()[:120],
        "avatar": str(user.get("avatar") or "").strip()[:500],
        "created_at": _safe_int(link.get("create_at")),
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

def _safe_int(value: Any) -> int:
    try:
        return int(value or 0)
    except (TypeError, ValueError, OverflowError):
        return 0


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


def feed_post_sort_key(post: dict[str, Any]) -> tuple[int, str]:
    """小黑盒推荐流排序：按发布时间倒序，时间相同再按帖子 id 稳定排序。"""
    try:
        created = int(post.get("created_at") or 0)
    except (TypeError, ValueError):
        created = 0
    return (-created, str(post.get("id") or ""))


def _feed_visual_count(text: str) -> int:
    return len({match.group(0).lower() for match in _FEED_VISUAL_RE.finditer(text)})


def is_ai_prompt_post(post: dict[str, Any]) -> bool:
    """判断帖子是否在分享 AI 生图提示词。

    小黑盒搜索按关键词宽松召回，单看“提示词”或某个模型名会把聊天、写作、编程、视频、
    工具推荐和求词帖都放进来；这里要求同时具备图片生成语境或结构化提示词/足够密集的
    视觉描述，并排除明确的非生图领域、视频、导流和纯提问内容。
    """
    title = str(post.get("title") or "")
    desc = str(post.get("description") or "")
    topics = " ".join(str(item) for item in (post.get("topics") or [])[:8])
    text = f"{title}\n{desc}"
    scope = f"{text}\n{topics}"
    direct = bool(_FEED_IMAGE_CONTEXT_RE.search(scope))
    fmt_hit = _FEED_PROMPT_FORMAT_RE.search(text)
    structured = bool(fmt_hit)
    prompt = bool(_FEED_PROMPT_WORD_RE.search(text))
    ask = bool(_FEED_ASK_RE.search(title)) or (
        bool(_FEED_ASK_RE.search(desc[:30])) and not structured
    )
    # 只扫描标题和提示词正文之前的说明文字；提示词正文里出现“游戏开发部”“音乐厅”等
    # 场景词时不能当成非生图领域。
    desc_fmt = _FEED_PROMPT_FORMAT_RE.search(desc)
    prefix = desc[:desc_fmt.start()] if desc_fmt else desc[:160]
    non_image = bool(_FEED_NON_IMAGE_RE.search(f"{title}\n{prefix}"))
    video = bool(_FEED_VIDEO_RE.search(f"{title}\n{desc[:180]}"))
    promo = bool(_FEED_PROMO_RE.search(title))
    visual = _feed_visual_count(text)
    english_tags = len(
        {match.group(0).lower() for match in _FEED_ENGLISH_PROMPT_RE.finditer(desc)}
    )
    negative_tags = len(
        {match.group(0).lower() for match in _FEED_NEGATIVE_PROMPT_RE.finditer(desc)}
    )

    if video and not (direct and structured and visual >= 8):
        return False
    if promo and visual < 6:
        return False
    if ask and not (direct and structured and visual >= 8):
        return False
    if english_tags >= 3 and visual >= 3 and not non_image:
        return True
    if negative_tags >= 3 and prompt and not non_image:
        return True
    if structured and visual >= 5 and not non_image:
        return True
    if direct and structured and not non_image:
        return True
    if direct and prompt and visual >= 8 and not non_image:
        return True
    if direct and visual >= 12 and not non_image:
        return True
    if prompt and visual >= 8 and not non_image and not ask:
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
        # _contexts 只保存「正在登录流程中」的上下文（扫码等待确认 / 验证码待填写）；
        # 抓取帖子、推荐流、状态检查都用临时上下文，请求返回前立刻关闭并杀掉浏览器。
        self._contexts: dict[str, Any] = {}
        # id(ctx) -> profile_id / ctx，用于判断是否还有活着的浏览器；全关后停止 Playwright 驱动。
        self._live_contexts: dict[int, str] = {}
        self._live_context_objs: dict[int, Any] = {}
        self._login_pages: dict[str, Any] = {}
        self._qr_sessions: dict[str, dict[str, Any]] = {}
        self._feed_sessions: dict[str, dict[str, Any]] = {}
        # owner -> 登录流程兜底清理定时器（用户关闭页面/不再轮询时也要关闭浏览器）
        self._login_timers: dict[str, threading.Timer] = {}
        self._login_timer_gen: dict[str, int] = {}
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

    def _sweep_rate_locked(self, now: float) -> None:
        if len(self._rate_events) <= 128:
            return
        for key in list(self._rate_events):
            fresh = [stamp for stamp in self._rate_events.get(key, []) if now - stamp < 1800.0]
            if fresh:
                self._rate_events[key] = fresh
            else:
                self._rate_events.pop(key, None)

    def _prune_code_sessions(self, now: float) -> None:
        for key, stamp in list(self._code_sessions.items()):
            if now - float(stamp or 0.0) > 900.0:
                self._code_sessions.pop(key, None)

    def _rate_hit(self, keys: list[str], limit: int, window: float) -> None:
        now = time.time()
        with self._rate_lock:
            self._sweep_rate_locked(now)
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
        self._rate_hit([f"status:owner:{owner}", f"status:account:{_account_scope(owner)}"], 30, 600.0)
        return bool(self._submit(owner, self._status_worker, owner, timeout=25.0))

    def extract(self, owner_key: str, raw_input: str) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        url = parse_post_input(raw_input)
        self._rate_hit([f"extract:owner:{owner}", f"extract:account:{_account_scope(owner)}"], 20, 600.0)
        return self._submit(owner, self._extract_worker, owner, url, timeout=55.0)

    def feed(self, owner_key: str, cursor: str = "", limit: int = 12) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"feed:owner:{owner}", f"feed:account:{_account_scope(owner)}"], 120, 600.0)
        return self._submit(
            owner, self._feed_worker, owner, str(cursor or ""), int(limit or 12), timeout=32.0
        )

    def qr_start(self, owner_key: str, force: bool = False) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"qr:owner:{owner}", f"qr:account:{_account_scope(owner)}"], 10, 600.0)
        return self._submit(owner, self._qr_start_worker, owner, bool(force), timeout=45.0)

    def qr_poll(self, owner_key: str, qr_id: str) -> dict[str, Any]:
        owner = _norm_owner_key(owner_key)
        self._rate_hit([f"qr-poll:owner:{owner}", f"qr-poll:account:{_account_scope(owner)}"], 180, 600.0)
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
            self._rate_clear([
                f"verify:owner:{owner}",
                f"verify:account:{_account_scope(owner)}",
                f"verify:phone:{owner}:{phone}",
            ])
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
            self._close_active_login(owner_key)
        except Exception:
            pass
        try:
            self._close_feed_page(owner_key)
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
        except FutureTimeout:
            # 单 worker 正在忙长任务：_forget_worker 已排队，会在当前任务结束后自行关闭浏览器并删档案。
            # 绝不能从调用线程直接删目录，否则正在使用的 Playwright profile 会被撕掉。
            LOGGER.warning("workbench: xhh forget queued behind active worker owner=%s", owner)
        except Exception:  # noqa: BLE001 - 清理失败不阻断权限撤销
            LOGGER.warning("workbench: xhh forget failed owner=%s", owner, exc_info=True)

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

    # ── 浏览器生命周期：临时操作即开即关，登录流程按会话限时保留 ──

    def _open_context(self, owner_key: str):
        """启动一个独立持久化上下文（使用该 owner 的 profile 目录），记录到活跃集合。"""
        pw = self._ensure_pw()
        profile_dir = self._profile_dir(owner_key)
        os.makedirs(profile_dir, exist_ok=True)
        last_error: Exception | None = None
        ctx = None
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
                break
            except Exception as exc:  # noqa: BLE001
                last_error = exc
        if ctx is None:
            try:
                ctx = pw.chromium.launch_persistent_context(
                    profile_dir,
                    headless=True,
                    args=self._launch_args(),
                    service_workers="block",
                    viewport={"width": 1280, "height": 900},
                    locale="zh-CN",
                )
            except Exception as exc:  # noqa: BLE001
                last_error = exc if last_error is None else last_error
        if ctx is None:
            raise XhhError(
                f"找不到可用浏览器（Edge / Chrome），无法读取小黑盒：{_short_err(last_error or '')}",
                "browser",
                503,
            )
        try:
            _install_xhh_request_guard(ctx)
        except Exception:
            try:
                ctx.close()
            except Exception:
                pass
            raise
        self._live_contexts[id(ctx)] = self.profile_id(owner_key)
        self._live_context_objs[id(ctx)] = ctx
        self._touch_profile(owner_key)
        return ctx

    def _close_context(self, ctx: Any) -> None:
        """关闭浏览器上下文；全部关闭后连同 Playwright/Node 驱动一起停掉，不留后台 IO。"""
        if ctx is None:
            return
        try:
            ctx.close()
        except Exception:
            pass
        self._live_contexts.pop(id(ctx), None)
        self._live_context_objs.pop(id(ctx), None)
        if not self._live_contexts:
            pw = self._pw
            self._pw = None
            if pw is not None:
                try:
                    pw.stop()
                except Exception:
                    pass
            try:
                self._prune_profiles()
            except Exception:
                pass

    def _login_marker(self, owner_key: str, name: str) -> str:
        return os.path.join(self._profile_dir(owner_key), name)

    def _has_login_marker(self, owner_key: str) -> bool:
        return os.path.isfile(self._login_marker(owner_key, ".workbench-login-ok"))

    def _mark_logged_in(self, owner_key: str) -> None:
        profile_dir = self._profile_dir(owner_key)
        try:
            os.makedirs(profile_dir, exist_ok=True)
            with open(os.path.join(profile_dir, ".workbench-login-ok"), "w", encoding="utf-8") as fh:
                fh.write(str(time.time()))
            try:
                os.remove(os.path.join(profile_dir, ".workbench-logged-out"))
            except OSError:
                pass
        except OSError:
            pass

    def _mark_logged_out(self, owner_key: str) -> None:
        profile_dir = self._profile_dir(owner_key)
        if not os.path.isdir(profile_dir):
            return
        try:
            with open(os.path.join(profile_dir, ".workbench-logged-out"), "w", encoding="utf-8") as fh:
                fh.write(str(time.time()))
            try:
                os.remove(os.path.join(profile_dir, ".workbench-login-ok"))
            except OSError:
                pass
        except OSError:
            pass

    def _cancel_login_timer(self, owner_key: str) -> None:
        self._login_timer_gen[owner_key] = int(self._login_timer_gen.get(owner_key, 0)) + 1
        timer = self._login_timers.pop(owner_key, None)
        if timer is not None:
            try:
                timer.cancel()
            except Exception:
                pass

    def _schedule_login_timeout(self, owner_key: str, seconds: float) -> None:
        """登录流程（扫码/验证码）最多保持这么久；客户端不再轮询也会自动关掉浏览器。"""
        self._cancel_login_timer(owner_key)
        gen = int(self._login_timer_gen.get(owner_key, 0))
        closed = self._closed

        def fire() -> None:
            if closed or self._closed:
                return
            try:
                self._pool.submit(self._login_timeout_worker, owner_key, gen)
            except Exception:
                pass

        timer = threading.Timer(max(5.0, float(seconds)), fire)
        timer.daemon = True
        self._login_timers[owner_key] = timer
        timer.start()

    def _login_timeout_worker(self, owner_key: str, gen: int) -> None:
        if int(self._login_timer_gen.get(owner_key, 0)) != int(gen):
            return
        if owner_key not in self._contexts:
            return
        self._mark_logged_out(owner_key)
        self._close_active_login(owner_key)

    def _close_active_login(self, owner_key: str) -> None:
        """结束当前 owner 的登录会话：关页面、关上下文（从而杀掉 msedge）、取消定时器。"""
        self._cancel_login_timer(owner_key)
        self._qr_sessions.pop(owner_key, None)
        page = self._login_pages.pop(owner_key, None)
        if page is not None:
            try:
                page.close()
            except Exception:
                pass
        ctx = self._contexts.pop(owner_key, None)
        if ctx is not None:
            self._close_context(ctx)

    def _active_login_context(self, owner_key: str):
        ctx = self._contexts.get(owner_key)
        if ctx is None:
            return None
        try:
            ctx.cookies()
            return ctx
        except Exception:
            self._close_active_login(owner_key)
            return None

    def _prune_profiles(self) -> None:
        try:
            if not os.path.isdir(self._profiles_dir):
                return
            active = set(self._live_contexts.values())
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

    def _touch_profile(self, owner_key: str) -> None:
        try:
            os.utime(self._profile_dir(owner_key), None)
        except OSError:
            pass

    @staticmethod
    def _is_logged_in(ctx: Any) -> bool:
        try:
            cookies = ctx.cookies()
        except Exception:
            return False
        for cookie in cookies:
            name = str(cookie.get("name") or "").lower()
            domain = str(cookie.get("domain") or "").strip().lower().lstrip(".")
            if domain and domain != "xiaoheihe.cn" and not domain.endswith(".xiaoheihe.cn"):
                continue
            if name in ("pkey", "user_pkey", "heybox_id") and str(cookie.get("value") or "").strip():
                return True
        return False

    @staticmethod
    def _page_requires_login(page: Any) -> bool:
        try:
            for selector in (".website-login__panel", ".login-btn"):
                loc = page.locator(selector)
                if loc.count() > 0 and loc.first.is_visible():
                    return True
        except Exception:
            pass
        return False

    def _reset_profile(self, owner_key: str) -> None:
        """切换小黑盒账号：关闭当前登录上下文并删除 profile，彻底清掉 Cookie/存储。"""
        self._close_active_login(owner_key)
        self._close_feed_page(owner_key)
        self._remove_profile_dir(owner_key)

    def _invalidate_login_owner(self, owner_key: str) -> None:
        """接口已判定登录态/人机验证失效时清掉旧档案，避免后续登录流程仍拿着陈旧 Cookie 误判已登录。"""
        self._reset_profile(owner_key)

    def _close_login_page(self, owner_key: str) -> None:
        """只关登录页，不关上下文（登录上下文由 _close_active_login 统一收尾）。"""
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
                session["page"] = None

    def _detach_feed_page(self, owner_key: str) -> None:
        """一轮推荐流请求结束后关掉页面，但保留分页会话（水位/缓冲/查询轮次）。"""
        session = self._feed_sessions.get(owner_key)
        if isinstance(session, dict):
            page = session.get("page")
            if page is not None:
                try:
                    page.close()
                except Exception:
                    pass
                session["page"] = None

    # ── 各操作（都在工作线程里执行） ──────────────────────────────────

    def _status_worker(self, owner_key: str) -> bool:
        ctx = self._contexts.get(owner_key)
        if ctx is not None:
            try:
                if self._is_logged_in(ctx):
                    self._mark_logged_in(owner_key)
                    return True
            except Exception:
                pass
            return False
        # 登录成功标记直接判断，不启动浏览器（避免每次打开推荐流就拉起 msedge 做磁盘 IO）。
        if self._has_login_marker(owner_key):
            return True
        profile_dir = self._profile_dir(owner_key)
        if not os.path.isdir(profile_dir):
            return False
        if os.path.isfile(os.path.join(profile_dir, ".workbench-logged-out")):
            return False
        # 旧版本留下的 profile 没有标记：只首次开一次浏览器确认登录态，确认完立刻关闭。
        ctx = None
        try:
            ctx = self._open_context(owner_key)
            ok = self._is_logged_in(ctx)
            if ok:
                self._mark_logged_in(owner_key)
            else:
                self._mark_logged_out(owner_key)
            return ok
        except XhhError:
            return False
        finally:
            self._close_context(ctx)

    def _extract_worker(self, owner_key: str, url: str) -> dict[str, Any]:
        try:
            return self._extract_worker_inner(owner_key, url)
        except XhhError as exc:
            if exc.code == "need_login" and getattr(exc, "invalidate", False):
                self._invalidate_login_owner(owner_key)
            raise

    def _extract_worker_inner(self, owner_key: str, url: str) -> dict[str, Any]:
        # 临时浏览器：抓完这篇帖子立刻关闭上下文并杀掉 msedge/node，不在后台常驻。
        ctx = self._open_context(owner_key)
        try:
            return self._extract_with_context(owner_key, url, ctx)
        finally:
            self._close_context(ctx)

    def _extract_with_context(self, owner_key: str, url: str, ctx: Any) -> dict[str, Any]:
        if not self._is_logged_in(ctx):
            raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
        page = ctx.new_page()
        captured: list[tuple[int, str]] = []

        def on_response(resp: Any) -> None:
            try:
                if not _allowed_xhh_url(resp.url):
                    return
                if "/bbs/app/link/tree" not in resp.url or len(captured) >= 4:
                    return
                body = _response_text_capped(resp)
                if body is None or len(body) > MAX_RESPONSE_CHARS:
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
            login_checked = False
            while time.time() < deadline and not captured:
                try:
                    page.wait_for_timeout(250)
                except Exception:
                    break
                if not login_checked and time.time() > deadline - 13.5:
                    login_checked = True
                    if self._page_requires_login(page):
                        raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
            if not captured:
                if self._page_requires_login(page) or not self._is_logged_in(ctx):
                    raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
                # 没截到接口：页面可能要求登录/验证或改版
                raise XhhError("没有读到帖子内容，请稍后重试", "extract_failed", 502)

            last_err: XhhError | None = None
            for _status, body in captured:
                try:
                    data = json.loads(body or "{}")
                except ValueError:
                    continue
                if not isinstance(data, dict):
                    continue
                try:
                    return parse_tree_payload(data, url)
                except XhhError as exc:
                    last_err = exc
                    # 登录/验证类错误记下来，继续看看有没有正常响应；都没有再报
                    if exc.code == "need_login":
                        break
                except Exception:
                    continue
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
                if _SEARCH_API_MARK not in resp.url or not _allowed_xhh_url(resp.url):
                    return
                if len(captured) >= MAX_CAPTURED_RESPONSES:
                    return
                body = _response_text_capped(resp)
                if body is None or len(body) > MAX_RESPONSE_CHARS:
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
            login_checked = False
            while time.time() < deadline and not captured:
                try:
                    page.wait_for_timeout(200)
                except Exception:
                    break
                if not login_checked and time.time() > deadline - 10.5:
                    login_checked = True
                    if self._page_requires_login(page):
                        raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
            if not captured:
                if self._page_requires_login(page) or not self._is_logged_in(ctx):
                    raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
                raise XhhError("没有读到小黑盒推荐内容，请稍后重试", "feed_failed", 502)
            self._feed_harvest(session)
        except Exception as exc:
            try:
                page.close()
            except Exception:
                pass
            if session.get("page") is page:
                session["page"] = None
            try:
                captured.clear()
            except Exception:
                pass
            session["harvest_index"] = 0
            if isinstance(exc, XhhError):
                raise
            raise XhhError(f"读取小黑盒推荐失败：{_short_err(exc)}", "feed_failed", 502)

    def _feed_harvest(self, session: dict[str, Any]) -> int:
        captured = session.get("captured")
        if not isinstance(captured, list):
            return 0
        start = int(session.get("harvest_index") or 0)
        if start >= len(captured):
            captured.clear()
            session["harvest_index"] = 0
            return 0
        added = 0
        raw_seen: set[str] = session["raw_seen"]
        buffer: list[dict[str, Any]] = session["buffer"]
        # 已经发给客户端的最后一篇是分页水位：后续页只接受比它更旧的帖子，
        # 关键词轮换后即使搜到更晚发布的新帖也不能插回后面页，避免客户端重排/重复。
        watermark = session.get("watermark")
        for data in captured[start:]:
            payload_err = _xhh_payload_error(data, "feed_failed")
            if payload_err is not None:
                if payload_err.code == "need_login":
                    raise payload_err
                continue
            for post in parse_search_items(data):
                post_id = str(post.get("id") or "")
                if not post_id or post_id in raw_seen:
                    continue
                raw_seen.add(post_id)
                if is_ai_prompt_post(post):
                    if watermark is not None and feed_post_sort_key(post) <= watermark:
                        continue
                    buffer.append(post)
                    added += 1
        if added:
            buffer.sort(key=feed_post_sort_key)
        captured.clear()
        session["harvest_index"] = 0
        if len(raw_seen) > 5000:
            raw_seen.clear()
        return added

    def _feed_scroll(self, session: dict[str, Any]) -> tuple[int, bool]:
        page = session.get("page")
        if page is None:
            return 0, False
        captured = session.get("captured")
        if not isinstance(captured, list):
            captured = []
            session["captured"] = captured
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
        got_response = len(captured) > before
        added = self._feed_harvest(session)
        return added, got_response

    def _feed_worker(self, owner_key: str, cursor: str, limit: int) -> dict[str, Any]:
        try:
            return self._feed_worker_inner(owner_key, cursor, limit)
        except XhhError as exc:
            if exc.code == "need_login" and getattr(exc, "invalidate", False):
                self._invalidate_login_owner(owner_key)
            raise

    def _feed_worker_inner(self, owner_key: str, cursor: str, limit: int) -> dict[str, Any]:
        # 每轮推荐流请求临时启动浏览器，返回前关页面并关闭上下文，不留后台进程。
        ctx = self._open_context(owner_key)
        try:
            return self._feed_with_context(owner_key, cursor, limit, ctx)
        finally:
            self._detach_feed_page(owner_key)
            self._close_context(ctx)

    def _feed_with_context(self, owner_key: str, cursor: str, limit: int, ctx: Any) -> dict[str, Any]:
        if not self._is_logged_in(ctx):
            self._close_feed_page(owner_key)
            raise XhhError("需要先登录小黑盒", "need_login", 401, invalidate=True)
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
                "watermark": None,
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
                post = session["buffer"].pop(0)
                key = feed_post_sort_key(post)
                watermark = session.get("watermark")
                if watermark is not None and key <= watermark:
                    continue
                out.append(post)
                session["watermark"] = key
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
                self._feed_open_query(owner_key, ctx, session, next_index)
                session["no_progress"] = 0
        # 一轮轮询没拿到任何帖子时返回 has_more=False，让客户端停下并允许用户手动刷新，
        # 避免客户端在空页上反复自动请求形成忙循环。
        return {"posts": out, "cursor": session["token"], "has_more": bool(out)}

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
        # 扫码登录需要页面持续存活等待扫码/确认；先关掉该 owner 之前遗留的登录会话。
        self._close_active_login(owner_key)
        if force:
            # 切换账号：关闭并重建 profile，连本地存储一起清掉，避免旧账号状态残留。
            self._reset_profile(owner_key)
        elif self._has_login_marker(owner_key):
            return {"logged_in": True}
        ctx = self._open_context(owner_key)
        try:
            if not force and self._is_logged_in(ctx):
                self._mark_logged_in(owner_key)
                self._close_context(ctx)
                return {"logged_in": True}
        except Exception:
            self._close_context(ctx)
            raise
        self._contexts[owner_key] = ctx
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
            # 客户端不再轮询/页面被关时，到点自动关掉扫码浏览器，不让 msedge 常驻。
            self._schedule_login_timeout(owner_key, 135.0)
            return {"logged_in": False, "image": data_url, "qr_id": qr_id, "expires_in": 120}
        except XhhError:
            self._mark_logged_out(owner_key)
            self._close_active_login(owner_key)
            raise
        except Exception as exc:  # noqa: BLE001
            self._mark_logged_out(owner_key)
            self._close_active_login(owner_key)
            raise XhhError(f"获取登录二维码失败：{_short_err(exc)}", "qr_failed", 502) from exc

    def _qr_poll_worker(self, owner_key: str, qr_id: str) -> dict[str, Any]:
        session = self._qr_sessions.get(owner_key)
        if not session or session.get("id") != qr_id:
            return {"status": "expired"}
        ctx = self._contexts.get(owner_key)
        if ctx is not None and self._is_logged_in(ctx):
            self._mark_logged_in(owner_key)
            self._close_active_login(owner_key)
            return {"status": "confirmed"}
        page = self._login_pages.get(owner_key)
        if page is None:
            self._mark_logged_out(owner_key)
            self._close_active_login(owner_key)
            return {"status": "expired"}
        try:
            if page.is_closed():
                self._mark_logged_out(owner_key)
                self._close_active_login(owner_key)
                return {"status": "expired"}
        except Exception:
            self._mark_logged_out(owner_key)
            self._close_active_login(owner_key)
            return {"status": "expired"}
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
            deadline = time.time() + 4.0
            while time.time() < deadline and not (ctx is not None and self._is_logged_in(ctx)):
                try:
                    page.wait_for_timeout(200)
                except Exception:
                    break
            if ctx is not None and self._is_logged_in(ctx):
                self._mark_logged_in(owner_key)
                self._close_active_login(owner_key)
                return {"status": "confirmed"}
            status = "scanned"
        if time.time() - float(session.get("started") or 0) > 125 and status in ("waiting", "scanned"):
            status = "expired"
        if status in ("expired", "cancelled", "error"):
            self._mark_logged_out(owner_key)
            self._close_active_login(owner_key)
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
        if not force and self._has_login_marker(owner_key):
            return {"logged_in": True, "remain_seconds": 0, "message": "已登录"}
        if not force:
            cached = self._contexts.get(owner_key)
            if cached is not None and self._is_logged_in(cached):
                self._mark_logged_in(owner_key)
                self._close_active_login(owner_key)
                return {"logged_in": True, "remain_seconds": 0, "message": "已登录"}
        # 限速必须在启动浏览器/重置 profile 之前消耗，否则被限流的请求仍会拉起 Chromium
        # 甚至清空持久化登录档案；手机号桶带上 owner，别的账号无法消耗目标手机号额度。
        self._rate_hit(
            [
                f"send:owner:{owner_key}",
                f"send:account:{_account_scope(owner_key)}",
                f"send:phone:{owner_key}:{phone}",
            ],
            3,
            600.0,
        )
        # 手机验证码和扫码是两个互斥的登录流程；切到验证码前关掉可能还活着的扫码浏览器。
        self._close_active_login(owner_key)
        if force:
            self._reset_profile(owner_key)
        ctx = self._open_context(owner_key)
        self._contexts[owner_key] = ctx
        try:
            if not force and self._is_logged_in(ctx):
                self._mark_logged_in(owner_key)
                self._close_active_login(owner_key)
                return {"logged_in": True, "remain_seconds": 0, "message": "已登录"}
            page = self._login_page_for_phone(owner_key, ctx)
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
                now_ts = time.time()
                self._prune_code_sessions(now_ts)
                if len(self._code_sessions) >= 512:
                    oldest = min(self._code_sessions, key=lambda key: self._code_sessions.get(key, 0.0))
                    self._code_sessions.pop(oldest, None)
                self._code_sessions[(owner_key, phone)] = now_ts
                # 登录流程进行中，页面需要留给 verify_code 继续提交；限时保留，超时自动关掉。
                self._schedule_login_timeout(owner_key, 180.0)
                return {"logged_in": False, "remain_seconds": remain, "message": "验证码已发送"}
            raise XhhError(self._api_error(data, "验证码发送失败，请稍后重试或改用扫码登录"), "login_failed", 400)
        except XhhError:
            self._close_active_login(owner_key)
            raise
        except Exception as exc:  # noqa: BLE001
            self._close_active_login(owner_key)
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
        if not force and self._has_login_marker(owner_key):
            return {"logged_in": True, "fresh_login": False, "message": "已登录"}
        if not force:
            cached = self._contexts.get(owner_key)
            if cached is not None and self._is_logged_in(cached):
                self._mark_logged_in(owner_key)
                self._close_active_login(owner_key)
                return {"logged_in": True, "fresh_login": False, "message": "已登录"}
        # 必须由同一个 owner 最近成功请求过该手机号的验证码，防止别的账号直接拿手机号刷校验。
        sent_at = self._code_sessions.get((owner_key, phone), 0.0)
        if time.time() - sent_at > 600.0:
            self._code_sessions.pop((owner_key, phone), None)
            raise XhhError("请先获取验证码", "login_failed", 400)
        # 限速同样放在浏览器启动/profile 重置之前；只按 owner 维度限速，
        # 跨 owner 的共享手机号桶会被任意账号故意打满导致受害者被锁死（DoS）。
        self._rate_hit(
            [
                f"verify:owner:{owner_key}",
                f"verify:account:{_account_scope(owner_key)}",
                f"verify:phone:{owner_key}:{phone}",
            ],
            5,
            600.0,
        )
        ctx = None if force else self._active_login_context(owner_key)
        if force:
            self._reset_profile(owner_key)
        if ctx is None:
            ctx = self._open_context(owner_key)
        if self._contexts.get(owner_key) is None:
            self._contexts[owner_key] = ctx
        try:
            if not force and self._is_logged_in(ctx):
                self._mark_logged_in(owner_key)
                self._close_active_login(owner_key)
                return {"logged_in": True, "fresh_login": False, "message": "已登录"}
            page = self._login_page_for_phone(owner_key, ctx)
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
                    self._mark_logged_in(owner_key)
                    self._code_sessions.pop((owner_key, phone), None)
                    self._close_active_login(owner_key)
                    return {"logged_in": True, "fresh_login": True, "message": "登录成功"}
                raise XhhError("登录响应异常，请重试或改用扫码登录", "login_failed", 502)
            msg = self._api_error(data, "验证码登录失败")
            if "2fa" in json.dumps(data, ensure_ascii=False).lower() or "谷歌" in msg:
                msg = "该账号需要谷歌验证，请改用扫码登录"
            raise XhhError(msg, "login_failed", 400)
        except XhhError:
            if owner_key in self._contexts:
                self._schedule_login_timeout(owner_key, 180.0)
            raise
        except Exception as exc:  # noqa: BLE001
            if owner_key in self._contexts:
                self._schedule_login_timeout(owner_key, 180.0)
            raise XhhError(f"验证码登录失败：{_short_err(exc)}", "login_failed", 502) from exc

    def _close_worker(self) -> None:
        for key in list(self._contexts):
            try:
                self._close_active_login(key)
            except Exception:
                pass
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
        for timer in list(self._login_timers.values()):
            try:
                timer.cancel()
            except Exception:
                pass
        self._login_timers.clear()
        self._qr_sessions.clear()
        for ctx in list(self._live_context_objs.values()):
            try:
                ctx.close()
            except Exception:
                pass
        self._live_context_objs.clear()
        self._live_contexts.clear()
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
