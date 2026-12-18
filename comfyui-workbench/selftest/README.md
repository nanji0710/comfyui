# selftest —— 不启动 ComfyUI 的后端回归

用两个桩模块（`folder_paths` / `server`）把 `__init__.py` 单独跑起来：独立数据库（`selftest/.sandbox`）、独立端口（8199 / 8190 / 8191），不碰正在运行的 ComfyUI（8188 / 8189 / 8186）。

```powershell
# 一条命令跑完（起实例 → 跑用例 → 关进程）
python comfyui-workbench\selftest\run_all.py
```

覆盖的核心回归组（当前共 150 项全部通过）：

| 组 | 验证内容 |
|---|---|
| 基础 | health / info / status；status 第二次 <100ms（进程内缓存生效） |
| 运行 | `/api/runs` 的 `owner` / `owner_name` / `template_id` / 实时 `remaining`；批量图片最新优先（DCBA） |
| 收藏 | 读写、`owner` 落库 |
| 配置 | `GET/PATCH /api/config` 白名单（只允许 `auto_sync`） |
| 磁盘 | `/api/disk` 分组、`dry_run` 不删、拒绝 `..`、删图后清理 runs |
| 日志 | `/api/log` 尾部行数 |
| 备份 | 导出 version 2、导入生成 `pre_restore` |
| 批量 | 缺种子/回传默认种子时每批换种子、`vary_seed` 强制换、显式种子保持不变 |
| 鉴权 | 正确口令 200、跨站 POST 403、同源放行、第 6 次错误口令 429 |
| 去重 | 同一文件在 run 内/跨 run 只出现一次，`image_count` 按文件算 |
| 公网 | `8186` 匿名 `/api/me` 必须是 `admin:false` |
| 小黑盒提取 | 互动/备注/步骤/教程清洗；同行/括号/图一图二/行内/特别强调/负面限制标签；风格词不误判反向；正反向不串段 |

改完鉴权、图片、队列、磁盘任一接口，先跑这个再重启线上。

注意：`selftest/.sandbox` 是可丢弃的测试库，删掉即可重置；`run.py` 每次启动会写一份测试口令配置（`selftest-token`），与线上 `config.json` 无关。

