"""把 comfyui-workbench 跑在隔离环境里（独立数据库 + 独立端口），用于回归测试。

    python selftest/run.py            # 前台启动，Ctrl+C 结束
端口默认 8199，可用 WB_TEST_PORT 覆盖；不会碰正在运行的 ComfyUI（8188/8189）。
"""
import importlib.util
import json
import os
import sys
from typing import Any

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
# 主题分类走自带假 Ollama 接口：离线、确定性，不碰本机真实模型
os.environ["COMFYUI_OLLAMA_URL"] = f"http://127.0.0.1:{PORT}/__ollama"
os.environ["COMFYUI_OLLAMA_MODEL"] = "test-model"

# 口令门必须要有一个口令，否则限流/跨站这些用例测不到
_config_dir = os.path.join(_stub_paths.USER, "workbench")
os.makedirs(_config_dir, exist_ok=True)
with open(os.path.join(_stub_paths.USER, ".wb-sandbox-marker"), "w", encoding="utf-8") as _marker:
    _marker.write("workbench-selftest-sandbox\n")
with open(os.path.join(_config_dir, "config.json"), "w", encoding="utf-8") as handle:
    json.dump(
        {"lan": True, "lan_port": 8190, "auto_sync": True},
        handle,
        ensure_ascii=False,
        indent=2,
    )

fake = web.Application()

# ── 假的 ComfyUI 本体：记录提交的 prompt，回一份「已完成」的历史 ──
SUBMITTED: list[dict] = []
HISTORY: dict[str, dict] = {}
RUNNING: list[str] = []
PENDING: list[str] = []
_counter = {"n": 0}


async def fake_prompt(request: web.Request) -> web.Response:
    body = await request.json()
    _counter["n"] += 1
    prompt_id = f"p{_counter['n']}"
    SUBMITTED.append(body.get("prompt") or {})
    HISTORY[prompt_id] = {
        "status": {"status_str": "success", "completed": True, "messages": []},
        "outputs": {
            "9": {"images": [{"filename": "same.png", "subfolder": "image", "type": "output"}]},
        },
    }
    return web.json_response({"prompt_id": prompt_id})


async def fake_history(request: web.Request) -> web.Response:
    pid = request.match_info["pid"]
    # 真实 ComfyUI 的 /history/{id} 返回 {prompt_id: {...}}，别只回内层
    entry = HISTORY.get(pid)
    return web.json_response({pid: entry} if entry else {})


fake.router.add_post("/prompt", fake_prompt)
fake.router.add_get("/history/{pid}", fake_history)
fake.router.add_get("/__submitted", lambda request: web.json_response({"prompts": SUBMITTED}))
fake.router.add_get("/__history", lambda request: web.json_response(HISTORY))


async def fake_queue(request: web.Request) -> web.Response:
    return web.json_response({
        "queue_running": [[i, pid, {}, {}, []] for i, pid in enumerate(RUNNING)],
        "queue_pending": [[i, pid, {}, {}, []] for i, pid in enumerate(PENDING)],
    })


async def fake_set_running(request: web.Request) -> web.Response:
    body = await request.json()
    RUNNING[:] = [str(item) for item in (body.get("ids") or [])]
    return web.json_response({"ok": True, "running": RUNNING})


async def fake_set_pending(request: web.Request) -> web.Response:
    body = await request.json()
    PENDING[:] = [str(item) for item in (body.get("ids") or [])]
    return web.json_response({"ok": True, "pending": PENDING})


fake.router.add_get("/queue", fake_queue)
fake.router.add_post("/__running", fake_set_running)
fake.router.add_post("/__pending", fake_set_pending)

# ── 假的 ComfyUI WebSocket：让插件的进度监听线程连上来，测试可通过 /__progress 推事件 ──
import asyncio  # noqa: E402

WS_QUEUES: list[asyncio.Queue] = []


async def fake_ws(request: web.Request) -> web.WebSocketResponse:
    ws = web.WebSocketResponse()
    await ws.prepare(request)
    queue: asyncio.Queue = asyncio.Queue()
    WS_QUEUES.append(queue)

    async def pump() -> None:
        while not ws.closed:
            message = await queue.get()
            if message is None:
                break
            await ws.send_str(message)

    pump_task = asyncio.create_task(pump())
    try:
        async for _ in ws:
            pass
    finally:
        pump_task.cancel()
        if queue in WS_QUEUES:
            WS_QUEUES.remove(queue)
    return ws


async def fake_progress(request: web.Request) -> web.Response:
    body = await request.json()
    message = json.dumps(body, ensure_ascii=False)
    sent = 0
    for queue in list(WS_QUEUES):
        queue.put_nowait(message)
        sent += 1
    return web.json_response({"ok": True, "sent": sent, "clients": len(WS_QUEUES)})


fake.router.add_get("/ws", fake_ws)
fake.router.add_post("/__progress", fake_progress)
fake.router.add_get("/__ws_clients", lambda request: web.json_response({"clients": len(WS_QUEUES)}))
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

# ── 假 Ollama：给主题自动分类提供确定性响应 ──
_OLLAMA_STATS = {"chat": 0, "generate": 0, "loaded": False, "keep_alive_zero": 0}


def _zero_keep_alive(value: Any) -> bool:
    if isinstance(value, bool):
        return False
    if isinstance(value, (int, float)):
        return value <= 0
    return str(value or "").strip().lower() in ("0", "0s", "0m", "0h")


def _mock_theme_labels(text: str) -> list[str]:
    if "主题键测试" in text:
        # 验证英文 key 映射 / 非法标签过滤 / 最多 3 个
        return ["portrait", "不存在主题", "夏日海边", "冬日雪景", "古风国风"]
    if "人像" in text or "写真" in text:
        return ["人像写真", "室内居家"]
    if "静物" in text or "美食" in text:
        return ["美食静物"]
    if "古风" in text:
        return ["古风国风"]
    if "雪" in text:
        return ["冬日雪景"]
    return ["通用"]


async def mock_ollama_tags(request: web.Request) -> web.Response:
    return web.json_response({"models": [{"name": "test-model:latest"}]})


async def mock_ollama_stats(request: web.Request) -> web.Response:
    return web.json_response(dict(_OLLAMA_STATS))


async def mock_ollama_chat(request: web.Request) -> web.Response:
    _OLLAMA_STATS["chat"] += 1
    try:
        body = await request.json()
    except Exception:
        body = {}
    if _zero_keep_alive(body.get("keep_alive")):
        _OLLAMA_STATS["keep_alive_zero"] += 1
        _OLLAMA_STATS["loaded"] = False
    else:
        _OLLAMA_STATS["loaded"] = True
    system = ""
    content = ""
    for message in body.get("messages") or []:
        if not isinstance(message, dict):
            continue
        if message.get("role") == "system":
            system += str(message.get("content") or "")
        elif message.get("role") == "user":
            content = str(message.get("content") or "")
    if "扩写专家" in system:
        payload = {
            "character": "测试人物描述", "clothing": "测试服装描述", "pose": "测试姿势描述",
            "action": "测试动作描述", "expression": "测试表情描述", "scene": "测试场景描述",
            "camera": "测试镜头描述", "lighting": "测试光线描述", "style": "测试画质描述",
        }
        reply = json.dumps(payload, ensure_ascii=False)
    elif "命名助手" in system:
        reply = "反向测试标题" if "反向提示词" in system else "测试标题"
    else:
        text = content.split("提示词：", 1)[-1] if "提示词：" in content else content
        if "延迟主题测试" in text:
            await asyncio.sleep(1.2)
            labels = ["冬日雪景"]
        else:
            labels = _mock_theme_labels(text)
        reply = json.dumps({"themes": labels}, ensure_ascii=False)
    return web.json_response({"message": {"role": "assistant", "content": reply}})


async def mock_ollama_generate(request: web.Request) -> web.Response:
    _OLLAMA_STATS["generate"] += 1
    try:
        body = await request.json()
    except Exception:
        body = {}
    if _zero_keep_alive(body.get("keep_alive")):
        _OLLAMA_STATS["loaded"] = False
    return web.json_response({"done": True})


fake.router.add_get("/__ollama/api/tags", mock_ollama_tags)
fake.router.add_get("/__ollama/__stats", mock_ollama_stats)
fake.router.add_post("/__ollama/api/chat", mock_ollama_chat)
fake.router.add_post("/__ollama/api/generate", mock_ollama_generate)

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
