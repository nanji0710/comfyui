"""把 comfyui-workbench 跑在隔离环境里（独立数据库 + 独立端口），用于回归测试。

    python selftest/run.py            # 前台启动，Ctrl+C 结束
端口默认 8199，可用 WB_TEST_PORT 覆盖；不会碰正在运行的 ComfyUI（8188/8189）。
"""
import importlib.util
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "stubs"))

PLUGIN_DIR = os.path.dirname(HERE)
os.environ.setdefault("COMFYUI_WORKBENCH_LAN_PORT", "8190")
os.environ.setdefault("COMFYUI_WORKBENCH_PUBLIC_PORT", "8191")

from aiohttp import web  # noqa: E402

import folder_paths as _stub_paths  # noqa: E402  (桩：先拿到沙箱目录)
import server  # noqa: E402  (桩)

PORT = int(os.environ.get("WB_TEST_PORT", "8199"))
TEST_TOKEN = os.environ.get("WB_TEST_TOKEN", "selftest-token")

# 口令门必须要有一个口令，否则限流/跨站这些用例测不到
_config_dir = os.path.join(_stub_paths.USER, "workbench")
os.makedirs(_config_dir, exist_ok=True)
with open(os.path.join(_config_dir, "config.json"), "w", encoding="utf-8") as handle:
    json.dump(
        {"lan": True, "lan_port": 8190, "token": TEST_TOKEN, "auto_sync": True, "pair": True},
        handle,
        ensure_ascii=False,
        indent=2,
    )

fake = web.Application()
fake.router.add_get("/queue", lambda request: web.json_response({"queue_running": [], "queue_pending": []}))
fake.router.add_get(
    "/system_stats",
    lambda request: web.json_response(
        {
            "system": {"comfyui_version": "selftest", "python_version": "3.13", "ram_total": 16 << 30, "ram_free": 8 << 30},
            "devices": [{"name": "Fake GPU", "vram_total": 8 << 30, "vram_free": 4 << 30}],
        }
    ),
)
server.PromptServer.instance.app = fake
server.PromptServer.instance.routes = web.RouteTableDef()
server.PromptServer.instance.port = PORT

spec = importlib.util.spec_from_file_location(
    "comfyui_workbench",
    os.path.join(PLUGIN_DIR, "__init__.py"),
    submodule_search_locations=[PLUGIN_DIR],
)
module = importlib.util.module_from_spec(spec)
sys.modules["comfyui_workbench"] = module
spec.loader.exec_module(module)

fake.add_routes(server.PromptServer.instance.routes)

if __name__ == "__main__":
    print(f"selftest: plugin={PLUGIN_DIR} port={PORT}", flush=True)
    web.run_app(fake, host="127.0.0.1", port=PORT, print=None)
