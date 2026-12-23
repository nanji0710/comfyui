# ComfyUI Workbench · UI 重构方案

> 2026-12-23 · 范围：PC 管理页（`comfyui-workbench/mobile/admin.html|admin.js`）、Android App（`android/.../ui/*.kt`）、手机网页/PWA（`comfyui-workbench/mobile/index.html|style.css|app.js`）
> 不改后端接口与数据模型；所有改动以“视觉与代码结构”为主。
>
> **视觉方向（2026-12-23 确认）**：PC 管理页按第 4 节落地为浅/深中性表面 + 蓝色强调的后台风格（原型 `docs/mockups/ui-redesign.html`）；**Android App 采用整体 iOS 27 风格**（原型 `docs/mockups/ui-redesign-ios27.html`，规范见 5.2）；手机网页随后端管理页共享令牌。
>
> **液态玻璃参考（2026-12-23 更新）**：悬浮层的玻璃效果参考项目 LootArchive（`ui/liquidglass/`，Kyant Backdrop AGSL 效果链：捕获层 + vibrancy + blur + lens + 高光 / 内阴影 / 色散 + 按压放大 + 跟手高光 + 可拖拽选中块）。原型已同步该效果；真机参数与捕获层纪律见 5.2。

## 1. 现状盘点

### 1.1 PC 管理页（桌面浏览器为主，手机浏览器可降级使用）

| 维度 | 现状 |
|---|---|
| 技术 | 单文件 `admin.html`（内联 ~570 行 `<style>`）+ `admin.js`（2251 行原生 JS，字符串拼 `innerHTML`），无构建、无框架 |
| 布局 | 名为 `.sidebar` 实为**顶部横向导航**：概览 / 账号 / 模板与提示词 / 连接与公网 / 系统维护；`#hash` 切换 `data-panel` |
| 信息架构 | 概览=运行状态+最近运行两列；内容页把「已发布模板」「提示词库（新建/编辑/筛选/表格）」堆在一页；系统页四卡两列（模型与空间、磁盘清理、备份、日志） |
| 视觉 | 仅深色；橙色主色 `#ff7a45` + 冷蓝底光；卡片 16px 圆角 |
| 数据 | 8 个独立轮询器（状态 3s、运行 8s、公网 5s、账号 15s、模板/模型/磁盘 30s、词库 20s）；「刷新」一次性并发拉 11 个接口，**不区分当前面板** |
| 响应式 | ≤860px 表格转卡片、表单单列，可勉强在手机用；管理页同时被手机网页的「管理」页签以 `iframe` 嵌入 |

主要问题：
1. **视觉语言与 App 完全割裂**：管理页是“深色 + 橙色”，Android 是“浅/深色 + 蓝色 iOS 分组”，手机网页是“深色 + 靛紫”，三套品牌色、三套圆角/阴影/字体规范。
2. **导航不适合桌面后台**：顶部横向导航在 1380px 宽度下浪费首屏；缺少侧栏让层级（模板 vs 提示词库）无法展开。
3. **面板过载**：`模板与提示词` 一个面板里同时是表格、编辑器、筛选栏和两段说明文字，滚动很长；`系统维护` 四张卡高度差极大。
4. **轮询粗暴**：不管当前看哪个面板，8 个轮询器全开；「刷新」一次拉全部；每张卡各自显示“更新于”。
5. **代码**：样式、结构、逻辑全混在 HTML 字符串里；`style="..."` 散落；`<th style="width:...">` 写死列宽；没有组件抽象；CSP 下内联样式也难以收紧。
6. **命名与品牌**：Android `applicationId` 之外 `android:label="像素光束"`，页面标题却是“工作台 / 工作台管理”，三者不统一。

### 1.2 Android App（Kotlin + Jetpack Compose，ui 目录约 19.7k 行）

| 维度 | 现状 |
|---|---|
| 设计体系 | `Design.kt` 的 `GlassColors`（浅/深两套语义色，主色蓝 `#0A7CFF`）+ `liquidGlass()` 修饰符 + `Glass.kt` 控件 + `IosComponents.kt` 分组列表组件；已从“液体玻璃”演进为“方案 B 秩序与轻盈”纯色分组风格 |
| 导航 | 4 个一级 Tab：创作 / 作品 / 任务 / 我的；`AppRoot` 内手写 `tab + subStack + detail` 状态机（无 Navigation 库）；二级页覆盖在主页之上保持底层状态 |
| 首页（创作） | 大标题 + 线路胶囊 + 头像 → 连接状态卡（角色/剩余张数/全局刷新）→ 实况任务轮播卡 → 「开始创作」推荐大卡 + 2 列（宽屏 3 列）等高模板卡 → 三个工具入口（提示词库/反推/小黑盒）→ 最近作品横滑 |
| 表单页 | `TemplateFormScreen` 3008 行，单个主 Composable 约 1279 行；顶栏返回 + 底部生成栏；同一页内切换 `Form / Generating` 视图（进度步骤、结果、失败） |
| 管理 | `Admin.kt` 1401 行原生管理中心（概览/模板/账号/公网，3s 轮询 status），与 PC 管理页是**两套独立实现**；手机网页的管理页签又直接 `iframe` 加载 `admin.html` |
| 我的 | 切换账号、管理中心、提示词库、缓存、主题、通知、连接、更新、退出 |

主要问题：
1. **设计体系残留与命名债**：`Glass*`、`GlassTone.Mint`（实际是蓝色）、`liquidGlass()` 已不是玻璃；`Design.kt` 里 `bodyBrush / specularTop / drawRadialLight` 等旧玻璃绘制代码已不再使用；`LiquidGlass.kt` 的 `fadeIntoPageBottom` 是空实现（直接 `return this`）。新成员阅读成本高。
2. **巨型 Composable**：`AppRoot` 单函数 800 行；`TemplateFormScreen` 主函数 1279 行、另有多个 250–600 行函数；状态、网络请求、布局全部内联，改一处易牵连。
3. **硬编码样式**：1734 处 `.dp`、387 处 `.sp`、`fontSize = ` 字面量 300+ 处（表单页 61 处）；没有 Typography / Spacing / Dimens 令牌，字号与间距靠手写。
4. **图标手绘**：`Design.kt` 用 Canvas `when` 画了 40+ 个线性图标（近 500 行），维护成本高且无法复用 Material 图标资源。
5. **管理能力重复且不完整**：Android 管理中心只有概览/模板/账号/公网，提示词库、备份、磁盘清理、日志仍要回 PC；PC 管理页的 iframe 嵌入在 App 内没有。
6. **首页信息密度偏高**：首屏同时有连接状态卡（含刷新按钮）、实况任务卡、推荐卡，真正的“选工作流”被推到第二屏；工具入口三个玻璃按钮并排但颜色语义不统一（紫/紫/蓝）。

### 1.3 手机网页 / PWA

- 深色靛紫主题（`--accent: #7b8cff`），底栏使用 **emoji 图标**（🎨🖼️📋⚙️🛠️），与 App 的线性图标完全不同。
- 功能上是 App 的简化镜像（模板/表单/图库/队列/设置 + iframe 管理），模板表单带参数预设、参考图、反推、词库抽卡。
- 与 App、管理页共享的只有后端接口，**没有任何共享样式/令牌**。

### 1.4 三端横向对比

| | PC 管理页 | Android App | 手机网页 PWA |
|---|---|---|---|
| 主题 | 仅深色 | 浅色/深色跟随系统 | 仅深色 |
| 主色 | 橙 `#ff7a45` | 蓝 `#0A7CFF` | 靛紫 `#7b8cff` |
| 表面 | 深灰卡片 + 橙描边 | 白卡 + 细描边 + 轻投影 | 半透明玻璃卡 |
| 图标 | 内联 SVG | 手绘 Canvas 线性 | emoji |
| 字体 | 13.5px 基准 | Material 默认 + 大量手写字号 | 默认 |
| 圆角 | 16 / 11 | 12 / 14 / 16 / 22 / 24 | 未成体系 |

## 2. 重构目标与原则

1. **一套设计令牌，三种表面**：以 Android 现有“方案 B 秩序与轻盈”为基准（中性表面 + 单一蓝色强调 + 语义色 + 浅/深两套），输出一份 `design-tokens`（JSON/CSS 变量 + Compose 常量），三端都从它派生。
2. **PC 管理页是桌面后台**：左侧栏导航、信息分层、表格优先、按面板加载；手机浏览器只是降级可用。
3. **App 是创作主入口**：保持现有四 Tab 与首页流程，重点做代码拆分与视觉一致性，不推翻交互。
4. **手机网页定位为“免安装网页版”**：共享令牌与图标风格，功能与 App 对齐但不追求像素级一致。
5. **不碰后端**：接口、权限、缓存策略不变；遵守“修改前端资源同步更新 `?v=` 与 `sw.js` 版本”的约定。

## 3. 设计基础层（先做，三端共用）

### 3.1 令牌定义

- **颜色**：以 `Design.kt` 的 `GlassColors` 为准，收敛为语义名：`bg / surface / surface2 / surface3 / line / lineStrong / text / text2 / text3 / primary / primarySoft / primaryInk / ok / warn / danger / info / purple + 各自 soft/ink`。管理页与手机网页用 CSS 变量映射同一组值，支持 `prefers-color-scheme` 浅/深切换（管理页默认跟随系统，可手动切换并记住）。
- **字体**：定义 7 档 `display / title / headline / body / callout / caption / mono`（字号、行高、字重），Compose 用 `Typography`，CSS 用 `.t-display … .t-caption` 工具类，消灭 `fontSize = 13.sp` 这类字面量。
- **间距与圆角**：4pt 栅格 `space 4/8/12/16/20/24/32`；圆角 `r-sm 10 / r-md 14 / r-lg 18 / r-pill 999`。
- **阴影**：`elev-0/1/2` 三档，统一给卡片和悬浮底栏。
- **液态玻璃**：捕获层 + `vibrancy / blur / lens / highlight / innerShadow / chromaticAberration` 效果链参数，以及 `lg-tint / lg-strong / lg-edge / lg-stroke / lg-spec / lg-shadow / lg-inner` 玻璃令牌（浅/深两套，规格见 5.2.1，参考项目 LootArchive）。
- **动效**：`fast 140ms / base 220ms`，弹簧仅用于底栏指示器与按压反馈。

### 3.2 品牌与命名统一

- 对外统一使用 **ComfyUI Workbench / 工作台**（App 名 `像素光束` 是否保留由产品确认；建议至少把页面标题、登录页、关于页统一为“工作台”）。
- Compose 中把 `Glass*` 重命名为 `Wb*`（`WbColors / WbButton / WbCard / WbSurface`），`GlassTone` → `WbTone { Surface, Subtle, Primary, Danger }`，删除 `Mint` 别名与未使用的玻璃绘制代码。**这一步纯机械重命名，单独一个提交，便于审阅。**

### 3.3 图标

- Android：保留现有线性风格，但抽成独立 `WbIcons.kt` 或迁移到 `androidx.compose.material:material-icons-extended` 子集（推荐后者，减少 500 行手绘代码；若包体敏感则保留现有路径、按需缓存 Path）。
- 管理页与手机网页：内联 SVG 统一 24 栅格、1.8 线宽，与 App 图标语义对齐；手机网页底栏 emoji 全部替换为 SVG。

## 4. PC 管理页重构

### 4.1 信息架构

```
工作台管理
├─ 概览        运行状态（GPU/显存/内存/队列）+ 最近运行（筛选/搜索/取消）
├─ 模板        已发布模板列表（搜索、参数数、更新时间、详情展开、重命名、删除）
├─ 提示词库    词库（筛选/搜索/批量操作/新建编辑）+ 主题状态与补全（二级 Tab：词库 / 主题与搭配）
├─ 账号        创建账号 + 账号卡片（角色、可见工作流、改密、踢下线、禁用、删除）
├─ 连接与公网  访问地址（局域网/固定/Tailscale）+ 公网试用（线路选择/开启/关闭）
└─ 系统        模型与空间 / 磁盘清理 / 备份与恢复 / 日志（卡片分区，日志可全屏抽屉）
```

- 把「模板与提示词」拆成两个一级入口，解决面板过长。
- 左侧栏（固定 232px，可折叠到 64px 图标栏）：品牌、导航、底部当前账号与退出/切换主题；顶部条只保留页面标题、副标题、自动刷新状态、刷新按钮。
- 概览页顶部增加一行 KPI 磁贴：队列数、GPU、显存、磁盘占用、今日生成数；下方左「最近运行」宽表 + 右「运行状态」窄卡（桌面 8:4 栅格）。
- 列表行操作收进“…”菜单（与现有 `action-menu` 一致），危险操作保留确认弹窗。

### 4.2 交互与性能

- **按面板加载**：进入哪个面板才拉对应数据；`POLLERS` 按 `panel` 归属，切走即停；概览 3s 状态仅在概览可见或有活跃运行时轮询；`refresh` 只刷新当前面板 + 全局状态。
- **URL 深链**：`#overview / #templates / #prompts?tab=packs / #accounts / #connection / #system?card=logs`，支持浏览器前进后退。
- **局部更新**：运行列表、提示词列表做签名比对后只替换变化行（现状已有 `templatesSignature`，推广到其他表）；提示词/账号使用轻量事件委托，避免整块 `innerHTML` 重建导致输入框失焦。
- **表单**：提示词编辑器从“表格上方展开”改为右侧抽屉（宽 480px），桌面端不挤压列表，移动端自动变全屏 Sheet。
- **响应式**：≤1024px 左侧栏折叠为图标栏；≤860px 退化为顶部栏 + 卡片列表（保留现有表格转卡片逻辑）。

### 4.3 代码组织

保持“零构建、插件目录直接可服务”的约束，用原生 ES Modules：

```
mobile/admin/
├─ admin.html          仅结构 + <link> / <script type="module">
├─ admin.css           令牌变量 + 组件类（由 tokens.css 派生）
├─ api.js              fetch 封装、错误处理、401 跳转
├─ store.js            面板状态、轮询调度、乐观刷新
├─ components/         toast、modal、drawer、table、menu、badge、copy
└─ panels/             overview.js / templates.js / prompts.js / accounts.js / connection.js / system.js
```

- 令牌来源：仓库新增 `design/tokens.json`，用 `tools/gen_tokens.py` 生成 `mobile/tokens.css` 与 `android/.../ui/Tokens.kt`（或手写保持一致，用自检测试校验关键色值一致）。
- 移除 HTML 内联 `<style>` 与 `style="..."`，列宽改用 CSS 类。
- 保留自绘 toast / 确认框 / 输入框弹层，统一 `wbConfirm / wbInput / wbNotify` 入口。

## 5. Android App 重构

### 5.1 代码结构（优先，收益最大）

目标：每个文件 < 400 行，每个 Composable < 150 行；页面只负责布局，状态与请求下沉。

```
ui/
├─ design/    Tokens.kt(颜色/字体/间距/圆角) WbIcons.kt WbComponents.kt(按钮/卡片/输入/弹层) WbTheme.kt
├─ nav/       Route.kt(sealed: Main(tab), Template(id), Prompts, Admin, Connection, Update, XhhFeed) AppNavState.kt
├─ home/      HomeScreen.kt HomeState.kt HomeSections.kt(Head/ServiceCard/LiveTask/Featured/Grid/Tools/Recent)
├─ template/  TemplateFormScreen.kt FormState.kt FormSections.kt(ChoiceField/ParamField/ReferenceImage/PromptDraw/Presets)
│             GeneratingView.kt RunningBody.kt DoneBody.kt FailedBody.kt
├─ gallery/   GalleryScreen.kt GalleryViewer.kt GalleryState.kt
├─ queue/     QueueScreen.kt
├─ profile/   ProfileScreen.kt ConnectionScreen.kt
├─ prompts/   PromptLibrary.kt PromptPacks.kt ReverseTagger.kt
├─ admin/     AdminScreen.kt AdminAccounts.kt AdminTemplates.kt AdminRemote.kt
└─ xhh/       XhhFeedScreen.kt XhhImport.kt
```

- `AppRoot` 收敛为：路由分发 + 登录/改密门禁 + 全局错误弹窗 + 底栏；把会话/账号切换逻辑抽到 `AppSession`（仍可保留在 `AppRoot` 外层，不强行引入 ViewModel）。
- 导航可继续用手写状态机（改动小、不引入依赖），或引入 `navigation-compose`（需处理二级页保活，建议先保持手写，抽成 `AppNavState` 后未来可替换）。
- 表单页拆分：`FormState` 持有参数值/草稿/预设/抽卡/参考图；`GeneratingView` 拆出 Running/Done/Failed/Cancel 四个文件。

### 5.2 视觉与交互调整（整体 iOS 27 方向）

视觉原型：`docs/mockups/ui-redesign-ios27.html`（风格规范 + 创作首页 / 模板表单 / 作品页 / 我的；悬浮层已按 LootArchive 液态玻璃效果更新，可按住拖动查看跟手高光与底栏选中块拖拽）。整体语言对齐 iOS 27：**原有素色背景 → 实底圆角分组卡片 → iOS 控件（蓝主按钮 / 浅灰次按钮 / 圆角输入框 / 灰底白滑块分段 / 绿色开关）→ 液态玻璃悬浮层（底栏、操作条、线路胶囊、工具入口、返回/刷新/搜索按钮）**。背景保持 `Background.kt` 原有素色渐变，不加光斑；内容卡片保持实底，液体玻璃只用于悬浮控件。

| 层级 | 用途 | 关键规范 |
|---|---|---|
| 页面底 | 全屏底色 | 原有三段浅灰 / 深灰渐变 + 右上角极淡蓝色空气感，不变 |
| 内容层 | 模板卡、推荐卡、实况任务卡、设置分组、作品缩略图 | 实底圆角 18–22dp + 细描边 + 轻投影；实况任务卡保留原蓝渐变实底 |
| 控件层 | 主按钮、次按钮、输入框、分段、开关、徽章 | iOS 蓝 `#0A7CFF` 实底主按钮（次级强调动作可选 LootArchive 的 tint 玻璃按钮，白字）；浅灰次按钮；输入框聚焦蓝描边 + 光晕；分段灰底白滑块；开关绿色 |
| 悬浮层 | 底部胶囊栏、表单底栏、作品操作条、线路胶囊、搜索/返回按钮、工具入口 | 液态玻璃：`vibrancy + blur + lens`；底栏/操作条 blur 8dp + lens 24dp，按钮/图标钮/胶囊 blur 2dp + lens(12dp,24dp)；选中块按下时 lens(10dp,14dp) + 色散；容器染色（底栏浅 `#FBF9F6 14%` / 深 `#121212 14%`，按钮浅 white 45% / 深 `#121212 40%`）+ 高光 / 内阴影 / 投影 |

- 页面骨架：大标题 28–30 → 分组内容 → 悬浮玻璃底栏 / 操作条；滚动后标题栏收为玻璃条，底栏叠在内容之上（内容从玻璃下方滚过被模糊折射），内容底部留 110–136dp 内边距与渐隐。
- 真机实现约束（参考项目 LootArchive 的 `ui/liquidglass/`）：液态玻璃走 Kyant Backdrop AGSL 效果链——整页 `rememberLayerBackdrop { drawRect(背景); drawContent() }` 捕获层 + `vibrancy() → blur() → lens()` + 高光 / 内阴影 / 投影 / 色散，按压缩放 + 跟手白光（`InteractiveHighlight`，API 33+ RuntimeShader，低版本降级常量白光）。注意 comfyui 0.9.0 曾因本机 Android 14 + Adreno 750 上该库效果链静默失效而回退到「graphicsLayer 截层 + 系统 `RenderEffect` 模糊 + 渐变材质」（commit `eae4c11`），落地前先在本机复验；若不通过保留现有回退材质，但视觉规格仍按 5.2.1 执行。
- 捕获层纪律：整页只建一层捕获层，悬浮件从中采样；页面内按钮用局部捕获层（画渐变底），不直接采样页面层（自采样）；**玻璃不放进转场 / 共享元素图层**（LootArchive v7.2.1 层引用成环闪退的教训）；静态卡片保持「半透明 + 描边」不做模糊。
- 动效：按压放大（`1 + 4dp/高度` ≈ 1.08）+ 跟手高光 + 位移 tanh 阻尼（`spring(0.5, 300)`）；底栏选中块可横向拖拽，松手弹簧吸附，按下时 lens(10dp, 14dp) + 色散增强并切换实心图标（参考 `DampedDragAnimation` / `LiquidBottomTabs`）；Sheet 弹簧缩放入场。
- 首页减负：`ServiceCard` 压缩为一行玻璃胶囊（状态点 + 服务器 + 角色 / 剩余张数 + 圆形刷新按钮）；实况任务卡保留原蓝渐变实底、压缩为紧凑条，仅在有活跃任务时出现；「开始创作」上移，工具入口统一圆形彩色图标 + 玻璃胶囊；推荐卡与模板卡保持实底卡片。
- 表单页：数量分段与「生成」主按钮合并进悬浮玻璃底栏；输入类控件为 iOS 风格实底；锁定参数弱化展示。
- 作品页：底部悬浮胶囊操作条（选择 / 分享 / 保存 / 删除），缩略图保持实底。
- 我的页：iOS 设置分组列表（圆角分组、左侧 30dp 彩色语义图标、右侧值 / 箭头 / 开关），退出登录单独成组红字。
- 管理中心定位为“轻管理”：保留概览/模板/账号/公网；备份、磁盘清理、日志、主题补全等重操作提示“在电脑管理页完成”，并提供“在浏览器打开管理页”入口（用现有 HTTPS 线路）。不再在 App 内重复实现 `admin.html` 的全套能力。
- 统一各页空状态（`EmptyState`）、加载态（`Loading`）、错误态（内联提示 + 重试），减少零散 Toast。
- 全量替换 `fontSize = xx.sp` 为 `MaterialTheme.typography.*` 或令牌；`.dp` 改用 `WbSpacing.*`（至少新增代码遵守，存量分批替换）。

#### 5.2.1 液态玻璃规格（参考 LootArchive `ui/liquidglass/`）

| 组件 | 效果链（Kyant Backdrop） | 容器染色 / 备注 |
|---|---|---|
| 底栏 / 表单底栏 / 作品操作条 / 线路胶囊 | `vibrancy() → blur(8dp) → lens(24dp)` + Highlight + InnerShadow + Shadow | 浅 `#FBF9F6 14%` / 深 `#121212 14%`；高 64–68dp、圆角胶囊、`ContinuousCapsule` |
| 底栏选中块 | `lens(10dp, 14dp) × 按压进度`，`chromaticAberration = true`，Shadow + InnerShadow | 按下放大（内容 1.2×），选中图标走采样层染主色并换实心图标 |
| 玻璃按钮 / 圆形图标钮 / 筛选胶囊（工具入口） | `vibrancy() → blur(2dp) → lens(12dp, 24dp)` + InteractiveHighlight | 按钮浅 white 45% / 深 `#121212 40%`；可选 `tint`（`BlendMode.Hue` + 75% 染色）用于主动作；图标钮 40dp、chip 32dp |
| 弹窗 / 底部 Sheet | `colorControls(brightness, saturation 1.5) → blur → lens(24dp, 48dp)` + Highlight.Plain + scrim | scrim 浅 23% / 深 56%；弹簧缩放入场，退场快速 |
| 按压反馈 | 放大 `lerp(1, 1 + 4dp/高度, progress)` + 跟手白光（RuntimeShader，API 33+）+ 位移 `tanh` 阻尼 | 弹簧 `spring(0.5, 300)`；减弱动效时退化为瞬时 |
| 降级 | Android 12/12L → 半透明实体；「省电」视效 → 实色面板；「减弱动效」→ 无弹簧 | 降级样式保持同样的圆角、描边与可读性 |

- 实现文件参考（LootArchive）：`LiquidGlassBackground.kt`（捕获层 / `LocalPageBackdrop`）、`LiquidGlassBottomBar.kt`（底栏 + 可拖拽选中块 + 分段）、`LiquidGlassButton.kt` / `LiquidIconButton.kt` / `LiquidFilterChip.kt`、`LiquidDialog.kt`、`LiquidToggle.kt`、`InteractiveHighlight.kt`、`DampedDragAnimation.kt`。
- 视觉原型对应：`docs/mockups/ui-redesign-ios27.html` 风格规范页「液态玻璃」卡与四个页面样张（底部悬浮已改为覆盖内容，可按住拖动查看跟手高光；底栏选中块可横向拖拽）。

## 6. 手机网页 / PWA 重构

- 引入与管理页共享的 `tokens.css`，主色改蓝、与 App 对齐；保留深色为默认，支持浅色跟随系统。
- 底栏 emoji → SVG 线性图标；顶栏/操作栏/弹层样式复用同一套组件类。
- `app.js` 2840 行按页面拆分（`views/list.js / form.js / gallery.js / queue.js / settings.js`），用原生 ES Modules；模板表单的字段渲染与预设逻辑保持行为不变。
- 「管理」页签的 iframe 继续保留，但改为加载重构后的新管理页（侧栏在 iframe 宽度下自动折叠），或改为“跳转浏览器打开”。
- 发布流程不变：更新 `index.html / admin.html` 的 `?v=` 与 `sw.js` 缓存版本。

## 7. 实施路线

| 阶段 | 内容 | 产出 | 风险 |
|---|---|---|---|
| P0 设计令牌 | `design/tokens.json` + 生成脚本 + 色值一致性自检；品牌命名确认 | tokens.css / Tokens.kt | 低 |
| P1 Android 机械清理 | `Glass*`→`Wb*` 重命名、删死代码、图标迁移、Typography/Spacing 令牌接入 | 行为不变，文件更清晰 | 低（纯重命名单独提交） |
| P2 Android 结构拆分 | `AppRoot`、`TemplateFormScreen` 拆文件；表单/生成视图分离；首页减负 | 每文件 <400 行 | 中（需回归草稿、切页保活、轮询） |
| P3 PC 管理页重构 | 新布局（侧栏 + 拆面板 + 抽屉编辑器 + 按面板轮询 + 深链）；CSS 外置 + ES Modules | `mobile/admin/*` | 中（需覆盖账号权限、备份恢复、日志等交互） |
| P4 手机网页对齐 | tokens.css、图标替换、app.js 拆分、iframe 适配 | `mobile/*` | 低-中 |
| P5 管理能力收敛 | Android 管理中心瘦身 + 跳转浏览器管理页 | `Admin.kt` 精简 | 低 |

每个阶段独立可发布；P1/P2 涉及 `android/` 会触发 CI 发版，P3/P4 为 Web 改动按约定 `[skip ci]`。

## 8. 验证方式

- 后端：`python selftest/run_all.py`（269 项）保持不变；新增一条“三端主色/关键令牌一致”的静态检查（可选）。
- Android：`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`；重点手测：首页切换账号、模板表单草稿恢复、抽卡回填光标、生成中切页返回、管理账号增删改、通知与灵动岛。
- PC 管理页：1366×768 / 1920×1080 / 375×812 三档截图走查；验证 401 跳转、首次强制改密、备份导入恢复、日志展开、轮询在切面板与后台标签页时暂停。
- 手机网页：真机 Chrome + PWA 离线外壳，验证缓存版本切换后无旧资源残留。

## 9. 明确不做

- 不重写后端、不改接口字段与权限模型。
- 不把 PC 管理页迁移到 React/Vue 等需要构建链的框架（插件目录直接由 aiohttp 静态服务，零构建是现有优势）。
- 不在本次统一三端代码库；三端只共享设计令牌与图标语义。
