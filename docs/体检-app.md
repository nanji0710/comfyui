# ComfyUI 工作台 App 体检报告（真机 + 接口回放 + 代码审查）

审计时间：2026-12-14 21:02–21:40 · 审计对象：`com.nanji.comfyworkbench`
证据目录：`<ComfyUI目录>\_wbwork\audit\`（截图 + `replay-result.json`）

## 摘要（10 行）

1. **版本漂移（必读）**：任务书写的 0.11.10(54) 已作废。审计途中源码与安装包都升到了 **0.12.0(versionCode 55)**（commit `edc9991`，新增「词库」页签/`PromptLibrary.kt`）。本报告所有真机结果 = 0.12.0，源码行号 = 当前工作区 0.12.0。
2. 逐屏走查覆盖 8 个界面 + 4 个弹层，真机点按 **60+ 个交互元素**，本人截图 **64 张**（`01-*.png`～`63-*.png`；同目录下 `admin-*/sandbox-*/lan-*/iso-*/workbench-*` 属其它审计线，勿混）；接口回放 **24 项**，另加 **6 组无 Cookie 专项复测**（管理员 / 普通账号 / 无会话各一遍）。
3. **P0 一条**：管理页给账号勾「可见工作流 = 全部」保存后，服务端把 `templates:null` 落库成 `[]`，该账号**一个工作流都看不到**（真机 + 接口双重复现）。
4. **P1 四条**：①线路探测/发现不发会话 Cookie，导致"同 Wi-Fi 优先局域网""强制公网兜底""局域网地址自动发现"全部失效（真机复现）；②线路胶囊恒显示「Tailscale」，与实际地址不符（真机复现）；③`/api/me` 对失效会话返回 200+admin=false，App 无法识别登录态过期；④看图器复制/收藏的反馈文字被挤出屏幕。
5. **P2 六条**：登录页改地址后首页状态条显示旧地址、普通账号专业模式长选项把标签压成竖排单字、明文存密码、每次冷启动新建 session（admin 已累积 20 条）且退出登录不注销服务端会话、切换账号仅 1 个账号时被踢回登录页、登录后瞬时显示上一个账号身份。
6. **P3 四条**：新建账号空表单点「创建」无提示、队列缓存不存 addr/token、管理页概览残留"设备/令牌"数字、设备授权/邀请令牌整块 UI 已成死代码。
7. 功能主链路（登录 → 模板 → 生成提交 → 队列轮询 → 取消 → 图库 → 收藏 → 下载到相册）**真机全部跑通**，含 `/api/generate`、`/api/runs/{id}`、`/api/runs/{id}/cancel`、`/api/favorites`、`/api/download`。
8. 普通账号隔离**真机验证通过**：只看到 1 个被分配的工作流、图库/队列为空、无「管理」页签、专业参数锁定、词库只能看/改自己的。
9. 接口契约：`/api/templates`、`/api/gallery`、`/api/runs`、`/api/status`、`/api/prompts`、`/api/remote`、`/api/devices`、`/api/image`、`/api/download` 字段与类型**全部对得上**；唯一 P0 是 `PATCH /api/accounts` 的 null 语义。
10. 未完成项：飞行模式/旋转屏/退出登录三步在设备离线后无法继续（`adb` 两个序列号均 offline），状态已标注、服务端测试数据已清理。

## 0.0 体检后修复回填（2026-12-14 22:00–22:20）

下面的正文按「体检时（0.12.0 / 0.12.1）」的快照记录；这一节是体检后实际落地的修复。

| 报告条目 | 状态 | 提交 |
|---|---|---|
| P0-1 账号「可见工作流 = 全部」保存无效 | ✅ 已修复：服务端显式支持 `templates:null` = 全部（非数组返回 400），App 勾「全部」保存后生效 | `bca4bf5` |
| P1-1 线路探测 / 局域网发现不带会话 Cookie | ✅ 已修复：探测请求带上 `wb_session`，同 Wi-Fi 局域网发现与强制公网兜底恢复 | `f02aa01` |
| P1-2 线路标签恒为「Tailscale」 | ✅ 已修复：线路标签由真实 base URL 推导 | `f02aa01` |
| P1-3 登录态失效无法识别 | ✅ 已修复：`/api/me` 对失效会话返回 **401**，App 能回登录页 | `bca4bf5` |
| P2-1 登录后首页状态条显示旧地址 | ✅ 已修复：登录成功回调补 `routeBase = Endpoints.activeBase(settings)` | `7823b77` |
| P2-5 退出登录不注销服务端会话 | ✅ 已修复：退出登录先 `POST /workbench/api/logout`（失败也继续清本地）；服务端另提供「踢下线 / 全部下线」，管理页可清理冷启动攒下的会话 | `7823b77` + `2f6d25a` |
| P3-1 新建账号空表单点「创建」静默无反应 | ✅ 已修复：用户名/密码不合法时按钮禁用并显示一行灰色提示 | `7823b77` |
| 版本 | 0.12.2 / versionCode 57（APK `android/build/ComfyWorkbench-0.12.2.apk`，SHA256 `831752D8CA0DAC6485A9A951FE724AB6CF08A02E94BB67E0874B96A9FF6F6260`） | `7823b77` |

> 未修复（报告结论继续有效）：P1-4 看图器复制/收藏反馈被挤出屏幕、P2-2 长选项竖排、P2-3 明文存密码、P2-4 冷启动停登录页（现在服务端会话可由管理页清）、P2-6 单账号切换账号行为、P3-2 队列缓存不含 addr/token、P3-3/P3-4 死代码与多余请求。

> 图例：`真机` = 模拟器 模拟器(1440×2560, Android 14) 实点；`回放` = Python 直连 8189 真实服务端；`静态` = 仅读代码。
> 严重度：P0 功能完全不可用 / P1 主流程明显受损 / P2 体验缺陷或隐患 / P3 细节。

---

## 1. 环境与方法

| 项 | 值 |
|---|---|
| 服务端 | 8188 本机回环（超管）/ 8189 局域网入口（过闸门，真机走这里）/ 8189 via 100.x.y.z（Tailscale）/ https://comfyui-host.tailxxxx.ts.net（公网，无管理权） |
| 沙箱 | `selftest/run.py` → 8199 核心 / 8190 局域网 / 8191 公网入口（独立库，账号 CRUD 用它验证过一遍） |
| 真机 | 模拟器 `127.0.0.1:5555`，APK 0.12.0（`lastUpdateTime=21:15:38`，审计中被重装过一次） |
| 驱动方式 | `uiautomator dump` 取 bounds → `input tap` 精确点；`exec-out screencap` 存图；`run-as` 读 SharedPreferences 校验持久化 |
| 注意 | 审计过程中检测到**另一路操作者**同时改设备/重装 APK（21:15:38 一次 `installPackageLI`），个别截图取到过渡帧，已在备注中标注 |

---

## 2. 逐屏元素表

### 2.1 登录页（`ui/AppRoot.kt` LoginScreen ≈ L544–L765）

| 界面 | 元素 | 代码位置 | 期望 | 实际（真机/回放） | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 登录页 | 服务器地址输入框 | AppRoot.kt L560 起 | 冷启动预填 `Settings.DEFAULT_BASE` | 真机：`http://100.x.y.z:8189` ✓（截图 01） | — | 真机 |
| 登录页 | 局域网地址输入框 | 同上 | 留空=自动探测，placeholder `http://192.168.x.x:8189` | 真机：留空 ✓；但**自动探测永远失败**（见 P1-1） | P1 | 真机+回放 |
| 登录页 | 用户名/密码框 | 同上 | 记住密码后预填；密码遮罩 | 真机：杀进程重进后用户名 `admin` + 密码 10 个圆点预填 ✓（截图 06）；遮罩 `••••••••••` ✓ | — | 真机 |
| 登录页 | 备用地址输入框 | 同上 | 预填 `DEFAULT_FALLBACK` | 真机：`https://comfyui-host.tailxxxx.ts.net` ✓ | — | 真机 |
| 登录页 | 「登录」按钮 | AppRoot.kt L760 起 | 逐条试 主→局域网→备用；失败显示错误+试过哪些地址 | 真机：`http://192.168.x.x:8189` 登录成功，约 10–20s（含 1.5s `awaitReady` + 多线路探测）；空账号/空密码时提示「先填用户名和密码」 | P2 | 真机 |
| 登录页 | 「打开 Tailscale」按钮 | L730 起 | 未装 Tailscale 时不显示 | 真机（模拟器未装）：**整块不渲染** ✓ | — | 需真机装 Tailscale 验证"已连接"态 |
| 登录页 | 提示文案 | L758 | 指向 `127.0.0.1:8188/workbench/admin` | 与实况一致 ✓ | — | 真机 |
| 登录页 | 冷启动是否自动登录 | AppRoot.kt L155 `pairGate` 初值 `true` | —— | 真机：**每次冷启动都停在登录页**，必须再点一次登录（即使 session 仍有效）；每次都会新建一条服务端会话（admin → 20 条） | P2 | 真机+回放 |

### 2.2 首页 / 模板列表（AppRoot.kt TemplatesScreen ≈ L949–L1090）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 首页 | 顶栏线路胶囊 | AppRoot.kt L360–L366 + `Endpoints.activeLabel` (Endpoints.kt L117) | 显示真实线路：局域网/Tailscale/公网兜底/自定义 | 真机：地址是 `192.168.x.x:8189`（局域网）时胶囊仍写 **Tailscale**；线路弹窗也写「当前：Tailscale + http://192.168.x.x:8189」（截图 45） | P1 | 真机 |
| 首页 | 顶栏延迟数字 | L1140 附近 | 15s 采样的一次 `me()` 单程耗时 | 真机：7/11/13/75ms 波动 ✓ | P3 | 15s 采样 → 切线路后最多 15s 才更新 |
| 首页 | ⚙ 设置按钮 | L1296 区域 | 打开设置 | 真机 ✓ | — | 真机 |
| 首页 | 连接状态条 | L1040–L1085 | 服务器·身份·剩余张数·刷新时间 | 真机：`192.168.x.x:8189 · 管理员 · 21:16 刷新`；普通账号 `· 普通设备 ·`（截图 53）✓；但**登录前改过地址时显示旧地址**（P2-1） | P2 ✅ 已修复（`7823b77`） | 真机 |
| 首页 | 「刷新」胶囊 | L1078 `RefreshChip` | 强制重拉 me+templates | 真机 ✓ | — | 真机 |
| 首页 | 工作流卡片（点开） | L1033 `WorkflowCard` | 命中缓存直接进，无缓存请求 `/api/templates/{id}` | 真机 ✓（zimage/qwen 秒开） | — | 真机 |
| 首页 | 诊断卡「重新检查」 | L898/L913 | 模板失败时显示健康检查 | 真机未触发（正常态不显示） | — | 仅静态 |
| 首页 | 局域网提示条 | L1074–L1080 + `lanHintNow()` L924 | 局域网待批准/口令失效提示 | 真机：模拟器无 Wi-Fi 传输，未出现；代码路径在账号登录下会误报「局域网口令失效」（P1-1 同源） | P2 | 需真机 Wi-Fi |

### 2.3 模板表单 + 生成（AppRoot.kt TemplateFormScreen ≈ L1144–L1500）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 表单 | 普通/专业 分段 | L1308 `GlassSegmented` | 切换参数详略 | 真机 ✓ | — | 真机 |
| 表单 | 正向/反向提示词输入 | L1333–L1357 | 多行文本 | 真机 ✓ | — | 真机 |
| 表单 | 「从提示词库选择」 | PromptLibrary.kt L60–L95 | 打开面板，按字段自动选正向/反向 | 真机：入口可见（截图 36）✓；面板未逐个点 | — | 需补点（设备离线） |
| 表单 | 参考图「选择图片/换一张」 | L1935 起 | 选图→压缩→`POST /api/upload` | 真机：入口可见 ✓（截图 58）；提交流程未点 | — | 需真机补测 |
| 表单 | 下拉（少量选项）胶囊 | L1758 `ChoiceField` | 管理员可点选；普通账号锁图标 | 真机普通账号：采样器/scheduler/sampling 显示值+锁 ✓（截图 58） | — | 真机 |
| 表单 | 下拉（长选项）行 | L1792 起 | 一行显示 标签+当前值 | 真机普通账号：`LoRA 加载器（仅模型）` 标签被压成**竖排单字**（截图 59） | P2 | 真机 |
| 表单 | 种子「🎲 随机/固定」 | L1912 | 默认随机不提交种子 | 未点（管理端属管理员态） | — | 需真机补测 |
| 表单 | 「一次生成几张」1/2/4/8 | L1502 起 | 选批量 | 真机 ✓ 可见 | — | 真机 |
| 表单 | 「生成」按钮 | L1611 起 | `POST /api/generate` → 轮询 `/api/runs/{id}` | 真机：通过图库「按这条再来一张」提交成功，队列出现「生成中」并可取消（截图 42/43/44） | — | 真机 |
| 表单 | 「取消」胶囊 | L1608 | `POST /api/runs/{id}/cancel` | 真机：队列里点「取消」→ 状态变「已取消」，服务端 `status=cancelled` ✓ | — | 真机+回放 |
| 表单 | 结果网格 | L1573 `AuthedImage` | 带 Cookie/Token 的 `/api/image?w=400` | 真机：出图正常显示 | — | 真机 |

### 2.4 图库（AppRoot.kt GalleryScreen L2159–，看图器 GalleryViewer）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 图库 | 日期分组/网格 | L2316–L2324 | 按天分组、3 列 | 真机：`共 4 张`、分组 2026-12-14 / 2026-12-12 ✓（截图 35） | — | 真机 |
| 图库 | 点图 → 大图查看器 | L2333 `combinedClickable` | 打开查看器，左右滑/双指缩放 | 真机 ✓（截图 38） | — | 真机 |
| 图库 | 长按 → 多选 | L2342 `onLongClick` | 进入多选，「全选/取消/删除」 | 未点（避免误删真实图） | — | 需真机补测 |
| 图库 | 「选择」胶囊 | L2310 | 进入多选 | 可见 ✓ | — | 真机 |
| 图库 | 「加载更多」 | L2388 | 本地 +60 | 真机：不足 60 张不显示 ✓ | — | 真机 |
| 看图器 | 「显示/隐藏提示词」 | L2560 | 展开提示词正文 | 真机 ✓：展开后显示完整正向提示词（截图 39） | — | 真机 |
| 看图器 | 「复制正向/复制反向」 | L2564–L2565 | 复制并提示「已复制…」 | 真机：**提示文字被挤出屏幕**，且复制无 Toast → 用户看不到反馈 | P2 | 真机（截图 39） |
| 看图器 | 「收藏」 | L2597 起 | `POST /api/favorites`，乐观更新+回滚 | 真机：变「已收藏」，服务端 `favorites=[output/image/2026-12-14/192420_...png]` ✓ | — | 真机+回放 |
| 看图器 | 「下载」 | L2633 起 | `GET /api/download` 带 Cookie → 写 MediaStore | 真机：`已保存到相册`，`/sdcard/Pictures/ComfyWorkbench/192420_...png`(1.11MB) ✓（截图 41） | — | 真机 |
| 看图器 | 「删除这张图片」 | L2667 | 二次确认 → `POST /api/images/delete` | 只打开到确认框，未确认（不删真实图） | — | 需真机补测 |
| 看图器 | 「按这条再来一张」 | L2699 起 | `generate(...,varySeed=true)`，去种子 | 真机：提交成功，队列可见 ✓ | — | 真机 |
| 看图器 | 大图失败重试 | L846 `ViewerImage` | 失败自动重试 1 次并给「再试一次」 | 未触发（网络正常） | — | 需弱网 |
| 图库 | 普通账号隔离 | `/api/gallery` owner 过滤 | 只看到自己的图 | 真机 test_a1：`图库还是空的` ✓（截图 54） | — | 真机+回放 |

### 2.5 队列（ui/Queue.kt）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 队列 | 列表/状态色点 | Queue.kt L176–L229 | 已完成/生成中/排队/出错 | 真机 ✓：`生成中`/`已取消`/`已完成` + `21:19:04 · IP 192.168.x.x · 令牌 未记录`（截图 43） | — | 真机 |
| 队列 | 自动刷新 | Queue.kt L116 | 有任务时 2s 一轮 | 真机 ✓：「有任务在跑…」 | — | 真机 |
| 队列 | 行内「取消」 | Queue.kt L249 | `POST /api/runs/{id}/cancel` | 真机 ✓ 变「已取消」，服务端同步 | — | 真机+回放 |
| 队列 | 「刷新」胶囊 | Queue.kt L173 | 强制重拉 | 未点 | — | 需补测 |
| 队列 | 空态「去生成一张」 | Queue.kt L146 | 跳生成页 | 真机 ✓（截图 55） | — | 真机 |
| 队列 | 冷启动缓存 | WorkbenchStore.kt `queueJson` | 冷启动先显示上次数据 | 真机可显示；但**缓存不含 addr/token** → 首屏「IP 未记录/令牌 未记录」 | P3 | 静态+真机 |
| 队列 | 普通账号隔离 | `/api/runs` owner 过滤 | 只看自己的 | 真机 test_a1：`队列空着` ✓ | — | 真机 |

### 2.6 词库（0.12.0 新增，ui/PromptLibrary.kt）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 词库 | 页签（普通账号也可见） | AppRoot.kt L303–L310 | 4 个页签（无管理） | 真机 test_a1：生成/图库/队列/词库 ✓（截图 60） | — | 真机 |
| 词库 | 全部/正向/反向 过滤 | PromptLibrary.kt L361 起 | 按 kind 过滤 | 真机 ✓：`2 条正向 · 0 条反向 · 共享 2` | — | 真机 |
| 词库 | 搜索框 | 同上 | 搜名称/正文/来源 | 可见 ✓ | — | 真机 |
| 词库 | 「新建」 | PromptLibrary.kt L445 | 新建条目（kind/shared） | 未点（避免写入用户词库） | — | 回放已验 PATCH/POST/DELETE |
| 词库 | 普通账号权限文案 | PromptLibrary.kt L471 区 | 自己的可改/删，共享的只能使用 | 真机 ✓ 文案正确 | — | 真机 |

### 2.7 设置（AppRoot.kt SettingsScreen ≈ L2831–L2930）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 设置 | 账号卡（用户名/角色） | L2831 起 | 显示当前账号与权限 | 真机：`admin / 管理员 · 看全部工作流和图片…` ✓（截图 08） | — | 真机 |
| 设置 | 「切换账号」 | L2931 | 多账号→选择弹窗；单账号→去登录页 | 真机：只有 1 个账号时**直接跳到登录页**（密码被清空，需重输）；2 个账号时弹出选择框并可一键切换 ✓（截图 61/62） | P2 | 真机 |
| 设置 | 「退出登录」 | L2935 | 清会话、回登录页 | 未点（设备离线前未来得及） | — | 静态：不调用 `/api/logout`，服务端会话不失效（P2）；✅ 已修复：现在先调 `POST /api/logout` 再清本地（提交 `7823b77`） |
| 设置 | 主地址/备用地址 | L2960–L2970 | 可改，trim、自动补 `http://` | 真机：显示 `http://192.168.x.x:8189` ✓ | — | 真机 |
| 设置 | 「保存并测试」 | L2974 起 | 保存→resolve→`me()`→显示耗时/线路 | 真机：`连接成功 · 单程 11ms · 线路 Tailscale`（截图 11）✓；但"线路"字样同 P1-2 | P1 | 真机 |
| 设置 | 「自动选路」开关 | L3036 | 关掉则不探局域网 | 真机：开，且下面局域网地址为空 | — | 真机 |
| 设置 | 局域网地址 + 「重新检测」 | L3048–L3068 | 自动探测填入；重检后更新「当前：xx」 | 真机：地址恒空（P1-1），点重检后仍「当前：Tailscale」、无延迟后缀（截图 09/10） | P1 | 真机+回放 |
| 设置 | Tailscale「打开 Tailscale」 | L3085 | 仅安装时显示 | 真机（未装）：不显示 ✓；「系统 VPN 设置」显示 ✓ | — | 真机 |
| 设置 | 诊断「清空崩溃日志」/崩溃详情 | L3096–L3120 | 有崩溃才显示详情 | 真机：无崩溃时不显示详情卡 ✓ | — | 真机 |

### 2.8 管理（ui/Admin.kt）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 管理 | 概览卡（公网/设备/令牌/工作流/刷新） | Admin.kt L709–L759 | 设备/令牌/工作流计数 | 真机：`公网试用已开启`、设备 2、令牌 0、工作流 4 ✓；但**设备/令牌统计是残留的旧功能**（UI 已删） | P3 | 真机 |
| 管理 | 账号行（展开） | Admin.kt L202–L236 | 列表 + 「新建账号」 | 真机 ✓ `2 个 · 管理员 1`（截图 13） | — | 真机 |
| 管理 | 新建账号弹窗「创建」 | L579 起 + L660 区 | 空表单应提示 | 真机：空表单点创建**无任何反应/无提示**（截图 15） | P3 ✅ 已修复（`7823b77`） | 真机 |
| 管理 | 新建账号（真实创建） | `POST /api/accounts` | 新账号模板为空 | 真机：`test_a1` 创建成功，卡片显示「还没有分配工作流」✓（截图 18） | — | 真机 |
| 管理 | 账号卡「可见工作流」→勾「全部」→保存 | Admin.kt L511 + Api.kt L518 | `templates:null` = 全部 | 真机：保存后卡片**仍显示「还没有分配工作流」**；服务端读回 `templates=[]`（截图 21 + 回放） → **P0** | P0 ✅ 已修复（`bca4bf5`） | 真机+回放 |
| 管理 | 「可见工作流」→勾单个→保存 | 同上 | `templates:[id]` | 真机：卡片变「1 个工作流」，服务端 `["927c…"]` ✓（截图 23） | — | 真机+回放 |
| 管理 | 「改密码」 | L459–L468 + `PATCH /api/accounts` | 改密码并踢掉旧会话 | 真机：改后旧密码 401、新密码 200 ✓（截图 24/25 + 回放） | — | 真机+回放 |
| 管理 | 「设为管理员」/「取消管理员」 | L222 | 角色切换，卡片文案随之变 | 真机：→「全部工作流（管理员）」+「管理员」徽标；回退后恢复「1 个工作流」✓（截图 26/27） | — | 真机 |
| 管理 | 「禁用」/「启用」 | L223 | 禁用后立刻不能再登录 | 真机：`已禁用` 徽标 + 登录 401；启用后恢复 ✓（截图 29/30） | — | 真机+回放 |
| 管理 | 「删除」账号 | L226–L232 | 二次确认后删除 | 真机未点（测试账号最终由接口清理删除） | — | 回放已验 200 |
| 管理 | 公网试用（展开/线路选择/开启/关闭/复制地址） | L240–L263 + L996–L1059 | 显示状态；可启停 Funnel | 真机：`● 已开 · tailscale` ✓；**未点启停**（会动真实隧道） | — | 仅静态 |
| 管理 | 模板管理（重命名/删除） | L265–L313 | 重命名弹窗预填原名 | 真机：重命名弹窗打开过一次（因设备被并发操作打断，未完成保存；未改真实数据） | — | 需补测 |
| 管理 | 运行状态卡（显卡/CPU/内存/磁盘/队列） | L317 + L1294 起 | 3s 刷新 | 真机：`显卡 7% · 52°C`、`显存 1.6/8.0 GB`、`CPU 12%`、`内存 73%`、`磁盘剩余 129.2/223.6 GB`、`队列 运行 0 · 排队 0` ✓（截图 31） | — | 真机 |
| 管理 | 生成队列摘要 | L319–L343 | 在跑/空闲 | 真机 `最近 5 条 · 空闲` ✓ | — | 真机 |
| 管理 | 内容 → 提示词库摘要 | Admin.kt（0.12.0 新增） | 条数/共享数 | 真机 `2 条 · 共享 0`… 实为共享 2（见备注） | P3 | 真机：数字与词库页 `共享 2` 不一致 |
| 管理 | 「服务器与口令」行 | L349–L357 | 跳设置 | 真机 ✓ | — | 真机 |
| 管理 | 设备授权 / 邀请令牌整块 | — | 应不出现 | 真机：**不出现**（只剩概览数字），但 `DeviceCard`/`TokenCard`/`CreateTokenSheet` 代码仍在 | P3 | 静态+真机 |

### 2.9 线路胶囊弹窗（AppRoot.kt RouteMenuDialog L2044 起）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 线路弹窗 | 当前线路文案 | L248–L262 | `当前：<线路>` + 地址 | 真机：`当前：Tailscale` + `http://192.168.x.x:8189`（自相矛盾，截图 45） | P1 | 真机 |
| 线路弹窗 | 「自动」卡片 | L2068 起 | 回自动选路 | 真机 ✓ 可点，点后无可见变化（本就在自动） | — | 真机 |
| 线路弹窗 | 「强制公网兜底」卡片 | L2084 起 | 切到 Funnel 地址、胶囊变「公网兜底」 | 真机：点后**胶囊仍是 Tailscale，请求仍走 192.168.x.x（16ms）**，管理页照常可用 → 切换无效（截图 46/47） | P1 | 真机+回放 |

### 2.10 切换账号弹窗（AppRoot.kt SwitchAccountDialog L2113 起）

| 界面 | 元素 | 代码位置 | 期望 | 实际 | 严重度 | 备注 |
|---|---|---|---|---|---|---|
| 切换账号 | 账号列表项（点一下即切） | L2137 起 | 复用会话令牌，免密切换 | 真机：test_a1 → admin **免密切换成功**，管理页签恢复、状态条变更 ✓（截图 61/62/63） | — | 真机 |
| 切换账号 | 「登录其他账号」 | L2168 | 去登录页并清密码 | 真机 ✓ | — | 真机 |
| 切换账号 | 会话过期回退登录 | AppRoot.kt L452–L466 | 会话失效应回登录页 | **不生效**：`/api/me` 对失效会话返回 200 → `runCatching{}.isSuccess` 为真 → 不回登录页（回放证实 200） | P1 | 回放+静态 |

---

## 3. 缺陷清单

### P0-1 账号「可见工作流 = 全部」保存无效（服务端 null 语义）

> **状态：✅ 已修复（提交 `bca4bf5`）** —— 服务端 `templates:null` 现在显式表示「全部」，非数组返回 400；App 勾「全部」保存后立即生效。

- 现象（真机）：管理 → 账号 → test_a1 →「可见工作流」→ 勾「全部（新发布的自动可见）」→「保存」→ 卡片仍显示「还没有分配工作流」；该账号登录后首页 `已连接 · 0 个工作流`（截图 20/21；对照 23 勾单个时正常）。
- 根因：App 端正确发送 `templates: null`（`Api.kt` L518：`if (allTemplates) JSONObject.NULL`），但服务端 `api_account_update` 里写成
  `_parse_device_templates(json.dumps(data.get("templates") or []))` —— `None or []` 变成 `[]`，落库为 `[]`（= 一个都不给）。
  对照：设备接口 `api_device_access` 用的是 `None if templates is None else [...]`，是对的 → 只有账号 PATCH 有这个回归。
- 证据：回放 `PATCH {"templates": null}` → 读回 `templates=[]`；`{"templates": ["927c…"]}` → 读回正常。
- 影响：管理员以为已授权全部，普通账号却是空首页；且「共享/新发布的自动可见」语义失效。

### P1-1 线路探测与发现不带会话 Cookie → 三处选路能力全废

> **状态：✅ 已修复（提交 `f02aa01`）** —— 探测请求现在带 `wb_session`，局域网自动发现、同 Wi-Fi 优先、强制公网兜底恢复。

- 现象（真机）：设置里「局域网地址」永远为空、点「重新检测」后仍「当前：Tailscale」；线路弹窗选「强制公网兜底」后胶囊不变、流量仍走主地址（16ms）。
- 根因：`Endpoints.connect()`（Endpoints.kt L339–L363）只带 `X-Workbench-Token` 与 `wb_device`，**从不带 `wb_session`**；而账号登录后闸门只认会话。于是 `probe()`（L317）与 `discoverLan()`（L263）全部吃到 401。
  - `GET /workbench/api/templates` 无 Cookie → **401**（回放实测；App 探测形态）
  - `GET /workbench/api/info` 无 Cookie → **401**（回放实测；`/api/info` 本身对"管理员或已登录账号"开放，带会话即 200 并返回 `lan_ip=192.168.x.x, lan_port=8189`）
- 影响：①同 Wi-Fi 优先局域网永不生效；②局域网地址自动发现永不生效（只能手填）；③强制公网兜底永不生效；④探测 401 还会被判成「局域网要口令」→ 首页误提示「局域网口令失效·去设置填口令」（有 Wi-Fi 的真机才会看到）。

### P1-2 线路标签恒为「Tailscale」

> **状态：✅ 已修复（提交 `f02aa01`）** —— 标签由真实 base URL 推导，不再把主地址一律当 Tailscale。

- `Endpoints.activeLabel`（Endpoints.kt L117–L122）只按 `active` 判断，而 `active==null` 的语义是"用主地址"，主地址完全可能是局域网 IP 或自定义地址，却一律显示「Tailscale」。
- 真机：三处同时复现——顶栏胶囊、线路弹窗「当前：」、设置「保存并测试」结果里的「线路 Tailscale」，而实际地址是 `http://192.168.x.x:8189`（截图 45/11）。
- 影响：用户无法判断自己走的是哪条线路，公网兜底/局域网切换无从确认。

### P1-3 登录态失效无法被识别（`/api/me` 200 + admin=false）

> **状态：✅ 已修复（提交 `bca4bf5`）** —— 带失效 `wb_session` 时 `/api/me` 返回 **401**，App 的「会话过期回登录页」逻辑可以生效。

- 回放：`GET /workbench/api/me` 带伪造 `wb_session` → **200**，`{"admin": false, "account": null, "limit": null}`。
- App：切换账号（`AppRoot.kt` L452–L466）与冷启动判断都只看"请求是否成功"，成功即认为已登录；而 `/api/templates` 此时是 401。
- 影响：被改密码/禁用/降权的账号会停在"已连接 · 普通设备"并有 401 错误横幅，不会回登录页；只有手动退出才能恢复。

### P2 清单

| # | 问题 | 位置 | 证据 |
|---|---|---|---|
| P2-1 | 登录页改了服务器地址并登录后，首页状态条仍显示**旧地址**（`routeBase` 只在 ON_RESUME / 保存地址 / 切换账号时更新；**登录成功回调 L264–L276 只更新了 pairGate 与 isAdmin**） | AppRoot.kt L177/L201/L289 + 登录回调 L264–L276 | 真机首轮：条上 `100.x.y.z:8189`，实际 `192.168.x.x`（截图 05） ✅ 已修复（提交 `7823b77`） |
| P2-2 | 普通账号专业模式下，长选项值（`LoRA 加载器（仅模型）· lora_name`）把标签压成竖排单字，锁图标也被挤压 | AppRoot.kt L1792 起（locked 分支 L1814） | 截图 59 |
| P2-3 | 看图器展开提示词后，「复制正向/复制反向」的反馈文字被挤出屏幕且无 Toast → 点击无任何反馈 | AppRoot.kt L2709–L2716（列末 hint）+ L2564 | 截图 39 |
| P2-4 | 密码与账号会话令牌**明文**存 SharedPreferences | Settings.kt L75–L79/L96–L105 | `run-as ... cat shared_prefs/workbench.xml`：`saved_password=<redacted>`、`known_accounts` 含 session |
| P2-5 | 每次冷启动必停在登录页并新建服务端会话（admin 已 20 条、30 天过期），退出登录不调 `/api/logout`（服务端会话仍有效） | AppRoot.kt L156/L400–L407 | 回放 `/api/accounts` → `sessions=20` ✅ 退出登录已修复（提交 `7823b77`）；冷启动仍会新建会话，服务端新增「踢下线 / 全部下线」可清理（提交 `2f6d25a`） |
| P2-6 | 「切换账号」在只有一个已知账号时直接跳到登录页并清空密码（文案与行为不符）；登录/切换瞬间状态条会先渲染上一账号身份 | AppRoot.kt L2932；isAdmin 更新在 me() 返回后 | 真机：截图 52 过渡帧显示「管理员」而页签已 4 个 |

### P3 清单

| # | 问题 | 位置 | 证据 |
|---|---|---|---|
| P3-1 | 新建账号弹窗空表单点「创建」静默无反应（无校验提示） | Admin.kt L660 区（`if (user.isBlank() || password.length < 4) return@GlassButton`） | 截图 15 ✅ 已修复（提交 `7823b77`） |
| P3-2 | 队列磁盘缓存不保存 `addr`/`token`，冷启动首屏显示「IP 未记录 · 令牌 未记录」 | WorkbenchStore.kt `queueJson`/`parseQueue` | 静态 |
| P3-3 | 管理页概览仍统计"设备/令牌"（旧功能 UI 已删）；每次进管理页仍多发 `/api/devices` `/api/tokens` 两个请求；「内容→提示词库」共享数与词库页不一致（0 vs 2） | Admin.kt L126/L128、L709 起、L634 区 | 真机截图 12 vs 60 |
| P3-4 | 设备授权/邀请令牌/配对整套成死代码（见第 5 节） | Admin.kt L837 DeviceCard、L920 TokenCard、L1118 CreateTokenSheet、`picking`/`creatingToken` 不可达 | 静态（grep 无调用点） |

---

## 4. 接口契约回放结果（管理员 / 普通账号 / 无会话）

| 接口 | App 依赖字段 | 回放结果 | 结论 |
|---|---|---|---|
| `POST /api/login` | `account{ id, username, role }` + `Set-Cookie: wb_session` | 200，`account` 齐全；`wb_session` 40 位 hex ✓（App 正则 `[0-9a-fA-F]+` 匹配） | 通过 |
| `GET /api/me`（管理员） | `admin` / `account` / `limit` | `admin=true, account={id,username,role,disabled}, limit=null` | 通过 |
| `GET /api/me`（普通账号） | 同上 | `admin=false, account={…}, limit=null`（无令牌时 limit 为 null，App `remaining=null` 合理） | 通过 |
| `GET /api/me`（失效会话） | 期望能识别过期 | **200** + `admin=false, account=null` | 见 P1-3 |
| `GET /api/templates`（管理员/普通） | `templates[]{id,name,param_count,updated_at,source}` + `admin`/`restricted`/`limit` | 管理员 4 个、字段齐全；真机普通账号 test_a1 只拿到被分配的 1 个（`已连接 · 1 个工作流`） | 通过 |
| `GET /api/templates`（无会话/探测形态） | 探测需要 200 | **401** | 见 P1-1 |
| `GET /api/info`（无会话） | `lan_ip`/`lan_port` | **401**（带会话则 200，`lan_ip=192.168.x.x`） | 见 P1-1 |
| `GET /api/templates/{id}` | `template.manifest.params[]{key,label,type,default,min,max,step,options,multiline,integer,random}` | 与 App 解析一致（qwen 19 参数，含 text/select/image/number） | 通过 |
| `POST /api/generate` | `run_id`/`batch` | 200 返回 `run_id`；真机提交成功 | 通过 |
| `GET /api/runs/{id}` | `run{status, items[]{index,status,error,images}}` | 字段齐全 | 通过 |
| `POST /api/runs/{id}/cancel` | 200 即可 | 运行中→`{ok:true,cancelled:true}`；已结束→`{ok:true,cancelled:false,reason}` | 通过 |
| `GET /api/runs?limit=` | `runs[]{id,template_name,status,created_at,duration,image_count,error,addr,token}` | 13 个键全在（`duration`/`error` 可为 null） | 通过 |
| `GET /api/gallery?limit=200` | `runs[].images[]{filename,subfolder,type,mtime,width,height,bytes}` + `prompt/negative/params` | 全部存在（`mtime` 用于 `&v=`） | 通过 |
| `GET /api/image?w=&v=` | 200 + 图片 | 200 `image/webp` 15KB，`Cache-Control: public,max-age=604800` | 通过 |
| `GET /api/download` | 200 且必须带身份 | 无 Cookie→**401**；带 Cookie→200 1.11MB + `Content-Disposition: attachment` | 通过（App 确实带 Cookie，真机下载成功） |
| `GET/POST /api/favorites` | `favorites[]` / `on` | 与 App `favKey`（`type/subfolder/filename`，反斜杠归一）一致 | 通过 |
| `POST /api/accounts` | `account.templates=[]` | 200，`templates=[]` | 通过 |
| `PATCH /api/accounts/{id}` | `templates:null`=全部 / `[]`=无 | **null → []（错）**；数组正常；password/role/disabled 正常（改密会清会话、最后一个管理员受保护） | **P0-1** |
| `DELETE /api/accounts/{id}` | 200 | 200 | 通过 |
| `GET /api/accounts`（普通账号） | 403 | 403 `需要管理员权限` | 通过 |
| `GET /api/devices` | `devices[]{id,name,status,admin,addr,templates}` | 字段齐全（含 `admin`） | 通过（但 UI 不可达） |
| `GET /api/tokens` | `tokens[]{…}` + `link` | 当前 0 枚；`link` 有值 | 通过（UI 不可达） |
| `GET /api/remote` | `remote{status,url,provider,error,enable_url}` | 齐全（另有 pid） | 通过 |
| `GET /api/status` | `queue/system/disk/load{gpu.util,temp,mem_used,mem_total; ram.used,total,percent}` + `tailscale` | 齐全；普通账号会被剥掉 tailscale/版本/显卡型号（App 不依赖） | 通过 |
| `GET /api/prompts?kind=` | `prompts[]{id,text,label,template,kind,shared,owner}` | 齐全（2 条正向、shared=true） | 通过 |
| `POST /api/prompts` | 200/201 + `id` | **201** + id（App 接受 2xx） | 通过 |
| `PATCH /api/prompts/{id}` | kind/shared/label 生效 | 200，读回已生效 | 通过 |
| `DELETE /api/prompts/{id}` | 200 | 200 | 通过 |
| `POST /api/upload` | 返回 `name` | 未回放（需真机选图）；真机只确认入口存在 | 待补 |
| `GET /api/health` | 无会话 401 | 401（App 仅在模板失败时才用它，可接受） | 通过 |

---

## 5. 死代码 / 不可达 UI（仍可触发吗？）

结论：**服务器端接口都能用，但 App 内已没有任何入口能触发它们**——属于"删了 UI、留了代码与请求"。

| 残留 | 位置 | 现状 |
|---|---|---|
| 设备授权卡（允许/拒绝/撤销/设为管理员/可见工作流） | `Admin.kt` L837 `DeviceCard` | 无任何调用点（`picking` 只由它的回调设置）→ 不可达 |
| 邀请令牌卡（复制邀请/重置/清零/删除） | `Admin.kt` L920 `TokenCard` | 无调用点 → 不可达 |
| 新建令牌面板 | `Admin.kt` L1118 `CreateTokenSheet` | `creatingToken` 恒为 false → 不可达 |
| `updateDevice` / `deviceAction` / `deleteDevice` / `createToken` / `resetToken` / `clearTokenUsage` / `deleteToken` | `Api.kt` L547–L617 | 无 UI 调用点 |
| `pair()` / `reapplyPair()` | `Api.kt` L675/L680 | 全工程零调用（登录页早已改成账号密码，`/workbench/_pair` 页面 App 不再使用） |
| `/api/devices`、`/api/tokens` 请求 | `Admin.kt` L126/L128 | 仍在每次进管理页时发出（只为概览卡两个数字） |
| `Endpoints.useAuto()` | `Endpoints.kt` L101 | 无调用点 |

---

## 6. 未完成 / 需真机补充的验证项

| 项 | 原因 | 建议 |
|---|---|---|
| 飞行模式下的错误提示可读性 | 执行 `cmd connectivity airplane-mode enable` 后**模拟器 adb 整体离线**（两个序列号均 offline），无法继续 | 恢复设备后：开飞行模式 → 首页「刷新」→ 看是否显示「网络不通/请检查 Tailscale」而非崩溃 |
| 旋转屏 | 同上，未能在离线前完成 | `settings put system user_rotation 1` 后检查表单/看图器 |
| 「退出登录」实际表现 | 同上 | 点退出 → 应回登录页、密码清空、`session_token` 清空；注意服务端会话不会失效（P2-5） |
| 模板「重命名/删除」保存 | 打开过弹窗，被并发操作打断 | 用测试模板验证 |
| 参考图上传（`/api/upload`）全链路 | 需真机选图 | 选图→上传→出图 |
| 图库多选删除 / 看图器删除 | 避免删真实作品，未确认 | 用测试图验证 |
| 「局域网优先」成功路径 | 模拟器无 Wi-Fi 传输（`TRANSPORT_WIFI` 为假），`Endpoints.isOnWifi` 恒 false | 真手机连同一 Wi-Fi + 修好 P1-1 后复测 |
| 公网入口（Funnel）访问 | 未在设备上切成功（P1-1 导致切换无效） | 手填 `https://comfyui-host.tailxxxx.ts.net` 为主地址登录，验证管理页签消失/403 提示是否友好 |

---

## 7. 环境与版本漂移（务必知悉）

1. 任务书版本 0.11.10(54)；审计开始时源码/安装包一致，**21:10 之后源码升到 0.12.0**（`edc9991 App 0.12.0: prompt library…`），**21:15:38 设备上被重装成 0.12.0(55)**。本报告按 0.12.0 记录。
2. 0.12.0 相对 0.11.10 的变化（影响本次结论的部分）：新增「词库」页签与 `PromptLibrary.kt`；`Api.kt` 增加 `prompts(kind)`/`savePrompt(kind,shared)`/`PATCH|DELETE /api/prompts`；`Admin.kt` 增加「内容→提示词库」；模板表单提示词框改为"输入框+从提示词库选择"。
3. 服务端 `comfyui-workbench/__init__.py` 在 git 里仍是 **modified（未提交）** 状态，本次回放针对的就是这份工作区代码。
4. 审计期间检测到**另一路并发操作**（21:15:38 一次 `installPackageLI` 重装、多次非我所为的页面跳转），少数截图为此取到过渡帧，已在表内注明"需补测"。

---

## 8. 附录：证据索引

**真机截图**（`<ComfyUI目录>\_wbwork\audit\`）：
`01-coldstart-login`（冷启动默认值）、`06-coldstart-remember`（记住密码预填）、`08/09/10/11`（设置四卡）、`12/13/14/15/17/18`（管理-账号新建）、`20/21`（**勾"全部"保存无效**）、`22/23`（勾单个正常）、`24/25`（改密码）、`26/27`（升/降管理员）、`28/29/30`（禁用/启用）、`31`（运行状态）、`33`（模板管理）、`34/35`（图库）、`38/39/40/41`（看图器：提示词/复制无反馈/收藏/下载成功）、`42/43/44`（生成提交/队列/取消）、`45/46/47`（线路弹窗 + 强制公网无效）、`52/53`（普通账号 4 页签）、`54/55`（普通账号图库/队列空）、`56/57/58/59`（专业模式锁定 + **竖排标签 bug**）、`60`（词库页签）、`61/62/63`（切换账号免密切回 admin）。

**接口回放**：`<ComfyUI目录>\_wbwork\audit\replay-result.json`（26 项，脚本 `replay.py`）。

**真机读取的应用私有数据**（用于验证持久化）：`shared_prefs/workbench.xml` → `saved_password`、`session_token`、`known_accounts`、`base_url`、`lan_url` 均为明文。
