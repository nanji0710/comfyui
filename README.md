# ComfyUI Workbench

把电脑上的 ComfyUI 工作流变成手机上的简易表单：选模板、填提示词、点生成，手机上直接看图、保存、继续出图。

项目由两部分组成：

- **电脑端插件**：放在 ComfyUI 的 `custom_nodes` 里，负责模板、图片、账号、权限和网页管理后台。
- **Android App**：原生手机客户端，也支持直接用手机浏览器访问网页版工作台。

## 它能做什么

- **手机出图**：手机上只显示你用得到的参数，填好就能生成，不用碰电脑上的节点图。
- **批量生成**：一次可选生成 1、2、4、8 张，种子自动随机，方便抽卡。
- **图库与收藏**：按时间浏览出图，支持收藏、搜索、查看原图、下载原图。
- **参数复用**：点开一张图可以直接用它的提示词和参数再生成一张。
- **参考图**：手机上可以上传参考图，也可以从已生成的图里选一张当参考图。
- **模板自动同步**：在电脑上改完工作流，已发布的手机模板会自动更新。
- **提示词库**：支持正向、反向提示词，支持搜索、共享，所有工作流都能调用。
- **小黑盒导入**：粘贴小黑盒帖子链接，自动识别帖子里的正向/反向提示词，可填入当前工作流或存进词库。
- **任务管理**：查看排队和生成中的任务，显示真实进度，退出再回来也能接着看。
- **完成通知**：任务完成或失败时手机收到通知。
- **账号与权限**：管理员、普通账号分开；普通账号只能看到分配给自己的模板和自己生成的图。
- **管理后台**：电脑或手机浏览器打开 `/workbench/admin`，管理账号、模板、提示词、设备和系统状态。
- **自动选线路**：同一个 Wi-Fi 优先走局域网；外出优先走 Tailscale；Tailscale 实在连不上才走公网兜底。
- **安全连接**：局域网/Tailscale 使用 HTTPS，手机首次连接会记住证书；登录有密码哈希、会话和限速保护。
- **原生 App 体验**：Android App 支持账号切换、线路状态、运行诊断、后台保活提示和深色玻璃界面。

## 下载与安装

### 电脑端（ComfyUI 插件）

1. 把 `comfyui-workbench` 文件夹放到 `ComfyUI/custom_nodes/` 目录。
2. 重启 ComfyUI。
3. 首次启动会生成一个随机管理员初始密码，保存在 `ComfyUI/user/workbench/admin-initial-password.txt`。
4. 打开 `http://127.0.0.1:8188/workbench/admin`，用管理员账号登录。
5. 回到 ComfyUI 画布，点右上角「📱 发布到工作台」，选择工作流并勾选手机上要显示的参数，发布即可。

> 小黑盒导入需要额外安装 `playwright`，并且电脑上有 Edge 或 Chrome。不装也不影响其它功能。
>
> 也可以直接在手机浏览器访问 `https://<电脑局域网IP>:8189/workbench`，走局域网 HTTPS。

### 手机端（Android App）

1. 在 [GitHub Releases](https://github.com/nanji0710/comfyui/releases/latest) 下载最新的 `ComfyWorkbench-<版本号>.apk`。
2. 安装到 Android 12 及以上版本的手机。
3. 打开 App，输入你自己服务器的地址、账号和密码登录（App 不内置任何服务器地址或账号，首次使用需要自行填写）。
4. 同 Wi-Fi 下会自动走局域网；外出时打开手机 Tailscale 会自动走 Tailscale；两者都不通时再走公网兜底。

## 访问方式说明

| 场景 | 走什么线路 | 说明 |
|---|---|---|
| 手机和电脑在同一个 Wi-Fi | 局域网 HTTPS（8189） | 速度最快，需要在手机上允许本地网络权限 |
| 电脑开着、手机在外 | Tailscale | 手机和电脑登录同一个 Tailscale 账号，并保持 Tailscale 开启 |
| Tailscale 不可达 | 公网兜底（Tailscale Funnel 等） | 最后手段，需要电脑端在管理页开启公网试用 |
| 纯电脑操作 | `http://127.0.0.1:8188/workbench/admin` | 同样需要账号登录，不再有本机免登录 |

## 目录结构

```text
comfyui/
├── comfyui-workbench/      电脑端 ComfyUI 插件（后端、手机网页、管理页、自检）
├── android/                原生 Android App（Kotlin + Jetpack Compose）
├── docs/                   交接文档、体检报告等
├── ui-redesign/            UI 重设计参考稿和图标源文件
└── README.md               本文件
```

## 自检与构建

后端自检（不启动 ComfyUI 也能跑，使用 ComfyUI 自带的 Python）：

```powershell
cd comfyui-workbench
python selftest\run_all.py
```

当前自检结果：**131 项全部通过**。

Android App 构建（release 签名包）：

```powershell
cd android
.\gradlew.bat :app:assembleRelease
```

首次构建需要先配置本机的 Android SDK（在 `android/local.properties` 写入 `sdk.dir=...`，或设置 `ANDROID_HOME` 环境变量；`local.properties` 不入库）。构建后把 `app\build\outputs\apk\release\app-release.apk` 复制为：

```text
android/build/ComfyWorkbench-<版本号>.apk
android/build/ComfyWorkbench-latest.apk
```

### 自动发布（GitHub Actions）

推送到 `main` 后会自动完成：

- 递增版本号和 `versionCode`
- 更新 `version.json` 与本文件的版本日志
- 构建并校验签名的 Release APK
- 提交版本变更、打 Tag、发布 GitHub Release 并上传 APK

手机 App 打开「我的 → 检查更新」即可检查新版本、查看更新说明并下载安装。

## 版本日志

### 1.0.3（2026-12-17）

- 首页实况与任务列表实时显示剩余待生成张数，每 2 秒自动刷新进度
- 最近作品与作品页改为新图优先排序，一次生成四张按 DCBA 顺序展示
- 修复重新进入工作流时提示词缓存残留，空白表单不再回填旧内容
- 首页实况支持多个进行中工作流左右滑动切换，逐项显示进度与取消

### 1.0.2（2026-12-17）

- 完善公开文档与 Gradle 启动脚本，确保全新克隆按说明配置即可构建

### 1.0.1（2026-12-17）

- App 新增检查更新、下载安装与历史更新日志
- 新增 GitHub Actions 自动发版流程：自动递增版本号、更新日志并发布 Release

### 1.0.0（2026-12-17）

- 发布首个正式版，Android 版本号升级为 `1.0.0`（versionCode 80）。
- 新增完整项目 README、功能介绍和版本日志。
- 整理并发布 GitHub Release 安装包。
- 集成此前的安全加固、提示词库、小黑盒导入、管理后台重构和原生 App。

### 0.14.6（2026-12-17）

- 恢复线路策略：同 Wi-Fi 走局域网，外出走 Tailscale，Tailscale 真不通才走公网兜底。
- 不再因为 Tailscale 慢就切公网，Tailscale 探测超时放宽到 8 秒。

### 0.14.5（2026-12-17）

- 修复局域网 HTTPS 证书每次启动误重新生成的问题，避免手机证书校验失败。
- 登录页增加「重置证书信任」入口。

### 0.14.4（2026-12-17）

- 完成安全审计整改，加强登录、会话、限速、请求校验和上传限制。
- 新增小黑盒提示词导入。
- 重构电脑端管理后台，改用左侧导航和账号卡片布局。

### 0.12.x（2026-12-15）

- 加入单设备登录策略：新登录会顶掉旧会话。
- 设置页支持退出所有设备，被顶掉时给出明确提示。
- 精简设置、登录页、提示词库等界面文案和布局。

### 0.11.x（2026-12-14）

- 上线账号体系：权限只由账号角色决定。
- 管理后台支持账号管理，App 支持账号切换。
- 提示词库支持正向/反向和共享。

### 0.10.x（2026-12-11 ～ 2026-12-14）

- 后端性能与安全加固，管理页重做。
- 出图文件名统一带时间戳，预览图和大图加载优化。
- App 支持图库缩略图、看图预加载、任务恢复和完成通知。

### 0.6.x ～ 0.9.x（2026-12-10 ～ 2026-12-11）

- 原生 Android App 从初版迭代到可用：液态玻璃界面、图库、看图器、任务队列、提示词库。
- 自动选择局域网 / Tailscale 线路，支持参考图上传和批量生成。

## 说明

- 数据保存在 `ComfyUI/user/workbench/`，输出图片仍由 ComfyUI 管理。
- 不要把 ComfyUI 的 `8188` 端口直接暴露到公网；远程访问请用工作台的 8189 / Tailscale / 公网兜底入口。
- 详细开发与运维记录见 `docs/交接文档.md`，插件接口说明见 `comfyui-workbench/README.md`。
