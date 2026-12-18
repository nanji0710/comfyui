"""正向提示词自动拆分 / 分类。

只处理正向提示词：按句子和分句拆开，再按关键词规则归入
人物 / 服装配饰 / 姿势 / 动作 / 表情 / 场景环境 / 镜头构图 / 光线氛围 / 画质风格 / 其他。
反向提示词不参与分类。
"""

from __future__ import annotations

import re
from typing import Any

PROMPT_CATEGORIES: tuple[tuple[str, str], ...] = (
    ("character", "人物"),
    ("clothing", "服装配饰"),
    ("pose", "姿势"),
    ("action", "动作"),
    ("expression", "表情"),
    ("scene", "场景环境"),
    ("camera", "镜头构图"),
    ("lighting", "光线氛围"),
    ("style", "画质风格"),
    ("other", "其他"),
)
CATEGORY_LABELS: dict[str, str] = dict(PROMPT_CATEGORIES)
CATEGORY_KEYS: tuple[str, ...] = tuple(key for key, _ in PROMPT_CATEGORIES)
FULL_CATEGORY = "full"
FULL_CATEGORY_LABEL = "完整"


def category_label(key: str) -> str:
    key = str(key or "").strip()
    if key == FULL_CATEGORY:
        return FULL_CATEGORY_LABEL
    return CATEGORY_LABELS.get(key, "")


# 每个分类的关键词/短语，权重越高越优先。支持中文子串与英文词边界。
_RULES: dict[str, list[tuple[str, float]]] = {key: [] for key in CATEGORY_KEYS}


def _add(category: str, terms: str, weight: float = 2.0) -> None:
    for term in terms.split("|"):
        term = term.strip().lower()
        if term:
            _RULES[category].append((term, weight))


_add("character", (
    "人物设定|人物特征|主体|角色|一位明确|一名明确|一位|一名|成年|女性|男性|女孩|男孩|女子|男子|少女|少年|"
    "女生|男生|coser|模特|颜值|外貌|长相|五官|脸型|脸部|面部|脸庞|脸颊|鹅蛋脸|瓜子脸|圆脸|方脸|下颌|下巴|脸|"
    "眼睛|杏眼|双眼皮|单眼皮|瞳孔|美瞳|睫毛|眉毛|鼻子|鼻梁|嘴唇|唇色|牙齿|酒窝|泪痣|"
    "皮肤|肤色|肌肤|白皙|冷白|象牙白|暖白|肤质|毛孔|绒毛|血肉|身材|体型|体态|身高|曲线|"
    "胸部|腰肢|腰部|腰线|腰臀|臀部|胯部|双腿|大腿|小腿|腿部|手臂|肩膀|肩颈|锁骨|脖颈|脚踝|手指|手部|"
    "气质|妆容|淡妆|浓妆|素颜|伪素颜|底妆|眼影|眼线|口红|腮红|高光|修容|美瞳|"
    "发型|发色|长发|短发|卷发|直发|盘发|发髻|辫子|麻花辫|刘海|碎发|发丝|头发|发际线|胎毛|呆毛|"
    "年龄|岁左右|岁的|年龄感|真实人体|人体比例|身体比例|真实皮肤|皮肤纹理|真实毛孔|上围|胸廓|腰身|肩背|背部|小腹|腹部|脚踝|脚跟|脚掌|前脚掌|黑发|金发|银发|白发|红发|棕发|紫发|蓝发|粉发|发尾|发根|发梢|发束|仅一人|每张仅|一人|两人|双人|单人|人物形象|脸"
), 2.4)
_add("character", (
    "woman|women|girl|female|male|man|men|face|facial|hair|eyes|skin|body|portrait|character|model|cosplay|makeup|age"
), 2.2)

_add("clothing", (
    "身穿|穿着|穿搭|装扮|打扮|服装|服饰|衣物|衣装|造型|穿着|"
    "上衣|衬衫|t恤|背心|吊带|抹胸|胸衣|内搭|外套|夹克|西装|大衣|风衣|开衫|毛衣|针织|卫衣|运动服|"
    "旗袍|汉服|和服|制服|jk制服|jk|校服|裙装|短裙|长裙|连衣裙|百褶裙|半身裙|高腰裙|"
    "短裤|长裤|牛仔裤|阔腿裤|打底裤|裤装|连裤袜|黑丝|白丝|丝袜|长袜|短袜|打底袜|袜子|"
    "高跟鞋|乐福鞋|皮鞋|运动鞋|凉鞋|拖鞋|靴|鞋|帽|贝雷帽|发箍|发饰|头饰|配饰|饰品|首饰|项链|耳环|耳饰|"
    "戒指|手链|手镯|手表|手套|眼镜|墨镜|领结|领带|围巾|丝巾|腰带|皮带|背包|手提包|包袋|"
    "面料|材质|蕾丝|缎面|丝绸|皮革|牛仔布|织物|布料|褶皱|衣摆|领口|袖口|裙摆|花扣|扣子|拉链|吊坠|蝴蝶结|"
    "宽袖|短袖|长袖|无袖|圆领|翻领|修身|宽松|高腰|收腰|鞋带|搭配|运动装|连体运动装|运动套装|睡衣|睡袍|浴袍|内衣|内裤|打底衫|连衣裙|半身裙|超短裙|紧身裙|半身裙|百褶|裙|裤|衣|袖|领|扣|流苏|刺绣|蕾丝边|花边|荷叶边|披肩|围脖|发带|发箍|发夹|耳机|耳罩|颈饰|项圈|臂饰|臂环|徽章|胸针|美甲|指甲|冬装|古装|时装|连体时装|缎带|猫耳|毛绒|发圈|发绳|发卡|发簪|耳坠|耳钉|脚链|丝带"
), 2.3)
_add("clothing", (
    "wearing|outfit|clothing|clothes|dress|shirt|skirt|pants|jeans|jacket|coat|uniform|socks|stockings|shoes|boots|heels|hat|glasses|jewelry|necklace|earrings|ring|bracelet|gloves|scarf|belt|bag|lace|fabric|silk|leather"
), 2.1)

_add("pose", (
    "姿势|姿态|站姿|坐姿|卧姿|睡姿|跪姿|身体姿态|站立|站着|站在|坐姿|坐在|坐着|躺姿|躺在|躺着|趴在|趴着|"
    "蹲着|蹲在|蹲下|跪在|跪着|跪坐|跪趴|倚靠|斜倚|斜靠|靠在|靠坐|侧身|侧卧|仰卧|俯卧|仰躺|平躺|趴卧|"
    "弯腰|俯身|躬身|弓身|转身|回眸|扭头|侧头|歪头|抬头|仰头|低头|垂头|偏头|倾身|前倾|后仰|叉腰|抱胸|"
    "双腿|双脚|膝盖|屈膝|微屈|并拢|交叠|交叉|翘腿|二郎腿|分开|站直|直立|半跪|单膝跪地|单膝跪|正对镜头|"
    "面对镜头|面向镜头|背对镜头|侧对镜头|背向镜头|身体微微|身体向|重心|斜靠|依靠|搭在|撑在|手肘|双肘|"
    "盘腿|蜷缩|侧躺|仰面|俯身|弓背|挺直|坐在地|躺在地|站于|立于|靠在|倚在|微屈|弯曲|伸直|竖直|不弯|靠拢|闭拢|微分|向前探|向前倾|后倾|侧倾|倾斜|歪着头|歪头|支撑|坐姿|躺姿|蹲姿|抱臂|手肘|肘部|膝部|脚尖|脚跟|微抬|承重|身体前倾|身体后仰|身体侧|半躺|斜躺|微侧|头部微倾|头部轻倾|头部侧倾|头部微歪|身体微侧|身体微倾|上身向前探|上身微|自然站立|正面站立|侧身站立"
), 2.1)
_add("pose", (
    "standing|sitting|lying|kneeling|leaning|pose|posture|squatting|seated"
), 2.0)

_add("action", (
    "动作|手持|拿着|握住|握着|捧着|捧|举着|举起|抬起手|挥手|比耶|比心|伸手|伸向|伸出手|"
    "一手|另一只手|双手撑|单手|指尖|触碰|轻触|抚摸|整理|扶着|抓住|抓着|拉开|打开|翻看|低头看|看着|"
    "拿手机|拿着手机|撑伞|撑着|撑在|搭在|放在|托着|夹着|端着|抬手|手指自然|手指张开|撩|拨|轻扶|敲击|操作|"
    "自拍|拍照|拍摄|演绎|摆拍|抓拍动作|轻抚|轻按|按着|扶着|扶住|提着|拎着|抱着|搂着|牵着|握着手机|"
    "举起手机|拿着伞|手持伞|拿着包|端着杯|轻咬|咬着|指向|做出|摆出|举起手|张开双臂|双臂张开|伸展|轻握|轻捏|握紧|捏住|拎|提着|举高|托住|托着|轻拉|拨弄|点击|刷手机|看手机|轻扶|扶住|按着|按住|抱着|搂着|牵着|捏住|玩弄|擦拭|手掌|掌心|指腹|双手捧|捧住|左手提|右手提|轻托|指尖轻|一手撑|双手搭|双手轻|指间|托腮"
), 2.0)
_add("action", (
    "holding|grabbing|touching|using phone|taking photo|phone in hand|hand holding|action"
), 1.9)

_add("expression", (
    "表情|神情|神态|神色|微笑|笑容|浅笑|轻笑|大笑|笑意|笑|妩媚|娇笑|害羞|羞涩|羞怯|娇羞|"
    "清冷|冷漠|冷艳|高冷|温柔|平静|慵懒|放松|迷离|眼神|目光|注视|凝视|直视|看向|望向|盯着|回眸|"
    "闭眼|闭眸|眯眼|睁眼|低垂|垂眸|眼神迷离|嘴角|唇微启|微张|俏皮|甜美|可爱|委屈|惊讶|恍惚|失神|"
    "放空|若有所思|情绪|眉心|眉头|蹙眉|皱眉|眼睑|眼皮|双眼|瞳孔|脸颊泛红|泛红|红晕|羞涩|"
    "无辜|茫然|淡定|自信|从容|专注|认真|开心|愉快|幸福|享受|陶醉|冷淡|疏离|清纯|纯欲|魅惑|撩人|"
    "wink|脸红|微红|眉眼|目光如|视线|直视镜头|看向镜头|看着镜头|面带|眼尾|眼角|唇形"
), 1.9)
_add("expression", (
    "expression|smile|smiling|smirk|gaze|looking at|eyes closed|laughing|gentle look|blush"
), 1.8)

_add("scene", (
    "场景|场景环境|环境|背景|室内|室外|户外|房间|卧室|客厅|浴室|洗手间|厨房|书房|图书馆|教室|办公室|"
    "走廊|楼梯间|楼梯|酒店|咖啡厅|咖啡馆|餐厅|酒吧|商店|超市|街道|街头|街景|城市|都市|夜景|夜晚|白天|"
    "清晨|黄昏|日落|森林|树林|海边|沙滩|泳池|公园|花园|田野|雪地|雨天|雨夜|窗外|窗边|墙面|地板|地面|"
    "天花板|床上|沙发|椅子|桌子|书架|柜台|台阶|栏杆|镜子|全身镜|候车亭|公交站|车站|站台|校园|操场|"
    "天台|屋顶|庭院|别墅|建筑|高楼|霓虹|路灯|道具|摆件|玩偶|植物|花朵|树木|草丛|天空|云朵|雨滴|雨水|"
    "背景为|背景是|场景为|环境为|身处|位于|木地板|瓷砖|窗帘|门框|布景|陈设|装饰|家具|墙边|街边|"
    "户外|室内|车厢|车内|后排|座椅|床头|被褥|枕头|床上用品|被子|橱柜|展柜|货架|街道|便利店|亭台|茶室|木屋|亭子|更衣室|洗手台|玄关|阳台|街角|巷子|巷口|桥|河边|湖边|江边|稻田|林间|木质|木纹|瓷砖|地砖|地毯|布艺|软包|窗纱|窗帘|门框|镜框|橱窗|吧台|餐桌|茶几|床头柜|台灯|落地灯|墙面|墙边|墙角|墙上|墙壁|窗框|窗边|窗外|门口|门前|床单|桌面|桌上|桌布|椅背|柜门|柜子|架子|花瓣|花朵|花枝|树叶|树干|草地|路边|路面|海边|沙滩|山上|天空|云朵|雨丝|雨滴|水花|积雪|雪地|车窗|雨珠|玻璃门|木框|台面|剪刀|粉盒|隔断|防滑砖|铺装|水磨石|防火门|胡桃木桌|木桌|白花|绿叶|墙纸|背景墙|门板|壁炉|吊灯|灯串|灯笼|蜡烛|烛光"
), 2.0)
_add("scene", (
    "background|scene|setting|indoor|outdoor|room|bedroom|library|classroom|street|city|forest|beach|park|night|daytime|rain|rainy|window|wall|floor|sofa|chair|table|shelf|hallway|stairs"
), 1.9)

_add("camera", (
    "构图|镜头|机位|视角|角度|焦段|焦距|光圈|景深|虚化|前景|中景|近景|远景|全景|特写|全身|半身|大头|头像|"
    "俯拍|仰拍|平视|俯视|仰视|平角度|垂直构图|水平构图|居中|偏左|偏右|对角线|三分法|四宫格|九宫格|拼图|"
    "布局|画幅|画面比例|画幅比|竖版|横版|竖幅|横幅|方形|宽屏|宽画幅|长焦|广角|鱼眼|微距|对焦|焦点|"
    "取景|拍摄角度|画面中心|主体居中|占据画面|裁切|入镜|出画|肖像|全身像|半身像|人像摄影|焦距|等效焦距|全画幅|微单|单反|快门|白平衡|快门速度|画面比例|裁切|头顶|脚下|背景虚化|景深|前景虚化|相机|"
    "9:16|16:9|3:4|4:3|2:3|3:2|1:1|4:5|5:4|2.35:1|9：16|16：9|3：4|4：3|2：3|3：2|1：1|4：5|5：4|"
    "正面构图|侧面构图|背面构图|斜构图|低角度|高角度|水平线|透视感|空间感|画中画|镜面构图"
), 2.1)
_add("camera", (
    "composition|camera|lens|angle|shot|close-up|full body|half body|portrait|framing|centered|aperture|focal length|depth of field|bokeh|aspect ratio"
), 2.0)

_add("lighting", (
    "光线|光影|光照|打光|布光|自然光|日光|阳光|柔光|硬光|侧光|逆光|顺光|顶光|底光|轮廓光|补光|主光|辅光|"
    "环境光|窗光|灯光|闪光灯|直闪|机顶直闪|高光|阴影|投影|曝光|过曝|欠曝|明暗|对比度|亮度|昏暗|明亮|"
    "暖光|冷光|暖白|冷白|柔和光|光线柔和|光斑|光晕|反光|映照|照亮|打亮|泛光|金色日光|暖橙|冷青|冷调光|"
    "侧逆光|顶侧光|柔光箱|逆光勾边|透光|背光|顺光|补光灯|自然漫射光|漫射光|光感|暖金|斜光|竹帘|晨光|暮光|光束|光柱|冷蓝光|暖黄灯光|暖灯光|黄昏光|阳光|日光|反光板|柔光罩|顶灯|壁灯|台灯|落地灯|灯笼"
), 2.0)
_add("lighting", (
    "柔和自然光|自然光线|柔和光线|柔和日光|自然柔光|柔光照亮|暖光照亮"
), 3.2)
_add("lighting", (
    "lighting|light|sunlight|daylight|flash|shadow|highlight|exposure|backlight|rim light|soft light|glow|illumination"
), 1.9)

_add("style", (
    "写实|超写实|照片级|真实感|逼真|摄影|写真|纪实|电影感|胶片|胶卷|颗粒|噪点|画质|高清|超高清|8k|4k|2k|"
    "细节|纹理|质感|风格|画风|日系|韩系|复古|清新|唯美|文艺|高级|极简|低饱和|高饱和|色彩|色调|调色|冷暖|"
    "油画|水彩|插画|动漫|二次元|cg感|cg|3d渲染|三渲二|赛博朋克|未来感|梦幻|浪漫|素雅|淡雅|浓郁|胶片感|"
    "ccd|原相机|手机直出|随手拍|摄影风格|视觉风格|审美|网感|小红书|抖音|封面|海报|杂志|商业精修|精修|"
    "磨皮|美颜|氛围感|氛围|ins风|高级感|艺术感|直出|原片质感|未修图|无滤镜|滤镜|柔焦|锐化|hdr|"
    "真实|自然|清晰|细腻|通透|柔和|低对比|高对比|低饱和|暖调|冷调|暖色调|冷色调|短视频|爆款|电影质感|"
    "真实相机|原相机直出|原片|记录感|生活感|时尚|高级质感|摄影质感|胶片颗粒|数字噪点|传感器噪点|高清细节|自然曝光|电影质感|日系梦幻|日系写真|韩系写真|氛围|网感|无文字|无标志|无水印|无字版式|版式|唯一生图输入|画面干净|纯净|低保真|抓拍感|胶片质感|复古胶片"
), 1.8)
_add("style", (
    "photorealistic|realistic|cinematic|film|grain|style|aesthetic|quality|8k|4k|hd|detail|vintage|retro|pastel|color grade|illustration|anime|cgi|3d render|editorial|fashion photography|documentary|sharp|soft focus"
), 1.7)

_COMPILED_RULES: dict[str, list[tuple[Any, float, str]]] = {}
for _key, _entries in _RULES.items():
    _compiled: list[tuple[Any, float, str]] = []
    for _term, _weight in _entries:
        _term = _term.strip().lower()
        if not _term:
            continue
        if re.search(r"[a-z]", _term):
            _pattern: Any = re.compile(r"(?<![a-z0-9])" + re.escape(_term) + r"(?![a-z0-9])")
            _compiled.append((_pattern, _weight, _term))
        else:
            _compiled.append((_term, _weight, _term))
    _COMPILED_RULES[_key] = _compiled

_HEADING_HINTS: tuple[tuple[str, str], ...] = (
    ("人物", "character"), ("主体", "character"), ("五官", "character"), ("外貌", "character"),
    ("颜值", "character"), ("发型", "character"), ("妆容", "character"), ("角色", "character"),
    ("服装", "clothing"), ("穿搭", "clothing"), ("配饰", "clothing"), ("造型", "clothing"), ("服饰", "clothing"),
    ("姿势", "pose"), ("姿态", "pose"), ("站姿", "pose"), ("坐姿", "pose"),
    ("动作", "action"), ("手部", "action"), ("手势", "action"),
    ("表情", "expression"), ("神情", "expression"), ("神态", "expression"),
    ("场景", "scene"), ("环境", "scene"), ("背景", "scene"), ("道具", "scene"),
    ("镜头", "camera"), ("构图", "camera"), ("机位", "camera"), ("画幅", "camera"), ("视角", "camera"),
    ("光线", "lighting"), ("光影", "lighting"), ("布光", "lighting"), ("光照", "lighting"),
    ("画质", "style"), ("风格", "style"), ("质感", "style"), ("色彩", "style"), ("色调", "style"),
    ("调色", "style"), ("氛围", "style"), ("摄影", "style"), ("电影感", "style"),
)

_OPEN_BRACKETS = "（(【["
_CLOSE_BRACKETS = "）)】]"
_BREAK_CHARS = "。！？!?；;"
_COMMA_CHARS = "，,"
_SENTENCE_RE = re.compile(r"[。！？!?；;]")
_HEADING_BRACKET_RE = re.compile(r"^【\s*([^】]{1,24})\s*】$")
_HEADING_NUMBERED_RE = re.compile(r"^\d+\s*[.、．｜|)）]\s*[^。！？!?，,]{1,28}$")
_ASPECT_RE = re.compile(
    r"(?<!\d)(?:\d{1,2}\s*[:：]\s*\d{1,2})(?!\d)"
)


def _heading_hint(text: str) -> str:
    plain = text.strip()
    if not plain:
        return ""
    for word, category in _HEADING_HINTS:
        if word in plain:
            return category
    return ""


def _is_heading(line: str) -> bool:
    stripped = line.strip().strip("：:")
    if not stripped:
        return False
    if _HEADING_BRACKET_RE.fullmatch(stripped):
        return True
    if _HEADING_NUMBERED_RE.fullmatch(stripped) and _heading_hint(stripped):
        return True
    if (
        len(stripped) <= 16
        and not any(ch in stripped for ch in "，,。！？!?；;：:")
        and _heading_hint(stripped)
    ):
        return True
    return False


def _clean_clause(raw: str) -> str:
    text = re.sub(r"\s+", " ", raw or "").strip()
    text = text.strip(" \t，,。；;、")
    text = re.sub(r"^[•·\-—–]+\s*", "", text)
    text = re.sub(r"^【\s*[^】]{1,24}\s*】\s*", "", text)
    text = re.sub(r"^(?:完整绘图)?提示词\s*[:：]\s*", "", text)
    text = text.strip()
    if text in {"提示词", "完整绘图提示词", "第一", "第二", "第三", "第四"}:
        return ""
    return text


def _iter_clauses(text: str):
    """按行 / 句 / 分句切分，返回 (clause, section_hint, reset_hint)。"""
    hint = ""
    for raw_line in str(text or "").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if _is_heading(line):
            hint = _heading_hint(line)
            continue
        buf: list[str] = []
        depth = 0
        i = 0
        n = len(line)
        while i < n:
            ch = line[i]
            if ch in _OPEN_BRACKETS:
                depth += 1
            elif ch in _CLOSE_BRACKETS and depth > 0:
                depth -= 1
            if depth == 0 and (ch in _BREAK_CHARS or ch in _COMMA_CHARS):
                clause = _clean_clause("".join(buf))
                if clause:
                    yield clause, hint, ch in _BREAK_CHARS
                buf = []
                i += 1
                continue
            buf.append(ch)
            i += 1
        clause = _clean_clause("".join(buf))
        if clause:
            yield clause, hint, False


def _score_clause(clause: str, hint: str) -> tuple[str, float]:
    low = clause.lower()
    scores = {key: 0.0 for key in CATEGORY_KEYS}
    if _ASPECT_RE.search(clause):
        scores["camera"] += 2.2
    if re.search(r"(?<![a-z0-9])\d+(?:\.\d+)?\s*mm(?![a-z0-9])", low):
        scores["camera"] += 2.2
    if re.search(r"(?<![a-z0-9])f\s*/\s*\d", low):
        scores["camera"] += 1.8
    if re.search(r"(?<![a-z0-9])iso\s*\d+", low):
        scores["camera"] += 1.8
    for key, terms in _COMPILED_RULES.items():
        total = 0.0
        for pattern, weight, _term in terms:
            if hasattr(pattern, "search"):
                if pattern.search(low):
                    total += weight
            elif pattern in low:
                total += weight
        scores[key] += total
    if hint and hint in scores:
        scores[hint] += 1.0
    best = max(CATEGORY_KEYS, key=lambda k: (scores[k], -CATEGORY_KEYS.index(k)))
    if scores[best] <= 0:
        return (hint if hint else "other"), 0.0
    return best, scores[best]


def split_positive_prompt(text: str) -> list[tuple[str, str]]:
    """把一条完整正向提示词拆成 (分类 key, 片段正文)，按固定分类顺序返回。

    反向提示词不要调用本函数；数据库里反向提示词 category 保持为空。
    """
    source = str(text or "").strip()
    if not source:
        return []
    buckets: dict[str, list[str]] = {key: [] for key in CATEGORY_KEYS}
    previous = ""
    for clause, hint, reset in _iter_clauses(source):
        category, score = _score_clause(clause, hint)
        if score <= 0 and not hint and previous:
            category = previous
        if reset and not hint:
            previous = ""
        else:
            previous = category
        buckets.setdefault(category, []).append(clause)
    out: list[tuple[str, str]] = []
    for key in CATEGORY_KEYS:
        parts = buckets.get(key) or []
        if not parts:
            continue
        fragment = "，".join(parts).strip("，,。；; ")
        if fragment:
            out.append((key, fragment[:8000]))
    if not out:
        out.append(("other", source[:8000]))
    return out
