"""正向提示词自动拆分 / 分类。

只处理正向提示词：按句子和分句拆开，再按关键词规则归入
人物 / 服装配饰 / 姿势 / 动作 / 表情 / 场景环境 / 镜头构图 / 光线氛围 / 画质风格。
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
)
CATEGORY_LABELS: dict[str, str] = dict(PROMPT_CATEGORIES)
CATEGORY_KEYS: tuple[str, ...] = tuple(key for key, _ in PROMPT_CATEGORIES)
FULL_CATEGORY = "full"
FULL_CATEGORY_LABEL = "完整"
# 分类规则版本号变化时，后端启动会按新规则重拆/重分类已入库的正向片段。
CLASSIFIER_VERSION = 3

# 主题标签：只用于提示词库主题划分和主题搭配包，不参与正向九大分类拆分。
PROMPT_THEMES: tuple[tuple[str, str, str], ...] = (
    ("portrait", "人像写真", "单人写真、颜值、妆容、人像摄影"),
    ("summer_beach", "夏日海边", "海滩、泳装、夏日清凉、海边度假"),
    ("winter_snow", "冬日雪景", "雪地、冬季、保暖、冬日氛围"),
    ("city_night", "都市夜景", "城市夜景、酒吧、霓虹、街头夜晚"),
    ("street_snap", "街拍日常", "日常街拍、城市白天、生活抓拍"),
    ("indoor_home", "室内居家", "卧室、客厅、居家、酒店、私房"),
    ("campus_youth", "校园青春", "教室、校园、JK、学生、青春"),
    ("guofeng", "古风国风", "汉服、古装、国风、古风"),
    ("anime_cos", "二次元动漫", "动漫、Cosplay、二次元、CG角色"),
    ("scifi_cyber", "赛博科幻", "赛博朋克、未来科技、机械、科幻"),
    ("nature_travel", "自然旅拍", "森林、山川、草原、旅行、风景"),
    ("business", "职场商务", "职场、西装、商务、办公室"),
    ("retro_film", "复古胶片", "胶片、复古、怀旧、老照片"),
    ("food_still", "美食静物", "食物、静物、产品"),
    ("general", "通用", "没有明显主题或通用背景"),
)
PROMPT_THEME_LABELS: tuple[str, ...] = tuple(label for _key, label, _desc in PROMPT_THEMES)
PROMPT_THEME_SET: frozenset[str] = frozenset(PROMPT_THEME_LABELS)
PROMPT_THEME_KEY_TO_LABEL: dict[str, str] = {key: label for key, label, _desc in PROMPT_THEMES}
PROMPT_THEME_DESCRIPTIONS: dict[str, str] = {
    label: desc for _key, label, desc in PROMPT_THEMES
}
# 本地小模型偶尔会输出常见近义词/自造词；只在精确标签匹配失败时兜底归一。
PROMPT_THEME_ALIASES: dict[str, str] = {
    "人物写真": "人像写真", "写真": "人像写真", "人像": "人像写真", "人像摄影": "人像写真",
    "夏日": "夏日海边", "海边": "夏日海边", "海滩": "夏日海边", "海边度假": "夏日海边", "泳装": "夏日海边",
    "冬日": "冬日雪景", "雪景": "冬日雪景", "冬季": "冬日雪景", "雪地": "冬日雪景",
    "夜景": "都市夜景", "城市夜景": "都市夜景", "夜晚城市": "都市夜景",
    "街拍": "街拍日常", "日常街拍": "街拍日常",
    "居家": "室内居家", "室内": "室内居家", "私房": "室内居家",
    "校园": "校园青春", "学生": "校园青春", "青春": "校园青春",
    "古装": "古风国风", "汉服": "古风国风", "国风": "古风国风", "古风": "古风国风",
    "动漫": "二次元动漫", "动漫插画": "二次元动漫", "二次元": "二次元动漫", "cosplay": "二次元动漫", "cos": "二次元动漫",
    "赛博朋克": "赛博科幻", "科幻": "赛博科幻", "未来科技": "赛博科幻", "机甲": "赛博科幻",
    "自然": "自然旅拍", "旅拍": "自然旅拍", "风景": "自然旅拍", "户外": "自然旅拍", "旅行": "自然旅拍",
    "职场": "职场商务", "商务": "职场商务", "办公室": "职场商务", "西装": "职场商务",
    "复古": "复古胶片", "胶片": "复古胶片", "怀旧": "复古胶片",
    "美食": "美食静物", "静物": "美食静物", "食物": "美食静物", "产品": "美食静物",
    "其他": "通用", "无明显主题": "通用", "无主题": "通用", "none": "通用",
}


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

_HEADING_HINTS: tuple[tuple[str, str], ...] = (
    ("人物", "character"), ("主体", "character"), ("五官", "character"), ("外貌", "character"),
    ("外观", "character"), ("颜值", "character"), ("发型", "character"), ("妆容", "character"),
    ("角色", "character"), ("人设", "character"), ("皮肤", "character"),
    ("服装", "clothing"), ("穿搭", "clothing"), ("配饰", "clothing"), ("造型", "clothing"),
    ("服饰", "clothing"), ("首饰", "clothing"), ("鞋", "clothing"), ("包", "clothing"),
    ("姿势", "pose"), ("姿态", "pose"), ("站姿", "pose"), ("坐姿", "pose"), ("腿部", "pose"),
    ("动作", "action"), ("手部", "action"), ("手势", "action"), ("动态", "action"),
    ("表情", "expression"), ("神情", "expression"), ("神态", "expression"), ("情绪", "expression"),
    ("场景", "scene"), ("环境", "scene"), ("背景", "scene"), ("道具", "scene"), ("空间", "scene"),
    ("镜头", "camera"), ("构图", "camera"), ("机位", "camera"), ("画幅", "camera"),
    ("视角", "camera"), ("角度", "camera"), ("裁切", "camera"), ("景深", "camera"),
    ("光线", "lighting"), ("光影", "lighting"), ("布光", "lighting"), ("光照", "lighting"),
    ("照明", "lighting"), ("曝光", "lighting"),
    ("画质", "style"), ("风格", "style"), ("质感", "style"), ("色彩", "style"), ("色调", "style"),
    ("调色", "style"), ("氛围", "style"), ("摄影", "style"), ("电影感", "style"), ("配色", "style"),
)

# 2026-12-18 基于 45 篇小黑盒真实帖子样本补充的常用词：
# 覆盖真实提示词里高频出现但原先漏分类的身体方位、版式文字、环境道具与画质表达。
_add("character", (
    "御姐|剑眉|丹凤眼|狭长丹凤眼|身形|高挑|匀称|直角肩|天鹅颈|锁骨线条|面颊|鬓发|发顶|发尾|发丝|发梢|发束|"
    "高马尾|低马尾|马尾|盘发|披肩发|空气刘海|微卷|直发|卷发|发色|发际线|眉形|眉峰|眉眼|眼睑|眼皮|眼尾|眼角|"
    "唇峰|唇珠|下颌线|下颌|脸颊|脸部轮廓|面部轮廓|五官|外貌|外观|体态|体型|皮肤纹理|毛孔|肤色|冷白皮|暖皮|"
    "小麦色|年龄感|成年东亚|东亚女性|成年女性|年轻东亚|少女感|高挑型|肩颈线条|肩线|颈线|锁骨"
), 2.1)

_add("clothing", (
    "毛绒垂耳帽|垂耳帽|猫耳帽|兔耳帽|毛绒帽|腕套|宽腕套|堆堆袜|手拿包|链条包|迷你手拿包|手提包|单肩包|斜挎包|"
    "小方包|手袋|西装裤|职业西装|西装外套|西装长裤|牛仔短裤|毛边牛仔短裤|毛边|背心外套|吊带上衣|挂脖吊带上衣|"
    "抹胸上衣|棉质背心|针织开衫|宽松开衫|短款背心|高腰百褶裙|百褶短裙|层叠长裙|长裙|短裙|连衣裙|半身裙|旗袍|汉服|"
    "和服|制服|校服|卫衣|毛衣|风衣|大衣|夹克|外套|衬衫|T恤|t恤|上衣|背心|吊带|抹胸|开衫|针织|西装|短裤|长裤|"
    "牛仔裤|裤装|丝袜|连裤袜|长袜|短袜|白袜|黑袜|高跟鞋|运动鞋|皮鞋|靴子|凉鞋|拖鞋|木屐|鞋履|鞋子|小皮鞋|眼镜|"
    "墨镜|耳环|耳钉|耳坠|项链|手链|手镯|戒指|手表|帽子|贝雷帽|发箍|发带|发饰|头饰|领带|领结|围巾|丝巾|腰带|皮带|"
    "背包|书包|配饰|饰品|首饰|面料|材质|蕾丝|缎面|丝绸|皮革|牛仔布|针织布|棉质|布料|褶皱|纽扣|拉链|刺绣|印花|"
    "花纹|图案|几何纹样|开叉|高开叉|立领|翻领|圆领|无袖|长袖|短袖|露肩|一字肩|挂脖|高腰|低腰|修身|宽松|紧身|"
    "珍珠|链条|金属配件|流苏|亮片|羽毛|蕾丝边|花边|扣子|花扣|盘扣|袖口|领口|裙摆|衣摆|下摆|腰封"
), 2.25)

_add("pose", (
    "后膝|前膝|左腿|右腿|左脚|右脚|单腿|双腿|膝盖|膝部|脚踝|脚尖|脚跟|脚掌|前脚掌|大腿|小腿|腿部|脚部|"
    "肩部|肩膀|双肩|肩颈|肩头|手臂|小臂|前臂|上臂|手腕|手掌|手部|手指|指尖|指节|关节|上半身|下半身|上身|下身|"
    "躯干|腰腹|腰线|腰臀|胯部|髋部|臀部|背部|后背|脖颈|颈部|头部|面朝|朝向|斜向|纵向|横向|对角线|仰躺|平躺|"
    "侧躺|靠坐|坐姿|站姿|蹲姿|跪姿|卧姿|跪坐|盘腿|交叠|交叉|屈膝|支撑|重心|前倾|后仰|倾斜|侧转|扭转|转向|"
    "转身|回眸|抬头|低头|歪头|侧头|仰头|垂头|俯身|弯腰|弓身|挺直|伸展|蜷缩|站起|坐下|起身|出镜|遮挡|隐藏|"
    "微侧|微倾|微歪|微抬|自然站立|自然坐|双脚"
), 2.0)

_add("action", (
    "手拿|拿着|手持|手握|握持|握住|轻触|触碰|轻抚|抚摸|整理|翻看|低头看|看着|望向|看向|扶住|扶着|搭在|撑在|"
    "靠在|倚靠|端着|提着|拎着|抱着|举着|夹着|咬着|捏着|拨弄|踢|迈步|拿起|放下|打开|挥手|比耶|比心|自拍|拍摄|"
    "整理头发|轻按|按住|抓住|牵着|搂着|抬起|举起|抬至|伸向|伸手|低头查看|低头看手机|撑住|撑开|绕过|按下|翻动|"
    "摆弄|吹拂|飘动|飞舞|散落|飘散|洒落|旋转|移动|行走|走动"
), 2.1)

_add("expression", (
    "神态|神情|表情|嘴角|嘴唇|唇部|微张|轻抿|抿嘴|撅嘴|嘟嘴|蹙眉|皱眉|眉头|眉心|眼神|目光|视线|凝视|直视|"
    "注视|垂眸|低垂|闭眼|闭眸|羞涩|害羞|羞怯|俏皮|甜美|委屈|惊讶|无辜|窘迫|失神|出神|迷离|恍惚|若有所思|"
    "面带微笑|面无表情|情绪|愉悦|开心|微笑|浅笑|笑意|面部呈现|眉头微蹙|嘴唇轻抿|视线向下|眼神略带"
), 2.0)

_add("scene", (
    "周围|身旁|身边|身后|面前|远处|近处|墙面|墙上|墙角|地板|地面|天花板|地毯|床上|床头|床单|被褥|枕头|"
    "沙发|椅子|桌子|书桌|办公桌|餐桌|书架|柜子|置物架|架子|台灯|吊灯|壁灯|落地灯|窗户|窗帘|落地窗|窗台|镜面|镜子|"
    "落地镜|门框|门口|花瓶|鲜花|花束|花朵|花瓣|花枝|植物|绿植|盆栽|树木|树叶|草地|水果|荔枝|食物|杯子|茶杯|"
    "咖啡|书本|书页|纸页|挂画|玩偶|抱枕|毛巾|杂物|道具|摆件|装饰|陈设|家具|木头|木质|大理石|瓷砖|"
    "室内|卧室|客厅|餐厅|厨房|浴室|洗手间|阳台|书房|办公室|教室|走廊|楼梯|楼梯间|电梯|地铁|车厢|车内|街道|街头|"
    "巷子|商店|超市|便利店|咖啡厅|咖啡馆|酒吧|图书馆|公园|花园|海边|沙滩|森林|树林|草地|湖边|河边|泳池|"
    "屋顶|天台|窗前|窗边|窗外|画廊|舞台|影棚|摄影棚|更衣室|酒店|房间|城市|夜景|街景|雨夜|巷口|室外|户外|"
    "室内空间|背景环境|背景为|背景是|场景为|场景是"
), 1.85)

_add("camera", (
    "完整收录|收录|入镜|出画|裁切|画幅|取景|视角|机位|焦段|焦距|光圈|景深|虚化|前景|中景|近景|远景|特写|半身|"
    "全身|肖像|竖版|竖屏|横版|横屏|宽屏|宽幅|竖幅|横幅|方形|画幅比例|比例|布局|居中|中心|偏左|偏右|左侧|右侧|"
    "上方|下方|左上角|右上角|左下角|右下角|画面边缘|边缘|留白|负空间|画面中心|画面中央|占据画面|对角线|三分法|"
    "九宫格|引导线|框景|前景遮挡|透视|空间感|纵深感|对称|非对称|画中画|镜面|反射|倒影|手机屏幕朝|机背|"
    "后置摄像头|摄像头朝向|镜头位于|镜头靠近|镜头从|镜头沿|拍摄角度|镜头角度|正面视角|侧面视角|俯视|仰视|平视|"
    "俯拍|仰拍|顶视|低机位|高机位|机位处于|镜头高度|画面宽度|画面高度|垂直|水平|斜向|拼图|分屏|多格|网格|"
    "9:16|16:9|3:4|4:3|2:3|3:2|1:1|4:5|5:4|2.35:1|完整展示|完整入镜|从头顶到脚"
), 2.05)

_add("lighting", (
    "光线|光影|光照|照明|打光|布光|光源|自然光|日光|阳光|柔光|硬光|侧光|逆光|顺光|顶光|底光|轮廓光|补光|"
    "主光|辅光|环境光|窗光|灯光|闪光灯|直闪|高光|阴影|投影|曝光|过曝|欠曝|明暗|对比度|亮度|昏暗|明亮|暖光|"
    "冷光|暖白|冷白|柔和光|光斑|光晕|反光|映照|照亮|打亮|泛光|金色日光|暖橙|冷青|冷调光|侧逆光|顶侧光|柔光箱|"
    "逆光勾边|透光|背光|补光灯|自然漫射光|漫射光|光感|暖金|斜光|晨光|暮光|光束|光柱|冷蓝光|暖黄灯光|暖灯光|"
    "黄昏光|反光板|柔光罩|顶灯|壁灯|台灯|落地灯|灯笼|烛光|色温|受光|均匀受光|亮部|暗部|光带|光条|冷灰|蓝调|"
    "粉调|暖金色调|冷色调|暖色调|淡粉|暖黄|柔和高光|暖色阳光|冷白光照|暖光环境|冷光环境|高光过曝|阴影细腻"
), 2.05)

_add("style", (
    "整体风格|画面风格|写真风格|摄影风格|视觉风格|审美|画质|质感|氛围|色调|调色|色彩|配色|低饱和|高饱和|冷调|"
    "暖调|色温|冷暖|胶片|胶卷|颗粒|噪点|柔焦|锐化|HDR|hdr|CCD|ccd|千禧|Y2K|怀旧|复古|新中式|国风|东方|日系|"
    "韩系|欧美|法式|杂志|杂志感|editorial|海报|封面|画报|商业精修|精修|磨皮|美颜|滤镜|无滤镜|原片|原相机|"
    "手机直出|手机拍摄|随手拍|抓拍|纪实|生活感|记录感|氛围感|高级感|艺术感|极简|极简主义|唯美|文艺|清新|淡雅|"
    "素雅|浓郁|浪漫|梦幻|未来感|赛博朋克|科技感|社交媒体|社交平台|界面设计|UI设计|纯色|色块|插画|动漫|二次元|"
    "CG|3D渲染|游戏CG|卡通|水彩|油画|素描|线稿|动画|电影感|电影级|写实|超写实|照片级|真实感|逼真|写真|摄影|"
    "人像摄影|商业摄影|时尚摄影|时尚|杂志写真|无文字|无水印|无标志|无logo|无品牌|无任何文字|无可读文字|无字版式|"
    "无字|画面干净|干净|纯净|通透|细腻|柔和|清晰|高清晰|高清|超高清|细节|纹理|胶片感|胶片颗粒|数字噪点|"
    "传感器噪点|配色为|配色以|配色设定|配色方案|色彩关系|色彩搭配|冷灰色调|暖金色调|高级感|氛围感|画面质感|"
    "日系复古|千禧年代|电影写真|写真质感|商业时尚|时尚摄影质感|超清晰"
), 1.95)


# 第二轮：覆盖真实样本中仍漏掉的肢体方位、环境道具、夜景/光线与画质口语表达。
_add("pose", (
    "前腿|后腿|前侧腿|后侧腿|一条腿|另一条腿|另一脚|一脚|前膝|后膝|腰胯|身体中段|偏移|收拢|前伸|迈出|"
    "步伐|跨过|转过去|斜置|向下延伸|伸展|展开|轻搭|屈起|抬高|压低|往里|往外|向一侧|向前探|向后收|贴地|落地|悬空|离地|触地"
), 1.95)
_add("action", (
    "遮唇|遮住|轻搭|扶着|靠住|跨过|迈出|收拢|前伸|展开|偏移|转动|低下|侧过|偏过|仰起|抬起|放低|"
    "放下|移开|贴近|远离|松开|抓握|托起|拨开|撩起|按住|扶稳|撑住|握住|揉|抚摸"
), 2.0)
_add("scene", (
    "四周|集中分布|手边|放置|酒杯|鸡尾酒杯|烛台|玻璃杯|边桌|长椅|茶器|木扶手|饰面|木色|街灯|车灯|"
    "格子窗|大面积|草坪|小孩|散景|夜色|夜景|灯火|车流|路灯|天台边缘|窗框|门廊|玄关|书桌|餐桌|床边|"
    "墙角|天花板|踢脚线|地砖|地板|床品|被褥|枕边|窗帘|纱帘|绿植|花束|花器|杂物|小物件|摆件|装饰物"
), 1.85)
_add("camera", (
    "整幅画面|落地镜|落地镜中|占画面|画面占比|左半|右半|左侧画面|右侧画面|画面上方|画面下方|中间偏|"
    "拖影|运动拖影|镜头外|取景框|视野|畸变|广角拉伸|前景遮挡|画中画|镜中反射|镜面反射|反射画面|"
    "全身入镜|头部至脚部|从头到脚|完整展示|主体占比"
), 2.0)
_add("lighting", (
    "均匀透肤|柔和高光|暖黄光|冷白光|暖光环境|冷光环境|车灯|烛台|烛光|灯光昏黄|暗调光影|高光细节|"
    "暗部细节|阴影细节|面部受光|轮廓受光|明暗对比|光比|逆光勾边|丁达尔|光雾|雾化光|镜面反光|水光"
), 1.95)
_add("style", (
    "空气感|清透|成熟韵味|韵味|知性|优雅|日常感|轻盈|层次感|简洁|精致|包裹感|挑逗感|叙事性|叙事|"
    "故障|glitch|ghosting|高动态范围|动态范围|电影质感|叙事感|高级感|干净通透|画面柔和|写实感|真实感|"
    "去ai感|拒绝ai感|ai感|塑料感|空气刷|磨皮感|锐化感|自然原生|原生感|生活化|胶片感|颗粒感"
), 1.9)


# 第三轮：补齐常见 booru / 英文标签与口语化中文表达，并覆盖此前漏判的镜头、光线、场景词。
_add("character", (
    "1girl|1boy|2girls|2boys|multiple girls|multiple boys|solo|solo focus|1other|no humans|"
    "mature female|mature male|older woman|older man|middle-aged|elderly|young woman|young man|"
    "teenage|twintails|ponytail|bob cut|hime cut|braid|hair bun|ahoge|sidelocks|blunt bangs|"
    "swept bangs|split bangs|hair ornament|heterochromia|colored skin|dark skin|tan|pale skin|"
    "freckles|mole under eye|mole under mouth|sharp eyes|tareme|tsurime|eyebags|"
    "lips|lipstick|eyeshadow|eyeliner|mascara|blush|nail polish"
), 2.0)
_add("clothing", (
    "necktie|bowtie|hair ribbon|hairband|hairclip|scrunchie|choker|pendant|cross necklace|"
    "earring|stud earring|hoop earring|bracelet|anklet|ring|glove|fingerless gloves|mittens|"
    "thighhighs|kneehighs|pantyhose|leggings|tights|stockings|socks|loafer|sneakers|sandal|"
    "slippers|high heels|platform shoes|mary janes|knee boots|ankle boots|rain boots|"
    "kimono|yukata|hanfu|qipao|cheongsam|maid outfit|maid headdress|apron|nurse uniform|"
    "school uniform|sailor dress|serafuku|gym uniform|swimsuit|bikini|one-piece swimsuit|"
    "hoodie|sweatshirt|sweater|cardigan|turtleneck|blouse|polo shirt|tank top|camisole|"
    "tube top|halterneck|off-shoulder|crop top|jacket|blazer|suit|tuxedo|trench coat|parka|"
    "coat|overalls|jumpsuit|romper|trousers|slacks|chinos|jeans|shorts|denim shorts|"
    "miniskirt|pleated skirt|pencil skirt|long skirt|maxi dress|sundress|evening gown|"
    "wedding dress|ribbon|bow|belt|sash|scarf|shawl|coat collar|fur collar|backpack|"
    "handbag|shoulder bag|tote bag|clutch|wallet|umbrella|parasol|fan|hairpin|tiara|crown"
), 1.95)
_add("pose", (
    "arms up|arms behind back|arms behind head|arms crossed|hand on hip|hand on own hip|"
    "hand on own chest|hand in pocket|hands in pockets|hands clasped|hands together|"
    "leaning forward|leaning back|leaning to the side|leaning on|bent over|bowing|"
    "crossed legs|cross-legged|legs together|legs apart|kneeling|on one knee|squatting|"
    "seiza|wariza|indian style|on back|on stomach|on side|lying down|sitting|standing|"
    "walking|running|jumping|tiptoes|on tiptoes|fetal position|stretching|curtsy|"
    "looking back|looking over shoulder|turning around|turning head|tilted head|"
    "head tilt|hand up|hand raised|open hand|clenched hand|fist|waving|salute|"
    "peace sign|v sign|heart hands|finger heart|pointing|spread arms|arm support"
), 1.95)
_add("action", (
    "holding|holding book|holding cup|holding glass|holding phone|holding umbrella|"
    "holding flower|holding fan|holding weapon|holding sword|holding bag|holding food|"
    "eating|drinking|reading|writing|drawing|painting|cooking|baking|shopping|"
    "taking photo|taking selfie|selfie|phone in hand|using phone|texting|listening to music|"
    "playing instrument|playing piano|playing guitar|singing|dancing|sleeping|napping|"
    "brushing hair|brushing teeth|washing face|bathing|showering|dressing|undressing|"
    "opening door|opening window|closing door|tying hair|adjusting clothes|fixing hair|"
    "touching face|touching hair|hand on cheek|chin rest|resting chin|leaning on hand|"
    "wiping|cleaning|pouring|serving|carrying|pulling|pushing|lifting|throwing|"
    "catching|reaching|petting|hugging|kissing|cuddling|holding hands|dancing"
), 1.85)
_add("expression", (
    "open mouth|closed mouth|parted lips|closed eyes|half-closed eyes|wide-eyed|"
    "surprised|shocked|angry|annoyed|sad|crying|tears|teary eyes|smiling|grin|smirk|"
    "laughing|giggling|blush|blushing|embarrassed|shy|nervous|scared|frightened|"
    "serious|stern|expressionless|blank stare|deadpan|sleepy|tired|bored|"
    "confident|smug|proud|determined|focused|gentle|kind|warm smile|soft smile|"
    "looking at viewer|looking away|looking down|looking up|looking to the side|"
    "looking back|eye contact|side glance|glance|staring|gazing|winking|wink|"
    "tongue out|licking lips|pouting|frowning|raised eyebrow|furrowed brow|"
    "sweatdrop|sweat|tears in eyes|red eyes|glowing eyes|sparkling eyes"
), 1.8)
_add("scene", (
    "outdoors|indoors|outdoor|indoor|bed|bedroom|living room|kitchen|bathroom|toilet|"
    "dining room|study|classroom|school|office|hallway|corridor|stairs|staircase|"
    "balcony|rooftop|roof|windowsill|window|curtain|wall|floor|ceiling|door|doorway|"
    "street|sidewalk|alley|crosswalk|city|cityscape|downtown|building|skyscraper|"
    "park|garden|forest|woods|tree|grass|field|meadow|mountain|hill|lake|river|pond|"
    "beach|ocean|sea|waves|island|desert|snowfield|snow|rain|sunset|sunrise|night|"
    "night sky|daytime|day|twilight|dusk|dawn|moon|stars|clouds|sky|"
    "cafe|coffee shop|restaurant|bar|pub|library|bookstore|shop|store|mall|"
    "train|subway|bus|car|taxi|airplane|airport|station|platform|hotel|"
    "shrine|temple|church|castle|ruins|bridge|pier|harbor|pool|swimming pool|"
    "gym|studio|stage|theater|cinema|museum|gallery|zoo|amusement park|ferris wheel|"
    "pillow|blanket|sheet|sofa|couch|chair|desk|table|bookshelf|shelf|cabinet|"
    "lamp|chandelier|candle|flower|flowers|flowerpot|vase|plant|potted plant|"
    "book|books|cup|mug|glass|tea|coffee|food|cake|fruit|mirror|frame|painting|poster"
), 1.75)
_add("camera", (
    "full body|upper body|lower body|cowboy shot|close-up|extreme close-up|"
    "portrait|headshot|bust shot|medium shot|wide shot|long shot|establishing shot|"
    "from above|from below|from side|from behind|from front|front view|side view|"
    "back view|three-quarter view|dutch angle|low angle|high angle|eye level|"
    "bird's eye view|worm's eye view|overhead shot|over-the-shoulder|"
    "depth of field|shallow depth of field|blurry background|bokeh|fisheye|"
    "panorama|wide angle|telephoto|macro|tilt shift|motion blur|lens flare|"
    "aspect ratio|1:1|16:9|9:16|3:4|4:3|2:3|3:2|4:5|5:4|2.35:1|"
    "centered|rule of thirds|symmetry|symmetrical|diagonal composition|"
    "framing|foreground|background blur|subject in center|"
    "looking at camera|facing camera|profile|three quarter|full-length|half-length|"
    "handheld|screenshot|selfie angle|high angle shot|low angle shot"
), 1.9)
_add("lighting", (
    "backlighting|backlight|rim light|rim lighting|soft lighting|soft light|hard light|"
    "sunlight|moonlight|candlelight|neon light|neon lights|studio lighting|studio light|"
    "natural light|natural lighting|window light|volumetric lighting|god rays|"
    "light rays|light beams|lens flare|shadows|shadow|high contrast|low key|high key|"
    "warm light|cool light|cool lighting|warm lighting|golden hour|blue hour|"
    "dramatic lighting|moody lighting|ambient light|fill light|key light|"
    "spotlight|glowing|glow|illuminated|silhouette|chiaroscuro|"
    "overexposed|underexposed|diffused light|dappled light|sunbeam"
), 1.85)
_add("style", (
    "masterpiece|best quality|high quality|highres|absurdres|ultra detailed|highly detailed|"
    "detailed|ultra-detailed|8k|4k|uhd|fhd|hdr|raw photo|dslr|professional photography|"
    "award winning|trending on artstation|artstation|pixiv|wallpaper|official art|"
    "photorealistic|hyperrealistic|realistic|photo-realistic|cinematic|film grain|"
    "film photography|35mm|polaroid|vintage|retro|nostalgic|anime|manga|illustration|"
    "digital art|concept art|watercolor|oil painting|acrylic|pastel|colored pencil|"
    "sketch|line art|lineart|monochrome|greyscale|grayscale|sepia|"
    "3d render|3d|render|cgi|cg|cell shaded|cel shading|toon|cartoon|chibi|"
    "fantasy|sci-fi|cyberpunk|steampunk|gothic|baroque|minimalist|"
    "no text|no watermark|no logo|no signature|textless|clean background|"
    "sharp focus|crisp|clear|detailed background|simple background|"
    "aesthetic|stylish|elegant|beautiful|gorgeous|stunning|amazing"
), 1.75)

_COMPILED_RULES: dict[str, list[tuple[Any, float, str]]] = {}
for _key, _entries in _RULES.items():
    _compiled: list[tuple[Any, float, str]] = []
    _best_weight: dict[str, float] = {}
    for _term, _weight in _entries:
        _term = _term.strip().lower()
        if not _term:
            continue
        if _weight > _best_weight.get(_term, 0.0):
            _best_weight[_term] = _weight
    for _term, _weight in _best_weight.items():
        if re.search(r"[a-z]", _term):
            _pattern: Any = re.compile(r"(?<![a-z0-9])" + re.escape(_term) + r"(?![a-z0-9])")
            _compiled.append((_pattern, _weight, _term))
        else:
            _compiled.append((_term, _weight, _term))
    _COMPILED_RULES[_key] = _compiled

_OPEN_BRACKETS = "（(【["
_CLOSE_BRACKETS = "）)】]"
_BREAK_CHARS = "。！？!?；;"
_COMMA_CHARS = "，,"
_SENTENCE_RE = re.compile(r"[。！？!?；;]")
_HEADING_BRACKET_RE = re.compile(r"^[【\[]\s*([^】\]]{1,24})\s*[】\]]$")
_HEADING_NUMBERED_RE = re.compile(r"^\d+\s*[.、．｜|)）]\s*[^。！？!?，,]{1,28}$")
_PLAIN_HEADING_EXACT = {
    "人物", "主体", "外貌", "外观", "服装", "服饰", "配饰", "姿势", "姿态", "动作",
    "表情", "神态", "场景", "环境", "背景", "道具", "构图", "镜头", "视角", "光线",
    "光影", "氛围", "风格", "画质", "色彩", "色调", "配色", "角度",
}
_HEADING_TOKEN_RE = re.compile("|".join(sorted({
    *[word for word, _ in _HEADING_HINTS],
    "整体", "局部", "画面", "主体", "身体", "细节", "描述", "特征", "设定", "风格",
    "氛围", "重点", "提示词", "文案", "语言", "设计", "关系", "元素", "方式", "角度",
    "机位", "画幅", "拍摄", "人物", "人设", "场景", "服装", "服饰", "配饰", "姿势",
    "姿态", "动作", "表情", "神态", "情绪", "光线", "光影", "光照", "色彩", "色调",
    "配色", "背景", "环境", "空间", "质感", "画质", "线条", "比例", "结构", "位置",
    "方向", "尺寸", "范围", "内容", "规范", "指南", "参数", "要求", "说明", "补充",
    "示例", "效果", "表现", "层次", "构图", "镜头", "视角", "装饰", "道具", "材质",
    "颜色", "妆容", "发型", "五官", "外观", "外貌", "体态", "体型", "气质", "题材",
    "曝光", "景深", "对焦", "焦距", "焦段", "光圈", "滤镜", "胶片", "噪点", "颗粒",
    "清晰度", "分辨率", "竖版", "横版", "竖屏", "横屏", "三视图", "多视图", "腿部",
    "手部", "足部", "脚部", "头发", "面部", "皮肤", "眼妆", "唇妆", "穿搭", "造型",
    "款式", "面料", "图案", "留白", "前景", "光效", "光源", "光位", "状态", "动线",
    "视线", "朝向", "焦点", "四肢", "躯干", "头身", "去ai感", "ai感", "肤色", "皮肤质感",
}, key=len, reverse=True)))
_HEADING_CONNECTORS_RE = re.compile(r"[与和及或、/·・\s\-—_：:()（）【】\[\]0-9a-zA-Z]+")


def _heading_residual(text: str) -> str:
    plain = text.strip().lower()
    plain = _HEADING_CONNECTORS_RE.sub("", plain)
    return _HEADING_TOKEN_RE.sub("", plain)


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
    # 纯文本小标题必须明显是“栏目名”，不能把「直视镜头」「自然坐姿」这类
    # 短正向片段误当标题整行丢掉（历史词库片段重分类时尤其明显）：
    # 去掉连接符和分类/结构词后必须不剩实义内容。
    if (
        len(stripped) <= 16
        and not any(ch in stripped for ch in "，,。！？!?；;：:")
        and _heading_hint(stripped)
    ):
        if stripped in _PLAIN_HEADING_EXACT:
            return True
        return _heading_residual(stripped) == ""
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


_WEIGHT_TOKEN_RE = re.compile(r"[\(\（]\s*([^\(\)（）]+?)\s*[:：]\s*-?\d+(?:\.\d+)?\s*[\)\）]")
_LORA_TAG_RE = re.compile(r"<(?:lora|lycoris|hypernet):[^>]+>", re.I)


def _normalize_clause_for_match(clause: str) -> str:
    """统一英文大小写、剥掉括号权重与 LoRA 标签，方便规则命中。"""
    text = _LORA_TAG_RE.sub(" ", str(clause or "").lower())
    for _ in range(3):
        updated = _WEIGHT_TOKEN_RE.sub(r"\1", text)
        if updated == text:
            break
        text = updated
    return re.sub(r"\s+", " ", text).strip()


def _score_clause(clause: str, hint: str) -> tuple[str, float]:
    low = _normalize_clause_for_match(clause)
    if not low:
        return (hint if hint else ""), 0.0
    scores = {key: 0.0 for key in CATEGORY_KEYS}
    # 行内方括号小标题（如 [画面构图] / [人物姿势] / [光线氛围]）作为本分句的强提示
    lead = re.match(r"^\s*[\[【]\s*([^\]】\n]{1,24})\s*[\]】]\s*", low)
    if lead:
        lead_hint = _heading_hint(lead.group(1))
        if lead_hint:
            hint = lead_hint
    if _ASPECT_RE.search(low):
        scores["camera"] += 2.2
    if re.search(r"(?<![a-z0-9])\d+(?:\.\d+)?\s*mm(?![a-z0-9])", low):
        scores["camera"] += 2.2
    if re.search(r"(?<![a-z0-9])f\s*/\s*\d", low):
        scores["camera"] += 1.8
    if re.search(r"(?<![a-z0-9])iso\s*\d+", low):
        scores["camera"] += 1.8
    # 正向提示里的“无文字/无水印/无品牌标识”等约束属于画面质感/风格，归到 style；
    # 否则容易被新增的 layout 文字排版词误吸走。
    if re.search(
        r"(?:无|没有|不含|不要|避免|不得出现|不能出现|no\s+|without\s+|avoid\s+)[^，,。；;]{0,12}"
        r"(?:文字|文本|水印|标志|标识|logo|品牌|字幕|广告|签名|花束|杂字|text|watermark|signature|logo)",
        low,
    ):
        scores["style"] += 3.2
    # 标题/文字排版类内容本身不单独成类，归入画质风格（海报/封面/版式表达）。
    if re.search(r"(?:主标题|副标题|大标题|小标题|标题文字|文字内容|文本内容|排版|字体|印章|诗句|页码|文字标签)", low):
        scores["style"] += 2.2
    if re.search(r"标题\s*[:：]?\s*[「“『《\"']", low):
        scores["style"] += 2.4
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
        # 无匹配且无段落提示时返回空分类，由拆分逻辑结合上下文兜底，绝不丢正文。
        return (hint if hint else ""), 0.0
    return best, scores[best]


def split_positive_prompt(text: str) -> list[tuple[str, str]]:
    """把一条完整正向提示词拆成 (分类 key, 片段正文)，按固定分类顺序返回。

    反向提示词不要调用本函数；数据库里反向提示词 category 保持为空。
    未命中规则但处在同段落内（上一句已分类且没有句末断句）的分句沿用上一句分类；
    全部无法归类的文本返回空列表，由调用方决定拒绝保存或按补充词处理。
    """
    source = str(text or '').strip()
    if not source:
        return []
    buckets: dict[str, list[str]] = {key: [] for key in CATEGORY_KEYS}
    previous = ''
    for clause, hint, reset in _iter_clauses(source):
        category, score = _score_clause(clause, hint)
        if score <= 0 and not hint and previous and not reset:
            category = previous
        if reset and not hint:
            previous = ''
        else:
            previous = category
        if not category:
            continue
        buckets.setdefault(category, []).append(clause)
    out: list[tuple[str, str]] = []
    for key in CATEGORY_KEYS:
        parts = buckets.get(key) or []
        if not parts:
            continue
        fragment = '，'.join(parts).strip('，,。；; ')
        if fragment:
            out.append((key, fragment[:8000]))
    return out
