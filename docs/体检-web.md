# 工作台 Web 端「逐页逐按钮」体检报告

> 体检时间：2026-12-14 21:06 – 21:45（Asia/Shanghai）
> 体检对象：ComfyUI 工作台插件 Web 端（`0.12.0`，commit `edc9991`）
> 线上入口：`http://127.0.0.1:8188/workbench/admin`、`http://127.0.0.1:8188/workbench`、`http://192.168.x.x:8189/workbench`
> 公网入口：`https://comfyui-host.tailxxxx.ts.net/workbench`
> 沙箱：隔离实例 `http://127.0.0.1:8499`（`WB_TEST_HOME=_wbwork\sandbox-home3`，端口 8499/8490/8497），仅用于删除/清空/改密码等破坏性点击
> 方式：Edge 159 headless + CDP（Node 24 全局 WebSocket，无 npm 包），`Input.dispatchMouseEvent` 真实点击；全程采集 console error / uncaught / status≥400 请求 / 弹窗 / 下载事件，并截图
> 约束：未改任何线上业务数据（收藏测试已恢复原状；提示词「编辑保存」复测提交的是原文，仅 updated_at 变化）；账号、模板、备份等破坏性按钮只打在隔离沙箱；未重启线上服务（审计期间线上被其他人重启过两次，见 §1.2）

## 10 行摘要

1. 管理页 `/workbench/admin` 首屏 11 张可见卡片全部渲染完成（另有 2 张废弃卡片隐藏）：0 条 console error、0 个未捕获异常；唯一 4xx 是 `/favicon.ico` 404（P3）。
2. 访问地址、刷新、运行状态、模型与空间、磁盘试算、最近运行筛选/搜索、备份导出、日志展开/刷新：**全部正常**，请求均 200。
3. 公网试用：复制/打开/关闭/重新开启全部通过，`POST /api/remote/stop`→200、`/start`→200，4 秒内恢复 `https://comfyui-host.tailxxxx.ts.net`；开启态下「开启」按钮正确禁用。
4. 账号 6 个按钮（新建/改密码/设管理员/禁用/可见工作流/删除）在隔离沙箱逐个真实点击：全部 200，改密码后的新密码可登录、旧密码 401，禁用/启用/角色切换即时生效。
5. **可见工作流确实会保存**：勾选 → `PATCH /api/accounts/{id}` 200（body `{"templates":["…"]}`）→ 刷新后摘要仍为「1 个工作流」；但存在 P1 级渲染缺陷（见下）。
6. **P1**：「可见工作流」刷新后勾选框不渲染（账号行先于模板列表渲染，最长等 15 秒或切后台才补），期间摘要显示「无」，管理员容易误判「没保存」；每次勾选后列表还会自动收起。
7. **P1**：审计窗口内线上是「0.12.0 前端 + 旧后端进程」，提示词库「编辑保存」`PATCH /api/prompts/{id}` 返回 **405**、类型筛选 200 但返回全部；21:32 线上重启后复测 **PATCH 200、negative 筛出 0 条**，属部署版本错位，已恢复。
8. 工作台 `/workbench`：模板打开、参数输入、📚 提示词库（搜索/插入/保存）、管理 iframe、图库选择/对比/大图/收藏/下载/复用参数全部通过；图片下载 1.1 MB 成功、收藏状态可恢复。
9. **P2**：图库「按模板筛选」下拉是死控件（选后列表不变，代码里 `galleryState.template` 既未参与过滤也未触发重绘）；模板删除后账号可见工作流仍残留已删 id，摘要多算；工作台没有「队列」「设置」入口；8189 管理页可见文案仍指引已隐藏的「设备授权/邀请令牌」。
10. 登录/权限通过：8189 未登录 `/workbench` 与 `/admin` 均 401 登录页；admin 登录后可进管理页；普通账号管理 tab 隐藏、`/workbench/admin` 403、`/api/accounts` 403；公网 Funnel 未登录 401、普通账号在公网代理入口强开管理页也是 403。P0 级问题：**0 个**。

## 0.0 体检后修复回填（2026-12-14 22:00–22:20，提交 `2f6d25a`）

下面的表格按「体检时」的快照记录；这一节是体检后实际落地的修复。

| 报告条目 | 状态 |
|---|---|
| 摘要 6 / §五 账号卡 / §七 P1-1 · 可见工作流刷新后勾选框不渲染（渲染竞态） | ✅ 已修复：`loadTemplates()` 完成后若已有账号数据就重画账号行 |
| 摘要 6 / §五 账号卡 / §七 P1-2 · 每次勾选后列表自动收起 | ✅ 已修复：用 Set 记录展开的账号，重画后恢复 `<details open>` |
| 摘要 9 / §二 废弃功能 / §七 P1-3 · 仍指引已隐藏的「设备授权 / 公网邀请令牌」 | ✅ 已修复：公网试用两处 note 改为「把公网地址 + 账号密码发给对方，登录后按账号权限使用」 |
| §五 已发布模板 / §七 P2-6 · 模板删除后账号权限残留已删 id、摘要多算 | ✅ 已修复：渲染时按当前模板列表过滤未知 id，摘要只统计仍存在的模板 |
| 摘要 9 / §三 图库 / §七 P2-5 · 「按模板筛选」是死控件 | ✅ 已修复：`galleryCells()` 按 `galleryState.template` 过滤，change 后重绘 |
| 摘要 9 / §三 工作台 / §七 P2-7 · 没有「队列」「设置」入口 | ✅ 已修复：底部导航新增「队列」「设置」；队列页 4 秒轮询并支持取消，设置页显示当前连接/身份、可进管理、可退出登录（同时注销服务端会话） |
| §二 账号卡 · 无会话管理 | ✅ 已修复：新增「会话」列（每账号有效会话数）、行内「踢下线」、「全部下线」（保留当前浏览器），服务端配套 `POST /api/accounts/{id}/logout` 与 `/api/accounts/logout-all` |

> 未修复（报告结论继续有效）：§七 P1-4 部署版本错位（流程问题）、P2-8 已发布模板没有「下线」按钮、P2-9 固定地址连通性、P2-10 备份/拒绝页旧语义残留、P3-11 favicon 404、P3-12 登录前 manifest 401、P3-13 管理员行「全部」勾选语义。

---

## 一、环境、版本与审计口径

### 1.1 工具与环境

| 项 | 值 |
|---|---|
| 浏览器 | Microsoft Edge 159.0.4402.55（`--headless=new`） |
| 驱动 | Edge `--remote-debugging-port=9335/9336` + Node 24 全局 WebSocket，自写 CDP 客户端（`_wbwork/audit/lib.mjs`） |
| 屏幕 | 1440×1100，桌面布局（管理页两列） |
| 截图/证据目录 | `<ComfyUI目录>\_wbwork\audit\`（`admin-*` / `workbench-*` / `fix-*` / `lan-*` / `sandbox-*` / `iso*`；JSON 同名） |
| 审计脚本 | `_wbwork/audit` 下 `phase-admin-live.mjs`、`phase-workbench.mjs`、`phase-lan.mjs`、`phase-visible.mjs`、`phase-sandbox-iso.mjs` 等 |

### 1.2 线上进程时间线（影响结论，必读）

| 时间 | 事件 |
|---|---|
| 20:51 | 线上 ComfyUI 启动（PID 34544，加载的是旧版 `__init__.py`） |
| 21:14–21:15 | `0.12.0` 前端静态资源落盘（`admin.html/admin.js/app.js/style.css`，commit `edc9991`） |
| 21:20–21:21 | 本次体检第一轮管理页：前端已是 0.12.0，后端仍是 20:51 进程 → 提示词库编辑 405（§2 提示词库行） |
| 21:22 / 21:32 | 线上被其他人重启两次（PID 26736 → 13812）；21:32 起前后端均为 0.12.0 |
| 21:36–21:40 | 重启后复测：提示词库编辑 `PATCH 200`、类型筛选正常；模板页/提示词库/iframe 复测通过（`fix.json`） |
| 21:38 / 21:42 | 线上再次重启（PID 14968）；21:42 收尾复核：`/workbench/admin` 200、8189 未登录 401、`PATCH /api/prompts/{id}` 路由存在（不存在的 id 返回 404） |
| 期间 | 共享沙箱 8199 被其他 Agent 多次重置；本报告破坏性用例全部改在隔离沙箱 8499 完成，互不干扰 |

> 结论：§2 提示词库的 405 是**部署窗口内的版本错位**，不是当前代码缺陷；重启后已复测通过。但部署流程应避免「前端先上、后端不重启」的窗口。

### 1.3 审计覆盖

- 记录 **130 个检查步骤**、其中 **80 个步骤发生真实鼠标点击**（约 90 次点击，含双击/多击），覆盖 **60+ 个可见按钮/控件**（管理页 40+、工作台 20+、登录/权限 10+；不含仅核对不点的元素）。
- 管理页 11 张可见卡片、工作台 3 个标签页 + 模板页 + 大图层 + 对比层 + 提示词库弹层、8189 登录链路、公网 Funnel、隔离沙箱破坏性按钮。
- 页面级 console error：**0**；未捕获异常：**0**；失败下载：0（`net::ERR_ABORTED` 的 5 条来自图库切换取消旧图片请求，非故障）。

---

## 二、管理页 `/workbench/admin`（桌面，1440×1100）

> 快照：`admin-live.json`、截图 `admin-01…admin-19`；重启后补充 `fix-07/08`。表内「证据」列均已实际抓取。

| 页面 | 按钮 | 动作 | 期望 | 实测 | 控制台/请求证据 | 严重度 |
|---|---|---|---|---|---|---|
| 管理页 | — | 打开页面并等自动刷新完成 | 页面完整、无报错 | 11 张可见卡片渲染（另 2 张废弃卡 display:none）；账号/模板/提示词/日志数据齐全 | `GET /workbench/admin`200、`admin.js`200、`GET /api/prompts?kind=all`200、info 200；console error 0、exception 0；仅 `GET /favicon.ico` 404 | P3（favicon） |
| 管理页 | 刷新（顶部） | 点 `#refresh-all` | 9 张卡重新拉取、toast「已刷新」 | toast「已刷新」；info/status/runs/models/disk/devices/tokens/templates/prompts/log 全部 200 | `GET /api/info` 200 等（13 请求） | — |
| 访问地址 | 复制（局域网） | 点 `[data-copy=lan-url]` | 剪贴板=局域网地址、按钮短暂「已复制」 | 剪贴板 `http://192.168.x.x:8189/workbench`，按钮「已复制」 | `navigator.clipboard.readText()` 实测；无网络请求 | — |
| 访问地址 | 打开（局域网） | 点 `[data-open=lan-url]` | 新标签打开局域网入口 | 新标签 `http://192.168.x.x:8189/workbench`，标题「工作台 · 登录」（未登录→登录页，符合预期） | `Target.getTargetInfo`：`finalUrl=http://192.168.x.x:8189/workbench`、`title=工作台 · 登录` | — |
| 访问地址 | 复制（固定） | 点 `[data-copy=ts-url]` | 剪贴板=固定地址 | 剪贴板 `http://100.x.y.z:8189/workbench`，按钮「已复制」 | 剪贴板实测 | — |
| 访问地址 | 打开（固定） | 点 `[data-open=ts-url]` | 新标签打开固定地址 | 新标签创建但未加载出页面（`finalUrl` 空）；直接 `curl` 该地址 15s 超时 | `Target.getTargetInfo` 空；`Invoke-WebRequest` 超时 | P2 |
| 公网试用 | 开启（运行中） | 运行态点 `#remote-start` | 禁用、不响应 | `disabled=true`，真实点击无事件、无请求 | DOM `disabled` 属性；无请求 | — |
| 公网试用 | 复制 | 点 `#remote-copy` | 复制公网 URL | 剪贴板 `https://comfyui-host.tailxxxx.ts.net`，按钮「已复制」 | 剪贴板实测 | — |
| 公网试用 | 打开 | 点 `#remote-open` | 新标签打开公网 URL | 新标签创建（https 地址） | `Target.targetCreated` + popup 记录 | — |
| 公网试用 | 关闭 | 点 `#remote-stop` | POST 200、状态变「关闭」 | badge「关闭」、URL「-」、开启按钮恢复可点 | `POST /api/remote/stop` **200**；随后 `GET /api/remote` 200 | — |
| 公网试用 | 开启 | 点 `#remote-start` | POST 200、隧道恢复 | 4 秒内 badge「已开启」，URL 恢复；固定地址提示出现 | `POST /api/remote/start` 200，body `{"provider":"tailscale"}` | — |
| 运行状态 | —（无按钮） | 读取卡片 | 数据合理 | 队列 0/0、GPU 1%·48℃、显存 1.1/7.9GB、内存 9.6/15.8GB、CPU 10%、Tailscale 在线、ComfyUI 0.47.2 | `GET /api/status` 200（3s 轮询） | — |
| 模型与空间 | —（无按钮） | 读取卡片 | 正常、无缺失 | 40.5 GB / 24 个文件，badge「正常」，缺失表 0 行 | `GET /api/models` 200 | — |
| 磁盘清理 | 清理 N 天前的图 | 点 `#disk-clean-old`（30 天） | dry-run 后弹确认或提示无图 | 返回 removed=0 → toast「没有 30 天前的图片」，不弹确认框（预期） | `POST /api/disk/cleanup` **200**（dry_run=true） | — |
| 磁盘清理 | 清理（单目录） | 点目录行「清理」 | dry-run 后弹确认 | 确认框：「将删除 3 个文件，约 12.4 MB…」→ 点「取消」，未删除 | `POST /api/disk/cleanup` 200（dry_run=true）；无删除请求 | — |
| 磁盘清理 | 天数输入 | 把 30 改成 7 | 按钮文字联动 | 按钮变「清理 7 天前的图」 | `input` 事件联动 | — |
| 最近运行 | 模板筛选 | 选 qwen | 列表过滤、计数变化 | 5 行 → 1 行，计数「1/5」 | 纯前端渲染 | — |
| 最近运行 | 状态筛选 | 选「完成」 | 列表过滤 | 保持「1/5」 | 纯前端渲染 | — |
| 最近运行 | 搜索 | 输入 `qwen` | 关键字过滤 | 「1/5」；清空后恢复 5 行 | 纯前端渲染 | — |
| 账号 | 创建（空表单） | 不填直接点 `#acc-add` | 红字校验、不发请求 | 红字「用户名和密码都要填」 | 无请求 | — |
| 账号 | 可见工作流（展开） | 点 `details.perm` 摘要 | 展开模板勾选列表 | admin 行：4 个模板均勾选且禁用；「全部（含以后新发布的）」未勾选且禁用 | 8 个 `[data-acc-tpl]`（2 账号×4 模板），其中 5 个 checked；控制台无异常 | P3（管理员行「全部」语义不一致） |
| 账号 | 改密码 | 点「改密码」 | 自绘弹窗输入新密码 | 弹窗「给「admin」设置新密码」→ 点「取消」，无请求（线上不改） | 无请求 | — |
| 账号 | 设为管理员/禁用/删除 | 线上不点，沙箱执行 | — | 见 §5 沙箱表 | — | — |
| 已发布模板 | 详情 | 点第一行「详情」 | 插入参数明细行 | 插入 1 行：来源 `file:教学用工作流-qwen.json`、19 个参数；再点收起 | `GET /api/templates/927c…` **200** | — |
| 已发布模板 | 重命名 | 点「重命名」→ 不改名点确定 | 校验提示、不发请求 | 弹窗值 `qwen`；红字「和原来的名字一样，不用保存」，弹窗不关 | 无 PATCH 请求 | — |
| 已发布模板 | 删除 | 点「删除」→ 取消 | 确认框可取消 | 标题「删除模板」、正文含「手机端将不再显示它」；取消后行数不变（4） | 无 DELETE 请求 | — |
| 提示词库（0.12 新卡） | — | 读取卡片 | 显示提示词与筛选 | 2 行；每行「编辑/删除」；筛选 all/positive/negative | `GET /api/prompts?kind=all` 200 | — |
| 提示词库 | 新建提示词 | 点 `#lib-new` | 出现编辑表单 | 表单出现：内容/名字/正向·反向/共享 | 无请求 | — |
| 提示词库 | 保存（空内容） | 直接点 `#lib-save` | 红字校验 | 「提示词内容不能为空」 | 无请求 | — |
| 提示词库 | 编辑 | 点第一行「编辑」 | 表单回填该条 | 回填标题「正在编辑「9:16竖幅构图，超写实」」、内容/名字/类型/共享 | 无请求 | — |
| 提示词库 | 编辑保存 | 点「保存」 | PATCH 200、toast 已更新 | **审计窗口：PATCH 405，toast「保存提示词失败：HTTP 405」**；21:32 重启后复测 **PATCH 200**、编辑器关闭、列表刷新 | `PATCH /api/prompts/276a02de0020` 405（旧后端）→ 200（重启后） | **P1（已恢复）** |
| 提示词库 | 删除（取消） | 点「删除」→ 取消 | 确认框可取消 | 标题「删除提示词「…」？」；取消后行数 2 | 无 DELETE 请求 | — |
| 提示词库 | 类型筛选 | 选「反向」 | 请求 `kind=negative` 并过滤 | 旧后端：200 但仍返回 2 条（筛选失效）；重启后：`kind=negative` 返回 `[]`（正常） | `GET /api/prompts?kind=negative` 200 | **P1（已恢复）** |
| 提示词库 | 搜索 | 输入关键词 | 前端过滤 | 行数随关键词变化 | 纯前端 | — |
| 备份 | 导出备份 | 点 `#backup-export` | 浏览器下载 JSON | 下载完成 `workbench-backup-20261214-2121.json`、50,629 B；页面未跳走 | `GET /api/backup` 200 + `Content-Disposition: attachment`；`Browser.downloadProgress=completed` | — |
| 备份 | 导入备份 | 点 `#backup-import-btn` | 打开文件选择器 | 触发 `Page.fileChooserOpened`（线上未选文件、未覆盖） | file chooser 事件 mode=selectSingle | — |
| 日志 | 查看日志（展开） | 点 `details#log-box` 摘要 | GET log、渲染 200 行 | 200 行，路径 `…\ComfyUI\user\comfyui.log` | `GET /api/log?lines=200` 200 | — |
| 日志 | 刷新 | 点 `#log-refresh` | 重新读取 | 行数 200，更新时间刷新 | `GET /api/log?lines=200` 200 | — |
| 废弃功能 | 设备授权 / 公网邀请令牌卡片 | 检查可见性 | 不应可见 | 两卡片 `display:none`、`offsetParent=null`；内部按钮（允许/拒绝/撤销/添加令牌等）`visible=0` | 12 个废弃选择器逐个核对 | — |
| 废弃功能 | 可见文案 | 检查是否仍指引废弃功能 | 无指引 | 两处可见文案仍指向隐藏卡片：①公网试用运行态「把公网地址和**邀请令牌**发给对方，之后在「**设备授权**」点「允许」」；②关闭态「令牌在下面的「**公网邀请令牌**」卡片里建」 | DOM 可见文案抓取；另有备份说明「格式 v2（设备 / 令牌 / 收藏只做归档）」 | **P2** ✅ 已修复（提交 `2f6d25a`） |
| 废弃功能 | 轮询请求 | 观察页面请求 | 不应再请求废弃接口 | 仍每 5s 请求 `/api/devices`、每 15s 请求 `/api/tokens`（均 200，接口兼容层还在） | 首屏 16 请求中含 devices/tokens；无报错 | **P2** |

补充：管理页没有「下线」按钮（已发布模板只有 详情/重命名/删除）；发布入口在 ComfyUI 画布「📱 发布到工作台」，不在管理页 —— 与任务清单中的「改名/下线/发布」不完全对应（P2，见 §7）。

---

## 三、工作台 `/workbench`

> 快照：`fix-*.json`（重启后稳定态）+ `workbench.json`（图库/大图）+ `workbench-07…14`、`fix-01…08`。
> 首轮打开恰好撞上 21:32 重启，模板页前几步失败；重启后已用 `fix.json` 全量复测通过，下表以复测为准。

| 页面 | 按钮 | 动作 | 期望 | 实测 | 控制台/请求证据 | 严重度 |
|---|---|---|---|---|---|---|
| 工作台 | — | 打开 `/workbench` | 模板列表渲染 | 4 张模板卡片；底部 3 个标签：生成/图库/管理；console error 0、exception 0 | `GET /api/templates`、`/api/favorites`、`/api/prompts` 等 200 | — |
| 工作台 | 模板卡片 | 点第一张 | 打开模板参数页 | 标题 `qwen`；1 个 textarea、18 个 input、1 个 select、1 个高级折叠、1 个 📚、生成/批量/💾 可见 | `GET /api/templates/927c…` 200 | — |
| 模板页 | 参数输入 | 点 textarea 输入文字 | 输入生效 | value 同步更新 | — | — |
| 模板页 | 📚 提示词库 | 点第一个字段旁 📚 | 弹出提示词库 | 弹层出现；正向/反向/全部三档；2 条提示词、按模板分组 | `GET /api/prompts?kind=positive` 200 | — |
| 提示词库 | 全部 + 搜索 | 点「全部」、输入关键词 | 重新拉取、前端过滤 | 「全部」触发 `GET /api/prompts` 200；搜索结果收敛 | 请求 200 | — |
| 提示词库 | 插入提示词 | 点一条提示词 | 填入 textarea 并提示 | textarea 填入完整提示词；toast「已插入「9:16竖幅构图，超写实」」 | 无请求（本地 state） | — |
| 提示词库 | 保存当前内容 | 点 `#lib-save` | 弹窗命名后 POST 入库 | 线上：`window.prompt` 被 headless 取消 → 不发请求（不污染线上）；沙箱：接受命名 → `POST /api/prompts` **201**，入库存 `label=移动端保存测试` | 沙箱 POST 201；线上无请求 | — |
| 模板页 | 💾 保存默认值 | 沙箱内点 `#save` | POST values 200 | toast 保存成功 | `POST /api/templates/{id}/values` **200** | — |
| 模板页 | 返回 | 点 `#back` | 回模板列表 | 标题「工作台」、4 张卡 | — | — |
| 工作台 | ⚙️ 管理标签 | 点 `#tab-admin` | iframe 加载管理页 | iframe `src=/workbench/admin`；`contentDocument.title=工作台管理`、13 个 `section.card`（2 个废弃卡隐藏）、提示词 2 行；切回「生成」正常 | iframe 内请求：admin/admin.js/prompts/info 均 200 | — |
| 管理 iframe | 刷新 | 在 iframe 内真实点击 `#refresh-all` | toast「已刷新」 | 坐标换算后真实点击成功，toast「已刷新」 | iframe 内 info/prompts 200 | — |
| 图库 | 图库标签 | 点 `data-tab=gallery` | 渲染图库 | 4 个图格、全部/♥收藏、模板下拉、选择按钮 | `GET /api/gallery?limit=120` 200 + 4 张缩略图 200 | — |
| 图库 | ♥ 收藏 筛选 | 点 `[data-gal-filter=fav]` | 只显示收藏 | 切换为「没有符合条件的图片」（当时收藏列表为空，筛选生效） | 纯前端 | — |
| 图库 | 全部 筛选 | 点 `[data-gal-filter=all]` | 恢复全部 | 4 格恢复 | 4 张图 200 | — |
| 图库 | 模板筛选下拉 | 选 `qwen-t2i` | 只显示该模板图片 | **列表仍为 4 格，筛选无效**；代码里 `galleryState.template` 未参与 `galleryCells()`，change 后也未 `renderGallery()` | 无请求；DOM cells=4 未变 | **P2** ✅ 已修复（提交 `2f6d25a`） |
| 图库 | 选择 | 点 `[data-gal-select]` | 进入多选 | 出现选择栏：已选 0 张；对比/收藏/取消收藏/删除（均禁用） | — | — |
| 图库 | 多选 2 张 | 点第 1、2 格 | 选中计数 | 「已选 2 张」，按钮解禁 | — | — |
| 图库 | 对比 | 点「对比」 | 打开对比层 | 对比层打开，两张 2048 大图加载（200），滑块 50 | `GET /api/image?...w=2048` 200×2 | — |
| 图库 | 关闭对比 | 点「关闭对比」 | 关闭对比层 | 对比层隐藏 | — | — |
| 图库 | ♥ 收藏（批量） | 点选择栏「♥ 收藏」 | 收藏选中图 | `POST /api/favorites` 200×2；收藏列表从 1 变 2（并发审计期间的状态） | POST 200×2 | — |
| 图库 | 取消收藏（批量） | 重选后点「取消收藏」 | 取消收藏 | `POST /api/favorites` 200×2；收藏清空 | POST 200×2 | — |
| 图库 | 退出选择 | 点「退出选择」 | 退出多选 | 选择栏消失、按钮回「选择」 | — | — |
| 大图 | 图格 | 点第 1 格 | 打开大图 | viewer 打开：2048 图、`保存原图` href、下载名 `qwen-t2i_20261214-1924_1024x1024_01.png`、提示词/参数说明、♡/↻ 按钮 | `GET /api/image…w=2048` 200 | — |
| 大图 | 收藏 ♡/♥ | 点 `#viewer-fav` 两次 | 收藏→取消 | ♡→♥→♡；`POST /api/favorites` 200×2；状态恢复 | POST 200×2 | — |
| 大图 | 保存原图 | 点 `#viewer-save` | 下载原图 | 下载完成 1,113,655 B（PNG） | `GET /api/download…` 200；download completed | — |
| 大图 | 用这张的参数再生成 | 点 `#viewer-reuse` | 带参数回模板页 | 标题 `qwen-t2i`，textarea 已带原提示词，actionbar 可见 | `GET /api/templates/8ecd…` 200 | — |
| 工作台 | 队列 / 设置入口 | 查找 | 应有入口 | **均不存在**：tabbar 只有 生成/图库/管理；可见按钮里 `队列`/`设置` 命中 0 | DOM 全量扫描 | **P2（与任务预期不符）** ✅ 已修复（提交 `2f6d25a`） |

> 队列/取消/清空：`/workbench` 移动端没有队列页。「取消生成」按钮只在生成中出现在模板页结果区，本次为避免占用 GPU/产生数据未触发真实生成；ComfyUI 本体的队列在 8188 根页面，不属于工作台插件页面。

---

## 四、登录与权限（8189 / 公网 Funnel / 普通账号）

> 快照：`lan.json` + `lan-01…13`。

| 页面 | 按钮 | 动作 | 期望 | 实测 | 控制台/请求证据 | 严重度 |
|---|---|---|---|---|---|---|
| 8189 局域网 | — | 未登录打开 `/workbench` | 登录页 401 | 登录页「工作台 · 登录」，表单 POST `/workbench/_auth`；`GET /workbench` **401** | 401 Document；manifest 也 401（登录前） | P3（manifest 401） |
| 8189 局域网 | — | 未登录打开 `/workbench/admin` | 登录页，不出现管理页 | 登录页「请先登录」；无管理卡片 | `GET /workbench/admin` **401** | — |
| 8189 局域网 | 登录 | admin / <redacted> | 登录成功进工作台 | 302→`/workbench` 200；4 张模板；底部「⚙️ 管理」可见（管理员） | `POST /workbench/_auth` 302；随后 GET 200 | — |
| 8189 局域网 | 管理入口 | 管理员打开 `/workbench/admin` | 正常管理页 | 200；13 个 `section.card`（2 个废弃卡隐藏）；账号 1 行、提示词 2 行、模板 4 行 | 首页请求 200 | — |
| 8189 局域网 | 退出 | 点无（POST `/api/logout`） | 回到登录页 | `POST /api/logout` 200；再访问 `/workbench` 401，页面「请先登录」 | 200 → 401 | — |
| 8490（沙箱 LAN） | — | 未登录打开 `/workbench` | 登录页 | 登录页 401 | 401 Document | — |
| 8490（沙箱 LAN） | 登录 | 错误密码 | 401 + 红字 | 「用户名或密码不对」 | `POST /workbench/_auth` **401** | — |
| 8490（沙箱 LAN） | 登录 | 普通账号 audit_u1 / 改后密码 | 登录成功、只显示已授权模板 | 登录成功；1 张卡「隔离模板A」；**管理 tab hidden=true** | 200；`/api/templates` 只返回 1 条 | — |
| 8490（沙箱 LAN） | 管理入口 | 普通账号强开 `/workbench/admin` | 无管理权限 | 403 页「这台设备没有管理权限」；`/api/accounts` **403**「需要管理员权限」 | GET admin 403；fetch 403 | — |
| 公网 Funnel | — | 未登录打开 `/workbench` | 401 登录页 | `https://comfyui-host.tailxxxx.ts.net/workbench` → 「工作台 · 登录」 | 401 Document | — |
| 公网 Funnel | — | 未登录打开 `/workbench/admin` | 401 登录页、绝不出现管理页 | 登录页「请先登录」，无管理内容 | 401 Document | — |
| 公网 8497 | 登录 | 普通账号在公网入口登录 | 可进工作台但无管理权 | 登录成功；管理 tab hidden；强开 `/admin` → 403「没有管理权限」；`/api/accounts` 403 | 403/403 | — |

> 8189 首次未登录导航恰好撞上 21:32 的服务重启，出现一次 `ERR_CONNECTION_REFUSED`（环境瞬断，非页面缺陷）；随后重试均为 401 登录页。

---

## 五、沙箱破坏性按钮（隔离实例 8499，独立 `.sandbox-home3` 数据库）

> 快照：`sandbox.json`、`sandbox-iso.json`、`sandbox-visible.json`、`iso-01…10`、`iso2-01…06`。
> 所有操作只影响隔离库；线上账号/模板未动。

| 页面 | 按钮 | 动作 | 期望 | 实测 | 控制台/请求证据 | 严重度 |
|---|---|---|---|---|---|---|
| 账号卡 | 创建 | 填 audit_u1/pass1234 点创建 | 200、行出现 | 200；行出现；toast「已创建账号「audit_u1」」 | `POST /api/accounts` 200 | — |
| 账号卡 | 改密码 | 弹窗输入 newpass5678 | PATCH 200、账号立即掉线 | PATCH 200；toast「密码已更新（该账号需要重新登录）」；**用新密码在 8490 登录成功、旧密码 401** | `PATCH /api/accounts/{id}` 200 | — |
| 账号卡 | 设为管理员 | 点按钮 | 角色变管理员 | PATCH 200；行变「管理员 / 全部（管理员）」；按钮变「取消管理员」 | PATCH 200 | — |
| 账号卡 | 取消管理员 | 再点 | 恢复普通 | PATCH 200；行「普通 / 无」 | PATCH 200 | — |
| 账号卡 | 禁用 | 点「禁用」 | PATCH 200、badge 已禁用 | PATCH 200；行「普通 已禁用」，按钮变「启用」 | PATCH 200；toast「已禁用（该账号会掉线）」 | — |
| 账号卡 | 启用 | 点「启用」 | PATCH 200、恢复 | PATCH 200；badge 消失 | PATCH 200 | — |
| 账号卡 | 删除 | 点 audit_del「删除」→ 确认 | DELETE 200、行消失 | DELETE 200；行数 3→2（admin + audit_u1）；toast 已删除 | `DELETE /api/accounts/{id}` 200 | — |
| 账号卡 | 可见工作流（勾选） | 真实点击模板复选框 | PATCH 200 保存 | PATCH 200，body `{"templates":["03af…"]}`；摘要「1 个工作流」；**点击后 details 立即收起**（每次勾选都要重新展开） | PATCH 200；`details.open=false` | **P1**（收起）✅ 已修复（提交 `2f6d25a`） |
| 账号卡 | 可见工作流（刷新确认） | `location.reload` 后展开 | 勾选仍在 | **保存确实生效**：刷新后摘要「1 个工作流」；但首屏勾选框数=0（账号行先渲染、模板未到），需强制 `visibilitychange` 或等 15s 才出现 2 个勾选框 | API `templates:["03af…"]`；race 记录：first render boxes=0 → force 后 2 | **P1**（渲染竞态）✅ 已修复（提交 `2f6d25a`） |
| 已发布模板 | 详情 | 点「详情」 | 插入明细 | GET 200，插入来源/参数明细 | `GET /api/templates/{id}` 200 | — |
| 已发布模板 | 重命名 | 改名为「隔离模板B-改名」 | PATCH 200、列表更新 | PATCH 200，名称即时更新；toast 已重命名 | PATCH 200 | — |
| 已发布模板 | 删除 | 删除并确认 | DELETE 200、行消失 | DELETE 200，行消失；历史 run 不受影响 | DELETE 200 | — |
| 已发布模板 | 删除后账号可见工作流 | API 核对 | 已删模板应从账号权限清理 | **未清理**：账号 `templates` 仍含已删 id（`d9a0…`），摘要会多算「2 个工作流」 | `GET /api/accounts` 返回 `["03af…","d9a0…"]`（后者模板已删） | **P2** ✅ 已修复（提交 `2f6d25a`） |
| 提示词库 | 新建 | 填内容/名字保存 | 200/201、入库 | POST 201；行出现；toast 已加入库 | `POST /api/prompts` 201 | — |
| 提示词库 | 编辑 | 追加文字保存 | PATCH 200 | PATCH 200；toast 提示词已更新；文本已变 | `PATCH /api/prompts/{id}` 200 | — |
| 提示词库 | 删除 | 点击删除→确认 | DELETE 200 | DELETE 200；行消失 | DELETE 200 | — |
| 提示词库 | 类型筛选 | 选反向 | 只显示反向 | 正常（新后端）：请求 `kind=negative` 200 | 200 | — |
| 备份 | 导出 | 点导出 | 下载 JSON | 下载 `workbench-backup-20261214-2114.json` 5,821 B | GET 200 + download completed | — |
| 备份 | 导入 | 选导出的文件→覆盖并导入 | POST 200、提示恢复数 | POST 200；toast「已恢复 13 个模板；导入前的旧数据已自动备份到 …pre-restore-20261214-211444.json」 | `POST /api/backup` 200 | — |
| 磁盘清理 | 清理 30 天前 | 点按钮 | dry-run 提示 | 200，toast「没有 30 天前的图片」（沙箱无图） | `POST /api/disk/cleanup` 200 | — |
| 公网试用 | 关闭态按钮 | 读取/点击 | 开启可用、关闭/复制/打开禁用 | `start disabled=false`、`stop/copy/open disabled=true`；点击禁用的「复制」无请求；线路下拉 1.5s 后被 `/api/remote` 重置回 `auto`（预期） | 无请求 | — |

---

## 六、废弃功能专项核对（任务第 4 项）

| 检查项 | 结论 | 证据 |
|---|---|---|
| 页面是否还有指向「设备授权 / 邀请令牌」的**可见按钮** | **没有**。两张卡片仍存在于 HTML 但 `display:none`，内部 12 类废弃按钮 `visible=0` | `admin-live.json`「废弃功能残留核对」：`[data-approve]/[data-reject]/[data-revoke]/[data-tok-*]/#tok-*` 可见数全为 0 |
| 是否还有**报错请求** | 没有。`/api/devices`、`/api/tokens` 仍在轮询但均 200（兼容层保留），无 4xx/5xx | 首屏 16 个请求中 devices/tokens 200 |
| 是否还有**可见文案**指向废弃功能 | **有，2 处**：公网试用运行态/关闭态 note 仍写「邀请令牌 / 设备授权 / 公网邀请令牌卡片」；备份说明仍写「设备 / 令牌只做归档」 | 可见 `.note` 文本抓取（§2 表） |
| 移动端是否还有旧指引 | 有（低风险）：受限账号空态文案「在电脑上打开管理页 →「设备授权」→…」仅当账号无任何可见模板时出现；普通账号管理拒绝页写「把本设备设为管理员」 | `app.js` 空态文案；`_ADMIN_DENIED_PAGE` 文案 |
| 「可见工作流」勾选是否真的保存 | **保存成功**，但确认体验有缺陷：PATCH 200 + 刷新后摘要 1 个工作流；首屏勾选框可能空 15s、每次勾选后列表收起 | §5 表两条 + `sandbox-visible.json` race |

---

## 七、问题清单（按严重度）

### P0（阻断/数据丢失/越权）
- 无。

### P1（明显坏掉或严重误导，需尽快修）
1. **可见工作流刷新后勾选框不渲染（渲染竞态）**：`loadAccounts()` 先于 `loadTemplates()` 完成时，`renderAccounts()` 用空 `state.templates` 生成 0 个勾选框，且模板加载完成后不会重绘账号行，最长等 15 秒轮询 / 切后台才恢复；期间摘要显示「无」，管理员会以为权限没保存。修复：模板加载后调用一次 `renderAccounts()`（或账号渲染依赖模板就绪）。✅ 已修复（提交 `2f6d25a`）
2. **每次勾选「可见工作流」后列表自动收起**：`patchAccount → loadAccounts → renderAccounts` 重建 `<details>`，丢失展开状态。修复：保存展开状态（类似 `openPerms`）或局部更新摘要。✅ 已修复（提交 `2f6d25a`）
3. **线上可见文案仍指引已隐藏的「设备授权 / 公网邀请令牌」**：公网试用 note 两处（运行态/关闭态）。修复：改成「账号/登录」语义，删除隐藏卡片 DOM 与对应轮询（`/api/devices`、`/api/tokens`）。✅ 文案已修复（提交 `2f6d25a`）；隐藏卡片 DOM 与轮询按「不扩大范围」保留。
4. **部署版本错位（已恢复，需流程修正）**：0.12.0 前端先上、旧后端进程未重启时，提示词库编辑 `PATCH 405`、类型筛选失效。建议前后端同启/加版本握手，避免灰度窗口出现「按钮必失败」。

### P2（功能缺陷/体验问题）
5. 图库「按模板筛选」下拉无效（`galleryState.template` 未参与过滤、change 未重绘）。✅ 已修复（提交 `2f6d25a`）
6. 模板删除后账号「可见工作流」残留已删 id，摘要多算；删除模板时应清理 `accounts.templates`（或渲染时过滤）。✅ 已修复（渲染时过滤，提交 `2f6d25a`）
7. 工作台没有「队列」「设置」入口（与本次体检预期不符；如需请产品确认）。✅ 已修复（提交 `2f6d25a`）
8. 管理页「已发布模板」没有「下线」按钮（只有删除）；发布入口在 ComfyUI 画布，不在管理页。
9. 固定地址 `http://100.x.y.z:8189/workbench` 本机不可达/打开空白（Tailscale 入口；需确认 8189 是否监听 Tailscale 网卡或防火墙）。
10. 备份说明「设备 / 令牌只做归档」、普通账号管理拒绝页「把本设备设为管理员」等旧语义残留。

### P3（噪声/小瑕疵）
11. `GET /favicon.ico` 404（每页一次，全站噪声）。
12. 登录前 `GET /workbench/manifest.webmanifest` 401（PWA 安装清单拿不到，控制台会有 Manifest 错误）。
13. 管理员账号行「全部（含以后新发布的）」勾选框显示未勾选且禁用，但管理员实际全可见（语义不一致）。
14. 首次 8189 访问撞上服务重启出现一次 `ERR_CONNECTION_REFUSED`（环境瞬断，重试正常）。

---

## 八、证据与附件

### 8.1 关键截图（`<ComfyUI目录>\_wbwork\audit\`）

| 场景 | 文件 |
|---|---|
| 管理页首屏 / 刷新 / 公网关闭 / 公网恢复 | `admin-01-load.png`、`admin-02-refresh.png`、`admin-03-remote-stopped.png`、`admin-04-remote-started.png` |
| 磁盘试算 / 运行筛选 / 运行搜索 | `admin-05-disk-preview.png`、`admin-06-disk-group-preview.png`、`admin-07-runs-filter.png`、`admin-08-runs-search.png` |
| 账号卡 / 可见工作流 / 改密码 | `admin-09-accounts.png`、`admin-10-account-perms.png` |
| 模板详情 / 重命名 / 删除确认 | `admin-11-template-detail.png`、`admin-12-template-rename-modal.png`、`admin-13-template-delete-modal.png` |
| 提示词库（卡片/新建/编辑/405/删除/筛选/搜索） | `admin-13b-prompt-card.png`、`admin-14-prompt-new.png`、`admin-15-prompt-edit.png`、`admin-16-prompt-edit-save.png`、`admin-17-prompt-delete-modal.png`、`admin-18-prompt-filter.png`、`admin-19-prompt-search.png` |
| 工作台：模板页 / 提示词库 / 插入 / iframe / iframe 刷新 / 线上编辑复测 | `fix-01-list.png`、`fix-02-template.png`、`fix-03-prompt-picker.png`、`fix-04-prompt-picked.png`、`fix-05-admin-iframe.png`、`fix-06-iframe-refresh.png`、`fix-07-live-prompt-save.png` |
| 图库 / 多选 / 对比 / 大图 / 下载 / 复用 / 沙箱保存 | `workbench-07-gallery.png`、`workbench-08-selection.png`、`workbench-09-compare.png`、`workbench-10-viewer.png`、`workbench-11-download.png`、`workbench-12-reuse.png`、`workbench-14-sandbox-save.png` |
| 登录/权限（登录页、管理员、退出、普通账号、拒绝页、公网） | `lan-01-login.png`、`lan-02-admin-unauth.png`、`lan-03-after-login.png`、`lan-04-admin-authed.png`、`lan-05-after-logout.png`、`lan-06-sandbox-login.png`、`lan-07-bad-password.png`、`lan-08-normal-user.png`、`lan-09-normal-user-admin-denied.png`、`lan-10-public-login.png`、`lan-11-public-admin-unauth.png`、`lan-12-public-user.png`、`lan-13-public-admin-denied.png` |
| 沙箱账号/模板/备份/磁盘 | `sandbox-03…sandbox-18`；`iso-03…iso-10`；`iso2-01…iso2-05` |
| 沙箱竞态 / 提示词 CRUD | `sandbox21-race.png`、`sandbox22-prompt-created.png`、`sandbox24-prompt-edited.png`、`sandbox26-prompt-deleted.png`、`sandbox27-visible-check.png`、`sandbox28-visible-persisted.png` |

### 8.2 结构化证据（JSON）

| 文件 | 内容 |
|---|---|
| `admin-live.json` / `admin-live-0.11.10.json` | 管理页每一步：点击坐标、请求方法/URL/状态/请求体、toast、弹窗、console/exception、截图路径 |
| `fix.json` | 重启后模板页/提示词库/iframe/线上 PATCH 复测 |
| `workbench.json` | 图库/选择/对比/大图/下载/收藏/沙箱保存 |
| `lan.json` | 8189/公网/普通账号登录与权限全量请求状态 |
| `sandbox.json` / `sandbox-iso.json` / `sandbox-visible.json` | 沙箱破坏性按钮、可见工作流持久化/竞态/残留 |
| `downloads/workbench-backup-*.json` | 导出的备份文件（线上 50,629 B；沙箱 5,821 B） |
| `downloads/qwen-t2i_20261214-1924_1024x1024_01.png` | 大图「保存原图」下载成功的原图（1,113,655 B） |

### 8.3 复现方式（摘要）

```powershell
# 1) 启动独立 headless Edge
& 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe' --headless=new --remote-debugging-port=9335 `
  --user-data-dir=<ComfyUI目录>\_wbwork\edge-profile-9335 --window-size=1440,1100 about:blank

# 2) 线上管理页逐按钮
cd <ComfyUI目录>\_wbwork\audit; $env:CDP_PORT='9335'; node phase-admin-live.mjs

# 3) 工作台 / 登录权限
$env:CDP_PORT='9335'; node phase-workbench.mjs
$env:CDP_PORT='9336'; node phase-lan.mjs

# 4) 破坏性按钮：隔离沙箱（独立数据目录，不碰线上）
cd <项目目录>\comfyui-workbench
$env:WB_TEST_HOME='<ComfyUI目录>\_wbwork\sandbox-home3'; $env:WB_TEST_PORT='8499'
$env:COMFYUI_WORKBENCH_LAN_PORT='8490'; $env:COMFYUI_WORKBENCH_PUBLIC_PORT='8497'
& '<ComfyUI目录>\python\python.exe' selftest\run.py
cd <ComfyUI目录>\_wbwork\audit; $env:CDP_PORT='9335'; node phase-visible.mjs
```

> 清理：隔离沙箱进程与 headless Edge 用完已停止；线上数据除「收藏 192420 测试图」被取消后已恢复外无改动。

---

## 九、建议修复顺序

1. **P1-1/P1-2 账号可见工作流**：模板加载完成后重绘账号行；保存并恢复 `details.open` 状态；删除模板时同步清理账号 `templates`。
2. **P1-3 废弃文案/轮询**：删除隐藏的设备授权/邀请令牌卡片 DOM 及 `/api/devices`、`/api/tokens` 轮询；文案统一改为账号/登录；同步更新 README。
3. **P1-4 部署流程**：前端静态与后端进程同版本发布；加 `/api/health` 版本号或前端版本握手，避免「新按钮打旧接口」的 405 窗口。
4. **P2 图库模板筛选**：`galleryCells()` 加 `galleryState.template` 过滤，change 后 `renderGallery()`。
5. **P2 界面预期对齐**：确认是否要补「队列/设置」入口和「模板下线」；固定地址入口做连通性自检（打开前 HEAD 探测，失败给 toast 而不是空白页）。
6. **P3 噪声**：补 favicon；管理员行「全部」勾选语义修正；登录前允许 manifest 访问或忽略 401。
