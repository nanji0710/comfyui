"""comfyui-workbench 后端回归（配合 selftest/run.py 或 selftest/run_all.py 使用）。

覆盖：健康检查、状态缓存、运行归属、收藏归属、配置白名单、磁盘统计/清理、
日志尾部、备份往返、口令门限流、跨站拦截、公网入口按账户角色判权限、提示词库（正/反向、
共享、按 owner 的改删权限、旧客户端默认正向）、会话管理（踢下线 / 全部下线、
受影响的会话立刻 401）、数据库索引。
"""
import base64
import hashlib
import json
import os
import shutil
import sqlite3
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request

TOKEN = os.environ.get("WB_TEST_TOKEN", "selftest-token")
PORT = os.environ.get("WB_TEST_PORT", "8199")
BASE = f"http://127.0.0.1:{PORT}"
LAN = "https://127.0.0.1:8190"
PUB = "http://127.0.0.1:8191"
ADMIN_PASSWORD = ""
LOCAL_SESSION = ""
LOCAL_ADMIN_USER = "localadmin"
LOCAL_ADMIN_PASSWORD = "local-selftest-pw"
SSL_CONTEXT = ssl._create_unverified_context()


def _lan_ip():
    import socket

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        return sock.getsockname()[0]
    finally:
        sock.close()


EXT = f"https://{_lan_ip()}:8190"

HERE = os.path.dirname(os.path.abspath(__file__))
HOME = os.environ.get("WB_TEST_HOME") or os.path.join(HERE, ".sandbox")
DB = os.path.join(HOME, "user", "workbench", "workbench.db")
OUT = os.path.join(HOME, "output")

passed = []
failed = []


def _urlopen(request, timeout):
    if request.full_url.startswith("https://"):
        return urllib.request.urlopen(request, timeout=timeout, context=SSL_CONTEXT)
    return urllib.request.urlopen(request, timeout=timeout)


def check(name, condition, detail=""):
    (passed if condition else failed).append(name)
    print(("PASS " if condition else "FAIL ") + name + (f"  [{detail}]" if detail and not condition else ""))


def call(url, method="GET", body=None, headers=None, origin=None, local_auth=True):
    hdrs = dict(headers or {})
    if origin:
        hdrs["Origin"] = origin
    if (
        local_auth
        and LOCAL_SESSION
        and url.startswith(BASE)
        and not any(key.lower() == "cookie" for key in hdrs)
    ):
        hdrs["Cookie"] = f"wb_session={LOCAL_SESSION}"
    payload = None
    if body is not None:
        payload = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=payload, headers=hdrs, method=method)
    try:
        with _urlopen(request, 15) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()


def jcall(*args, **kwargs):
    status, raw = call(*args, **kwargs)
    try:
        return status, json.loads(raw or b"{}")
    except ValueError:
        return status, {"raw": raw[:200]}


def call_full(url, method="GET", body=None, headers=None, local_auth=True):
    hdrs = dict(headers or {})
    if (
        local_auth
        and LOCAL_SESSION
        and url.startswith(BASE)
        and not any(key.lower() == "cookie" for key in hdrs)
    ):
        hdrs["Cookie"] = f"wb_session={LOCAL_SESSION}"
    payload = None
    if body is not None:
        payload = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=payload, headers=hdrs, method=method)
    try:
        with _urlopen(request, 20) as response:
            return response.status, response.read(), dict(response.headers)
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read(), dict(exc.headers)


def session_of(headers):
    for key, value in headers.items():
        if key.lower() == "set-cookie" and "wb_session=" in value:
            return value.split("wb_session=", 1)[1].split(";", 1)[0]
    return ""


def seed():
    # 清掉上一次测试（或别的审计脚本）留在输出目录里的图，保证 disk 用例只看到下面种的两个目录；
    # 只允许删除由 run.py 标记过的自检沙箱，防止 WB_TEST_HOME 误指真实 ComfyUI 输出目录时误删用户文件。
    if not os.path.isfile(os.path.join(HOME, "user", ".wb-sandbox-marker")):
        raise RuntimeError(f"拒绝清理未带自检沙箱标记的目录：{OUT}（请通过 selftest/run_all.py 运行）")
    if os.path.isdir(OUT):
        for name in os.listdir(OUT):
            path = os.path.join(OUT, name)
            if os.path.isdir(path):
                shutil.rmtree(path, ignore_errors=True)
            else:
                try:
                    os.remove(path)
                except OSError:
                    pass
    os.makedirs(os.path.join(OUT, "image", "2026-12-08"), exist_ok=True)
    os.makedirs(os.path.join(OUT, "image", "2026-12-09"), exist_ok=True)
    tiny_png = base64.b64decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    )
    for day, name in (("2026-12-08", "a.png"), ("2026-12-09", "b.png")):
        with open(os.path.join(OUT, "image", day, name), "wb") as handle:
            handle.write(tiny_png if name == "b.png" else b"\x89PNG\r\n\x1a\n" + b"0" * 2048)
    with open(os.path.join(HOME, "user", "comfyui.log"), "w", encoding="utf-8") as handle:
        for index in range(300):
            handle.write(f"line {index}\n")
    now = time.time()
    conn = sqlite3.connect(DB)
    conn.execute("DELETE FROM runs")
    conn.execute(
        "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
        " VALUES(?,?,?,?,?,?,?,?,?,?)",
        (
            "run-test",
            "tpl1",
            "demo",
            "{}",
            "done",
            json.dumps([{"images": [{"filename": "a.png", "subfolder": "image/2026-12-08", "type": "output"}]}]),
            now - 10,
            now,
            "acct:localadmin001",
            "198.51.100.11",
        ),
    )
    # 批量生成的回归模板：种子参数（random=true）+ 一个普通数字
    prompt = {"3": {"class_type": "KSampler", "inputs": {"seed": 12345, "steps": 8}}}
    manifest = {
        "version": 1,
        "params": [
            {"key": "3.seed", "node": "3", "input": "seed", "type": "number",
             "label": "种子", "default": 12345, "min": 0, "max": 4294967295, "random": True},
            {"key": "3.steps", "node": "3", "input": "steps", "type": "number",
             "label": "步数", "default": 8, "min": 1, "max": 100},
        ],
    }
    conn.execute(
        "INSERT OR REPLACE INTO templates(id,name,prompt_json,manifest_json,created_at,updated_at,source,sync_hash)"
        " VALUES('tpl1','demo',?,?,?,?,?,?)",
        (json.dumps(prompt), json.dumps(manifest), now - 100, now, "file:selftest", "x"),
    )
    conn.execute("DELETE FROM favorites")
    # 本机直连测试专用的管理员账号：本机 8188 也必须先登录账号，不再有免登录超管
    local_salt = b"local-selftest-salt"
    local_digest = hashlib.pbkdf2_hmac(
        "sha256", LOCAL_ADMIN_PASSWORD.encode("utf-8"), local_salt, 120_000
    )
    local_hash = "pbkdf2_sha256$120000${}${}".format(
        base64.b64encode(local_salt).decode("ascii"),
        base64.b64encode(local_digest).decode("ascii"),
    )
    conn.execute(
        "INSERT OR REPLACE INTO accounts(id, username, password_hash, role, templates, created_at,"
        " disabled, password_source, password_is_initial) VALUES(?,?,?,?,NULL,?,0,'generated',0)",
        ("localadmin001", LOCAL_ADMIN_USER, local_hash, "admin", now),
    )
    conn.execute("DELETE FROM sessions WHERE account_id='localadmin001'")
    conn.commit()
    conn.close()


def main():
    global ADMIN_PASSWORD, LOCAL_SESSION
    # 全新沙箱初始化必须是空模板库：只有管理员发布后才出现工作流
    with sqlite3.connect(DB) as conn:
        fresh_templates = conn.execute("SELECT COUNT(*) FROM templates").fetchone()[0]
    check("template: 全新初始化的服务器没有任何预置工作流", fresh_templates == 0, str(fresh_templates))
    seed()
    pw_file = os.path.join(HOME, "user", "workbench", "admin-initial-password.txt")
    try:
        with open(pw_file, encoding="utf-8") as handle:
            ADMIN_PASSWORD = handle.read().strip()
    except OSError:
        ADMIN_PASSWORD = TOKEN

    status, data = jcall(f"{BASE}/workbench/api/health")
    check("health", status == 200 and data.get("ok"))
    check("health: 返回 server_id", bool((data or {}).get("server_id")), str(data))
    _health_spki = str((data or {}).get("tls_spki") or "")
    check(
        "health: 返回当前 LAN 证书 SPKI",
        len(_health_spki) == 64 and all(ch in "0123456789abcdef" for ch in _health_spki),
        _health_spki,
    )
    check("account: 初始管理员密码不是配置 token", bool(ADMIN_PASSWORD) and ADMIN_PASSWORD != TOKEN)
    status, data = jcall(
        f"{BASE}/workbench/api/login",
        "POST",
        {"username": LOCAL_ADMIN_USER, "password": LOCAL_ADMIN_PASSWORD},
        headers={"X-Forwarded-For": "203.0.113.9"},
        local_auth=False,
    )
    check("https: 非本机直连的明文 HTTP 登录被拒绝", status == 403, str(status))
    status_anon, data_anon = jcall(f"{BASE}/workbench/api/status", local_auth=False)
    check(
        "gate: 本机直连未登录也被要求账号会话",
        status_anon == 401,
        f"{status_anon} {data_anon}",
    )
    status, raw, headers = call_full(
        f"{BASE}/workbench/api/login",
        "POST",
        {"username": LOCAL_ADMIN_USER, "password": LOCAL_ADMIN_PASSWORD},
        local_auth=False,
    )
    LOCAL_SESSION = session_of(headers)
    check(
        "account: 本机直连 HTTP 账号登录成功",
        status == 200 and bool(LOCAL_SESSION),
        f"{status} {raw[:80]}",
    )

    status, data = jcall(f"{BASE}/workbench/api/status")
    check("status: load/queue/system", status == 200 and {"load", "queue", "system"} <= set(data))
    check("status: 队列来自桩", data.get("queue") == {"running": 0, "pending": 0}, str(data.get("queue")))
    import shutil as _shutil
    check(
        "status: GPU 负载有值",
        (data.get("load") or {}).get("gpu", {}).get("util") is not None
        or _shutil.which("nvidia-smi") is None,
    )
    status_proxy, data_proxy = jcall(
        f"{BASE}/workbench/api/status",
        headers={"X-Forwarded-For": "203.0.113.9"},
        local_auth=False,
    )
    check(
        "gate: 带转发头且无会话的本机请求被拒",
        status_proxy in (401, 403),
        f"{status_proxy} {data_proxy}",
    )
    started = time.time()
    jcall(f"{BASE}/workbench/api/status")
    second = time.time() - started
    check("status: 第二次 <100ms（缓存生效）", second < 0.1, f"{second * 1000:.0f}ms")

    status, data = jcall(f"{BASE}/workbench/api/info")
    check("info", status == 200 and data.get("ok"))
    check("info: 返回 https LAN 方案与 server_id", data.get("lan_scheme") == "https" and bool(data.get("server_id")))

    status, data = jcall(f"{BASE}/workbench/api/runs")
    runs = data.get("runs") or []
    check(
        "runs: owner/owner_name/template_id",
        status == 200
        and runs
        and runs[0].get("owner") == "acct:localadmin001"
        and runs[0].get("owner_name") == LOCAL_ADMIN_USER
        and runs[0].get("template_id") == "tpl1",
        str(runs[:1]),
    )
    check("runs: 已结束任务 remaining 为 0", runs and runs[0].get("remaining") == 0, str(runs[:1]))

    # ---- 图库 / 运行列表：批量 4 张按最新优先（DCBA）返回；进行中任务实时剩余张数 ----
    order_items = [
        {"index": i, "status": "done", "prompt_id": f"p{i}", "images": [
            {"filename": f"{name}.png", "subfolder": "order-test", "type": "output"}
        ], "error": None}
        for i, name in enumerate(("a", "b", "c", "d"))
    ]
    active_items = [
        {"index": 0, "status": "done", "prompt_id": "a0", "images": [], "error": None},
        {"index": 1, "status": "running", "prompt_id": "a1", "images": [], "error": None},
        {"index": 2, "status": "queued", "prompt_id": None, "images": [], "error": None},
        {"index": 3, "status": "done", "prompt_id": "a3", "images": [], "error": None},
    ]
    finishing_items = [
        {"index": i, "status": "done", "prompt_id": f"f{i}", "images": [], "error": None}
        for i in range(2)
    ]
    now = time.time()
    conn = sqlite3.connect(DB)
    for rid, status, items, created in (
        ("run-order-test", "done", order_items, now + 4),
        ("run-finishing-test", "running", finishing_items, now + 3),
        ("run-remaining-test", "running", active_items, now + 2),
        ("run-finished-test", "partial", active_items, now + 1),
    ):
        conn.execute(
            "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
            " VALUES(?,?,?,?,?,?,?,?,?,?)",
            (
                rid, "tpl1", "demo", "{}", status, json.dumps(items),
                created, None if status in ("queued", "running") else created + 1,
                None, None,
            ),
        )
    conn.commit()
    conn.close()

    status, gallery = jcall(f"{BASE}/workbench/api/gallery?limit=10")
    order_run = next((row for row in gallery.get("runs") or [] if row.get("id") == "run-order-test"), None)
    order_names = [image.get("filename") for image in (order_run or {}).get("images") or []]
    check("gallery: 批量新图在前（DCBA）", order_names == ["d.png", "c.png", "b.png", "a.png"], str(order_names))

    status, listed = jcall(f"{BASE}/workbench/api/runs?limit=10")
    by_id = {row.get("id"): row for row in listed.get("runs") or []}
    active_run = by_id.get("run-remaining-test") or {}
    check(
        "runs: 进行中任务实时 remaining 张数",
        active_run.get("batch") == 4 and active_run.get("remaining") == 2,
        str(active_run),
    )
    status, _ = jcall(f"{BASE}/__pending", "POST", {"ids": ["a1"]})
    status, listed = jcall(f"{BASE}/workbench/api/runs?limit=10")
    by_id = {row.get("id"): row for row in listed.get("runs") or []}
    active_run = by_id.get("run-remaining-test") or {}
    check(
        "runs: ComfyUI 排队中的 run 标为排队 executing=false phase=queued",
        active_run.get("executing") is False and active_run.get("phase") == "queued",
        str(active_run),
    )
    jcall(f"{BASE}/__pending", "POST", {"ids": []})
    status, listed = jcall(f"{BASE}/workbench/api/runs?limit=10")
    by_id = {row.get("id"): row for row in listed.get("runs") or []}
    active_run = by_id.get("run-remaining-test") or {}
    check(
        "runs: 未在 ComfyUI 队列但在运行的 run phase=running 不误报排队",
        active_run.get("executing") is False and active_run.get("phase") == "running",
        str(active_run),
    )
    finishing_run = by_id.get("run-finishing-test") or {}
    check(
        "runs: 全部完成待落库的 run phase=finishing 而非 queued",
        finishing_run.get("phase") == "finishing" and finishing_run.get("executing") is False,
        str(finishing_run),
    )
    status, _ = jcall(f"{BASE}/__running", "POST", {"ids": ["a1"]})
    status, listed = jcall(f"{BASE}/workbench/api/runs?limit=10")
    by_id = {row.get("id"): row for row in listed.get("runs") or []}
    active_run = by_id.get("run-remaining-test") or {}
    check(
        "runs: ComfyUI 正在执行的 run executing=true phase=running",
        active_run.get("executing") is True and active_run.get("phase") == "running",
        str(active_run),
    )
    jcall(f"{BASE}/__running", "POST", {"ids": []})
    finished_run = by_id.get("run-finished-test") or {}
    check("runs: 已结束任务忽略残留 queued 项", finished_run.get("remaining") == 0, str(finished_run))
    check("runs: 已结束任务 executing=false phase=partial", finished_run.get("executing") is False and finished_run.get("phase") == "partial", str(finished_run))
    check("runs: 批量最新在前由 gallery 负责，列表计数不变", (by_id.get("run-order-test") or {}).get("image_count") == 4)

    conn = sqlite3.connect(DB)
    conn.execute("DELETE FROM runs WHERE id IN ('run-order-test','run-finishing-test','run-remaining-test','run-finished-test')")
    conn.commit()
    conn.close()

    # ---- 批量 4 张阶段进度：多节点按权重累计，不靠全局单调钳制掩盖节点切换 ----
    progress_items = [
        {"index": i, "status": "running", "prompt_id": f"pg{i}", "images": [], "error": None}
        for i in range(4)
    ]
    progress_now = time.time()
    conn = sqlite3.connect(DB)
    conn.execute(
        "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
        " VALUES(?,?,?,?,?,?,?,?,?,?)",
        (
            "run-progress-test", "tpl1", "demo", "{}", "running",
            json.dumps(progress_items), progress_now, None, None, None,
        ),
    )
    conn.commit()
    conn.close()
    ws_clients = 0
    for _ in range(40):
        _, ws_info = jcall(f"{BASE}/__ws_clients")
        ws_clients = int(ws_info.get("clients") or 0)
        if ws_clients:
            break
        time.sleep(0.25)
    check("progress: 进度监听已连上 ComfyUI WebSocket", ws_clients >= 1, str(ws_clients))

    def push_progress(event: str, data: dict) -> None:
        jcall(f"{BASE}/__progress", "POST", {"type": event, "data": data})
        time.sleep(0.15)

    def run_progress_now() -> int | None:
        _, listed_now = jcall(f"{BASE}/workbench/api/runs?limit=10")
        row = next((item for item in listed_now.get("runs") or [] if item.get("id") == "run-progress-test"), None)
        return (row or {}).get("progress")

    progress_trace = []
    for image_index in range(4):
        prompt_id = f"pg{image_index}"
        base_nodes = {"3": {"state": "running", "value": 0, "max": 8}, "1": {"state": "pending"}}
        # 节点刚进入时 value=0 占位：不应报 0%（首张返回 None，仍显示不确定进度）
        push_progress("progress_state", {"prompt_id": prompt_id, "nodes": base_nodes})
        placeholder = run_progress_now()
        progress_trace.append(placeholder)
        # 第一阶段节点（采样 4/8）：按两节点权重累计为 12.5%
        push_progress(
            "progress_state",
            {"prompt_id": prompt_id, "nodes": {"3": {"state": "running", "value": 4, "max": 8}, "1": {"state": "pending"}}},
        )
        progress_trace.append(run_progress_now())
        # 切到第二阶段节点（VAE 1/2）：进度继续向前，不回退也不卡在上一阶段 100%
        push_progress(
            "progress_state",
            {"prompt_id": prompt_id, "nodes": {"3": {"state": "finished", "value": 8, "max": 8}, "1": {"state": "running", "value": 1, "max": 2}}},
        )
        progress_trace.append(run_progress_now())
        push_progress("execution_success", {"prompt_id": prompt_id})
        progress_trace.append(run_progress_now())
        with sqlite3.connect(DB) as conn:
            conn.execute(
                "UPDATE runs SET items_json=? WHERE id='run-progress-test'",
                (json.dumps([
                    {**item, "status": "done" if idx <= image_index else item["status"]}
                    for idx, item in enumerate(progress_items)
                ]),),
            )
            conn.commit()
        progress_trace.append(run_progress_now())
    expected_trace = [None, 6, 19, 25, 25, 25, 31, 44, 50, 50, 50, 56, 69, 75, 75, 75, 81, 94, 100, 100]
    check("progress: 多阶段节点权重累计（4 张 25/50/75/100）", progress_trace == expected_trace, str(progress_trace))
    check("progress: 起始占位状态不报 0%", progress_trace[0] is None, str(progress_trace[:2]))
    numeric_trace = [value for value in progress_trace if value is not None]
    check(
        "progress: 全流程无回退且最后一张为 100",
        all(a <= b for a, b in zip(numeric_trace, numeric_trace[1:])) and progress_trace[-1] == 100,
        str(progress_trace),
    )
    with sqlite3.connect(DB) as conn:
        conn.execute("DELETE FROM runs WHERE id='run-progress-test'")
        conn.commit()

    # ---- progress_state 只带非 pending 节点：退回 pending 的节点不能保留旧进度 ----
    with sqlite3.connect(DB) as conn:
        conn.execute(
            "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
            " VALUES(?,?,?,?,?,?,?,?,?,?)",
            (
                "run-progress-test", "tpl1", "demo", "{}", "running",
                json.dumps([{"index": 0, "status": "running", "prompt_id": "pg-pending",
                             "images": [], "error": None}]),
                time.time(), None, None, None,
            ),
        )
        conn.commit()
    push_progress(
        "progress_state",
        {"prompt_id": "pg-pending", "nodes": {
            "3": {"state": "running", "value": 6, "max": 8},
            "1": {"state": "pending"},
        }},
    )
    pending_before = run_progress_now()
    push_progress(
        "progress_state",
        {"prompt_id": "pg-pending", "nodes": {
            "1": {"state": "running", "value": 1, "max": 4},
        }},
    )
    pending_after = run_progress_now()
    push_progress(
        "progress_state",
        {"prompt_id": "pg-pending", "nodes": {
            "1": {"state": "running", "value": 2, "max": 4},
            "3": {"state": "pending"},
        }},
    )
    pending_reset = run_progress_now()
    check(
        "progress: 节点退回 pending 后不再按旧进度累计（隐式缺失/显式 pending 都生效）",
        pending_before == 38 and pending_after == 12 and pending_reset == 25,
        f"{pending_before} -> {pending_after} -> {pending_reset}",
    )
    with sqlite3.connect(DB) as conn:
        conn.execute("DELETE FROM runs WHERE id='run-progress-test'")
        conn.commit()

    status, data = jcall(f"{BASE}/workbench/api/favorites")
    check("favorites: 列表", status == 200 and isinstance(data.get("favorites"), list))
    status, data = jcall(
        f"{BASE}/workbench/api/favorites",
        "POST",
        {"filename": "a.png", "subfolder": "image/2026-12-08", "type": "output", "on": True},
    )
    check("favorites: 收藏成功", status == 200 and data.get("on"))
    conn = sqlite3.connect(DB)
    owner = conn.execute("SELECT owner FROM favorites WHERE key LIKE '%a.png'").fetchone()
    conn.close()
    check("favorites: 写入 owner", owner is not None and owner[0] == "", str(owner))

    status, data = jcall(f"{BASE}/workbench/api/config")
    check("config: 读取", status == 200 and "auto_sync" in data.get("config", {}))
    status, data = jcall(f"{BASE}/workbench/api/config", "PATCH", {"auto_sync": False})
    check("config: 关闭自动同步", status == 200 and data.get("config", {}).get("auto_sync") is False)
    status, data = jcall(f"{BASE}/workbench/api/config", "PATCH", {"auto_sync": True})
    check("config: 打开自动同步", status == 200 and data.get("config", {}).get("auto_sync") is True)
    status, data = jcall(f"{BASE}/workbench/api/config", "PATCH", {"token": "hack"})
    check("config: 拒绝非白名单键", status == 400)
    # 损坏的 config.json 必须保留原文件并拒绝覆盖，绝不能静默写回只剩一个字段的新配置
    _config_path = os.path.join(HOME, "user", "workbench", "config.json")
    with open(_config_path, "rb") as _handle:
        _config_before = _handle.read()
    _broken = b'{"lan": true, "broken": '
    with open(_config_path, "wb") as _handle:
        _handle.write(_broken)
    try:
        status, data = jcall(f"{BASE}/workbench/api/config", "PATCH", {"auto_sync": False})
        with open(_config_path, "rb") as _handle:
            _config_after = _handle.read()
        check(
            "config: 文件损坏时拒绝写入且不覆盖原文件",
            status == 500 and _config_after == _broken,
            f"{status} {_config_before[:40]!r} -> {_config_after[:80]!r}",
        )
        status_remote, data_remote = jcall(
            f"{BASE}/workbench/api/remote/start", "POST", {"provider": "tailscale"}
        )
        check(
            "config: 文件损坏时拒绝切换远程线路",
            status_remote == 500 and data_remote.get("ok") is False,
            f"{status_remote} {str(data_remote)[:100]}",
        )
    finally:
        with open(_config_path, "wb") as _handle:
            _handle.write(_config_before)
    status_spoof, data_spoof = jcall(
        f"{BASE}/workbench/api/login", "POST",
        {"username": "spoof-probe", "password": "not-a-password"},
        headers={"X-Workbench-Https": "1"}, local_auth=False,
    )
    check(
        "security: 直连核心伪造 X-Workbench-Https 不能绕过 HTTPS 登录限制",
        status_spoof == 403,
        f"{status_spoof} {str(data_spoof)[:100]}",
    )

    status, data = jcall(f"{BASE}/workbench/api/disk")
    groups = {group["path"]: group for group in (data.get("groups") or [])}
    check("disk: 两个目录", status == 200 and len(groups) == 2, str(list(groups)))
    check("disk: 文件数", groups.get("image/2026-12-08", {}).get("files") == 1)
    status, data = jcall(f"{BASE}/workbench/api/disk/cleanup", "POST", {"path": "image/2026-12-08", "dry_run": True})
    check(
        "disk: dry-run 不删",
        status == 200 and data.get("removed") == 1 and os.path.isfile(os.path.join(OUT, "image", "2026-12-08", "a.png")),
    )
    status, data = jcall(f"{BASE}/workbench/api/disk/cleanup", "POST", {"path": "../..", "dry_run": True})
    check("disk: 拒绝 ..", status == 400)
    status, data = jcall(f"{BASE}/workbench/api/disk/cleanup", "POST", {"path": "image/2026-12-08"})
    check("disk: 真删", status == 200 and data.get("removed") == 1 and not os.path.isfile(os.path.join(OUT, "image", "2026-12-08", "a.png")))
    conn = sqlite3.connect(DB)
    left = conn.execute("SELECT COUNT(*) FROM runs WHERE id='run-test'").fetchone()[0]
    conn.close()
    check("disk: 删图后清理 runs", left == 0, f"runs left={left}")

    status, data = jcall(f"{BASE}/workbench/api/log?lines=50")
    check("log: 尾部 50 行", status == 200 and len(data.get("lines") or []) == 50 and data["lines"][-1] == "line 299")

    status, raw = call(f"{BASE}/workbench/api/backup")
    payload = json.loads(raw)
    check("backup: version 4", payload.get("version") == 4)
    check(
        "backup: 含 templates/prompts/favorites/packs 且不含明文令牌",
        all(key in payload for key in ("templates", "prompts", "favorites", "packs"))
        and "tokens" not in payload and "devices" not in payload,
    )
    status, data = jcall(f"{BASE}/workbench/api/backup", "POST", payload)
    pre = data.get("pre_restore") or ""
    check("backup: 导入成功", status == 200 and data.get("ok"))
    check("backup: 生成导入前备份", os.path.isfile(pre), pre)

    # ---- 批量生成：客户端不带种子时，每一批必须换种子（否则 ComfyUI 命中缓存 → 同一张图） ----
    status, data = jcall(
        f"{BASE}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.steps": 8}, "batch": 4},
    )
    run_id = data.get("run_id") or ""
    check("batch: 提交成功", status == 200 and bool(run_id), str(data)[:120])
    detail = {}
    for _ in range(40):
        status, detail = jcall(f"{BASE}/workbench/api/runs/{run_id}")
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    run = detail.get("run") or {}
    items = run.get("items") or []
    check("batch: 4 条都完成", run.get("status") == "done" and len(items) == 4, f"{run.get('status')}/{len(items)}")
    status, data = jcall(f"{BASE}/__submitted")
    prompts = (data.get("prompts") or [])[-4:]
    seeds = [(prompt.get("3") or {}).get("inputs", {}).get("seed") for prompt in prompts]
    check("batch: 4 次提交都有 seed", len(seeds) == 4 and all(seed is not None for seed in seeds), str(seeds))
    check("batch: 4 个 seed 互不相同", len(set(seeds)) == 4, str(seeds))

    status, gallery = jcall(f"{BASE}/workbench/api/gallery?limit=10")
    batch_run = next((row for row in gallery.get("runs") or [] if row.get("id") == run_id), None)
    check(
        "gallery: 同一文件只出现一次",
        batch_run is not None and len(batch_run.get("images") or []) == 1,
        str(len((batch_run or {}).get("images") or [])),
    )
    status, listed = jcall(f"{BASE}/workbench/api/runs?limit=10")
    listed_run = next((row for row in listed.get("runs") or [] if row.get("id") == run_id), None)
    check("runs: image_count 按文件去重", (listed_run or {}).get("image_count") == 1, str((listed_run or {}).get("image_count")))

    # ---- 老客户端会把模板默认种子原样回传：服务端必须自己换，否则 4 张还是同一张 ----
    status, data = jcall(f"{BASE}/__submitted")
    before = len(data.get("prompts") or [])
    status, data = jcall(
        f"{BASE}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.seed": 12345, "3.steps": 8}, "batch": 4},
    )
    run_id = data.get("run_id") or ""
    for _ in range(40):
        status, detail = jcall(f"{BASE}/workbench/api/runs/{run_id}")
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    status, data = jcall(f"{BASE}/__submitted")
    prompts = (data.get("prompts") or [])[before:]
    seeds = [(prompt.get("3") or {}).get("inputs", {}).get("seed") for prompt in prompts]
    check("batch: 回传默认种子也会换", len(seeds) == 4 and len(set(seeds)) == 4, str(seeds))
    check("batch: 换掉的种子不等于默认值", 12345 not in seeds, str(seeds))

    # ---- 「按这条再来一张」：显式种子 + vary_seed 也要换 ----
    status, data = jcall(f"{BASE}/__submitted")
    before = len(data.get("prompts") or [])
    status, data = jcall(
        f"{BASE}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.seed": 777, "3.steps": 8}, "batch": 1, "vary_seed": True},
    )
    run_id = data.get("run_id") or ""
    for _ in range(40):
        status, detail = jcall(f"{BASE}/workbench/api/runs/{run_id}")
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    status, data = jcall(f"{BASE}/__submitted")
    prompts = (data.get("prompts") or [])[before:]
    seeds = [(prompt.get("3") or {}).get("inputs", {}).get("seed") for prompt in prompts]
    check("again: vary_seed 换掉固定种子", len(seeds) == 1 and seeds[0] != 777, str(seeds))

    # ---- 不传 vary_seed 的显式种子仍然尊重（固定种子要能复现） ----
    status, data = jcall(f"{BASE}/__submitted")
    before = len(data.get("prompts") or [])
    status, data = jcall(
        f"{BASE}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.seed": 777, "3.steps": 8}, "batch": 1},
    )
    run_id = data.get("run_id") or ""
    for _ in range(40):
        status, detail = jcall(f"{BASE}/workbench/api/runs/{run_id}")
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    status, data = jcall(f"{BASE}/__submitted")
    prompts = (data.get("prompts") or [])[before:]
    seeds = [(prompt.get("3") or {}).get("inputs", {}).get("seed") for prompt in prompts]
    check("fixed: 显式种子保持不变", seeds == [777], str(seeds))

    # ---- 新协议 random_seeds：显式固定种子等于模板默认值也必须保留；只有列出的才随机 ----
    before = len(jcall(f"{BASE}/__submitted")[1].get("prompts") or [])
    status, data = jcall(
        f"{BASE}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.seed": 12345, "3.steps": 8}, "batch": 2, "random_seeds": []},
    )
    run_id = data.get("run_id") or ""
    for _ in range(40):
        _, detail = jcall(f"{BASE}/workbench/api/runs/{run_id}")
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    seeds = [((p.get("3") or {}).get("inputs") or {}).get("seed") for p in (jcall(f"{BASE}/__submitted")[1].get("prompts") or [])[before:]]
    check("seed: random_seeds=[] 时显式等于默认值的种子保持固定", seeds == [12345, 12345], str(seeds))

    # random_seeds 标出的种子必须每张随机且不重复
    before = len(jcall(f"{BASE}/__submitted")[1].get("prompts") or [])
    status, data = jcall(
        f"{BASE}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.seed": 12345, "3.steps": 8}, "batch": 2, "random_seeds": ["3.seed"]},
    )
    run_id = data.get("run_id") or ""
    for _ in range(40):
        _, detail = jcall(f"{BASE}/workbench/api/runs/{run_id}")
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    seeds = [((p.get("3") or {}).get("inputs") or {}).get("seed") for p in (jcall(f"{BASE}/__submitted")[1].get("prompts") or [])[before:]]
    check("seed: random_seeds 指定项自动换且不重复", len(seeds) == 2 and len(set(seeds)) == 2 and 12345 not in seeds, str(seeds))

    # ---- 账户体系（走 8190 门口，才会真正过闸门） ----
    initial_admin_password = ADMIN_PASSWORD
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": initial_admin_password}
    )
    admin_session = session_of(headers)
    check("account: 管理员初始密码首次登录", status == 200 and bool(admin_session), f"{status} {raw[:80]}")
    admin_h = {"Cookie": f"wb_session={admin_session}"}

    status, data = jcall(f"{EXT}/workbench/api/me", headers=admin_h)
    check(
        "account: me 返回账户并要求设置新密码",
        status == 200
        and (data.get("account") or {}).get("username") == "admin"
        and data.get("admin") is True
        and data.get("password_change_required") is True,
        str(data)[:160],
    )
    status, data = jcall(f"{EXT}/workbench/api/accounts", headers=admin_h)
    check(
        "account: 未改初始密码前其它管理接口被拒",
        status == 403 and data.get("code") == "password_change_required",
        f"{status} {str(data)[:120]}",
    )

    # 初始密码是一次性凭据：首次登录后立即失效，明文文件必须被清理。
    status_old, _ = jcall(
        f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": initial_admin_password}
    )
    check("account: 初始密码只能使用一次（再次登录 401）", status_old == 401, str(status_old))
    check(
        "account: 首次登录后删除明文初始密码文件",
        not os.path.exists(os.path.join(HOME, "user", "workbench", "admin-initial-password.txt")),
    )
    new_admin_password = "selftest-admin-new-9876"
    status, data = jcall(
        f"{EXT}/workbench/api/me/password", "POST", {"password": new_admin_password}, headers=admin_h
    )
    check("account: 首次登录后自行设置新密码", status == 200 and data.get("ok"), f"{status} {data}")
    status, data = jcall(f"{EXT}/workbench/api/me", headers=admin_h)
    check(
        "account: 设置新密码后标记清除",
        status == 200 and data.get("password_change_required") is False,
        str(data)[:120],
    )
    status, data = jcall(f"{EXT}/workbench/api/accounts", headers=admin_h)
    check("account: 管理员能列账户", status == 200 and len(data.get("accounts") or []) >= 1)
    admin_id = next(
        (item.get("id") for item in data.get("accounts") or [] if item.get("username") == "admin"), ""
    )
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": new_admin_password}
    )
    admin_session = session_of(headers)
    check("account: 新密码重新登录成功", status == 200 and bool(admin_session), f"{status} {raw[:80]}")
    ADMIN_PASSWORD = new_admin_password
    admin_h = {"Cookie": f"wb_session={admin_session}"}

    # ---- 任意工作流发布：图片参数识别/空白化、能力字段、保存默认值不烘焙提示词与参考图 ----
    custom_prompt = {
        "1": {"class_type": "LoadImage", "inputs": {"image": "sample.png", "image_1": "slides.jpg"}},
        "2": {"class_type": "CLIPTextEncode", "inputs": {"prompt": "baked prompt"}},
        "3": {"class_type": "KSampler", "inputs": {"steps": 8}},
    }
    custom_manifest = {
        "version": 1,
        "params": [
            {"key": "1.image", "node": "1", "input": "image", "label": "参考图", "type": "select",
             "default": "sample.png", "options": ["sample.png", "other.jpg"]},
            {"key": "1.image_1", "node": "1", "input": "image_1", "label": "第二张参考图", "type": "select",
             "default": "slides.jpg", "options": []},
            {"key": "2.prompt", "node": "2", "input": "prompt", "label": "正向提示词", "type": "text",
             "default": "baked prompt"},
            {"key": "3.steps", "node": "3", "input": "steps", "label": "步数", "type": "number",
             "default": 8, "min": 1, "max": 100, "step": 1},
        ],
    }
    status, bad_publish = jcall(
        f"{EXT}/workbench/api/publish",
        "POST",
        {"name": "坏参数", "prompt": custom_prompt,
         "manifest": {"params": [{"key": ["bad"], "node": "3", "input": "steps", "type": "number"}]}},
        headers=admin_h,
    )
    check("template: 发布拒绝非字符串/重复 key 的坏参数清单", status == 400, f"{status} {str(bad_publish)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/publish",
        "POST",
        {"name": "任意图生图测试", "prompt": custom_prompt, "manifest": custom_manifest, "source": "file:custom-i2i.json"},
        headers=admin_h,
    )
    custom_tid = data.get("id") or ""
    check(
        "template: 管理员发布任意图生图工作流成功",
        status == 200 and bool(custom_tid) and data.get("params") == 4,
        f"{status} {str(data)[:160]}",
    )
    status, listed = jcall(f"{EXT}/workbench/api/templates", headers=admin_h)
    listed_custom = next((item for item in listed.get("templates") or [] if item.get("id") == custom_tid), None)
    check(
        "template: 列表按 manifest 能力返回 has_image / has_text",
        status == 200 and listed_custom is not None
        and listed_custom.get("has_image") is True and listed_custom.get("has_text") is True,
        f"{status} {str(listed_custom)[:180]}",
    )
    status, detail = jcall(f"{EXT}/workbench/api/templates/{custom_tid}", headers=admin_h)
    custom_detail = detail.get("template") or {}
    custom_params = {p.get("key"): p for p in (custom_detail.get("manifest") or {}).get("params") or []}
    with sqlite3.connect(DB) as conn:
        custom_prompt_row = json.loads(
            conn.execute("SELECT prompt_json FROM templates WHERE id=?", (custom_tid,)).fetchone()[0]
        )
    check(
        "template: 发布时把图片下拉升级为 image 并清空提示词/参考图默认值",
        status == 200
        and (custom_params.get("1.image") or {}).get("type") == "image"
        and (custom_params.get("1.image") or {}).get("default") == ""
        and (custom_params.get("1.image_1") or {}).get("type") == "image"
        and (custom_params.get("1.image_1") or {}).get("default") == ""
        and (custom_params.get("2.prompt") or {}).get("default") == ""
        and (custom_prompt_row.get("1", {}).get("inputs") or {}).get("image") == ""
        and (custom_prompt_row.get("1", {}).get("inputs") or {}).get("image_1") == ""
        and (custom_prompt_row.get("2", {}).get("inputs") or {}).get("prompt") == "",
        f"{status} {str(custom_params)[:280]} prompt={str(custom_prompt_row)[:160]}",
    )
    check(
        "template: 发布保留数值参数的 min/max/step",
        (custom_params.get("3.steps") or {}).get("min") == 1
        and (custom_params.get("3.steps") or {}).get("max") == 100
        and (custom_params.get("3.steps") or {}).get("step") == 1,
        str(custom_params.get("3.steps")),
    )
    note_prompt = {"1": {"class_type": "KSampler", "inputs": {"sampler_name": "euler"}}}
    note_manifest = {
        "version": 1,
        "params": [
            {"key": "1.sampler_name", "node": "1", "input": "sampler_name", "label": "采样器",
             "type": "select", "default": "euler", "options": ["euler", "dpmpp_2m"],
             "option_notes": {"euler": "欧拉采样器", "dpmpp_2m": "DPM++ 2M 采样器",
                               "ghost": "不存在的选项", "": "空键", "bad": 123}},
        ],
    }
    status_notes, data_notes = jcall(
        f"{EXT}/workbench/api/publish",
        "POST",
        {"name": "选项释义测试", "prompt": note_prompt, "manifest": note_manifest, "source": "file:notes-test.json"},
        headers=admin_h,
    )
    note_tid = data_notes.get("id") or ""
    status_note_detail, note_detail = jcall(f"{EXT}/workbench/api/templates/{note_tid}", headers=admin_h)
    note_params = ((note_detail.get("template") or {}).get("manifest") or {}).get("params") or []
    note_notes = (note_params[0].get("option_notes") if note_params else None) or {}
    check(
        "template: 发布保留 select 选项中文释义并清洗无效项",
        status_notes == 200 and status_note_detail == 200
        and note_notes == {"euler": "欧拉采样器", "dpmpp_2m": "DPM++ 2M 采样器"},
        f"{status_notes} {status_note_detail} {str(note_notes)[:160]}",
    )
    # 通用选项释义目录：任意工作流的 select 选项命中 lora_notes.json 即自动带中文释义
    catalog_path = os.path.join(HOME, "user", "workbench", "lora_notes.json")
    old_catalog = None
    if os.path.exists(catalog_path):
        try:
            old_catalog = open(catalog_path, "rb").read()
        except OSError:
            old_catalog = None
    try:
        os.makedirs(os.path.dirname(catalog_path), exist_ok=True)
        with open(catalog_path, "w", encoding="utf-8") as handle:
            json.dump(
                {"catalog_test_a.safetensors": "测试人物 A", "catalog_test_b.safetensors": "测试人物 B"},
                handle,
                ensure_ascii=False,
            )
        catalog_prompt = {"1": {"class_type": "LoraLoaderModelOnly", "inputs": {"lora_name": "catalog_test_a.safetensors"}}}
        catalog_manifest = {
            "version": 1,
            "params": [
                {"key": "1.lora_name", "node": "1", "input": "lora_name", "label": "LoRA 选择",
                 "type": "select", "default": "catalog_test_a.safetensors",
                 "options": ["catalog_test_a.safetensors", "catalog_test_b.safetensors"]},
            ],
        }
        status_cat, data_cat = jcall(
            f"{EXT}/workbench/api/publish",
            "POST",
            {"name": "通用释义目录测试", "prompt": catalog_prompt, "manifest": catalog_manifest, "source": "file:catalog-test.json"},
            headers=admin_h,
        )
        catalog_tid = data_cat.get("id") or ""
        status_cat_detail, catalog_detail = jcall(f"{EXT}/workbench/api/templates/{catalog_tid}", headers=admin_h)
        catalog_params = ((catalog_detail.get("template") or {}).get("manifest") or {}).get("params") or []
        catalog_notes = (catalog_params[0].get("option_notes") if catalog_params else None) or {}
        check(
            "template: 任意工作流 select 选项自动从 lora_notes.json 补齐中文释义",
            status_cat == 200 and status_cat_detail == 200
            and catalog_notes == {"catalog_test_a.safetensors": "测试人物 A", "catalog_test_b.safetensors": "测试人物 B"},
            f"{status_cat} {status_cat_detail} {str(catalog_notes)[:160]}",
        )
    finally:
        try:
            if old_catalog is None:
                os.remove(catalog_path)
            else:
                open(catalog_path, "wb").write(old_catalog)
        except OSError:
            pass
    # 正向/反向提示词标签要能穿透任意条件处理节点（如 CustomConditioningRebalance + ZeroOut 同时接同一文本框）
    label_prompt = {
        "1": {"class_type": "CLIPTextEncode", "inputs": {"text": "hello"}},
        "2": {"class_type": "ConditioningZeroOut", "inputs": {"conditioning": ["1", 0]}},
        "3": {"class_type": "CustomConditioningRebalance", "inputs": {"conditioning": ["1", 0]}},
        "4": {"class_type": "KSampler", "inputs": {"positive": ["3", 0], "negative": ["2", 0]}},
    }
    label_manifest = {
        "version": 1,
        "params": [{"key": "1.text", "node": "1", "input": "text", "label": "提示词", "type": "text"}],
    }
    status_label, data_label = jcall(
        f"{EXT}/workbench/api/publish",
        "POST",
        {"name": "提示词标签归一测试", "prompt": label_prompt, "manifest": label_manifest, "source": "file:label-test.json"},
        headers=admin_h,
    )
    label_tid = data_label.get("id") or ""
    status_label_detail, label_detail = jcall(f"{EXT}/workbench/api/templates/{label_tid}", headers=admin_h)
    label_params = ((label_detail.get("template") or {}).get("manifest") or {}).get("params") or []
    label_text = (label_params[0].get("label") if label_params else "")
    check(
        "template: 正反向提示词标签溯源兼容任意条件处理节点",
        status_label == 200 and status_label_detail == 200 and label_text == "正向提示词",
        f"{status_label} {status_label_detail} {label_text}",
    )
    status_collect, list_collect = jcall(f"{EXT}/workbench/api/templates", headers=admin_h)
    check(
        "template: 新发布模板在列表可见",
        status_collect == 200 and any(
            item.get("id") == custom_tid for item in list_collect.get("templates") or []
        ),
        str(status_collect),
    )
    status_bad_list, bad_values = jcall(
        f"{EXT}/workbench/api/templates/{custom_tid}/values",
        "POST",
        {"values": {"3.steps": []}},
        headers=admin_h,
    )
    status_nan, nan_values = jcall(
        f"{EXT}/workbench/api/templates/{custom_tid}/values",
        "POST",
        {"values": {"3.steps": float("nan")}},
        headers=admin_h,
    )
    check(
        "template: 保存默认值拒绝非法数值而不是 500/写入 NaN",
        status_bad_list == 400 and status_nan == 400,
        f"{status_bad_list} {status_nan} {str(bad_values)[:100]} {str(nan_values)[:100]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/templates/{custom_tid}/values",
        "POST",
        {"values": {"1.image": "hack.png", "2.prompt": "saved prompt", "3.steps": 12}},
        headers=admin_h,
    )
    with sqlite3.connect(DB) as conn:
        row = conn.execute("SELECT prompt_json, manifest_json FROM templates WHERE id=?", (custom_tid,)).fetchone()
        saved_prompt = json.loads(row[0])
        saved_params = {p.get("key"): p for p in json.loads(row[1]).get("params") or []}
    check(
        "template: 保存默认值跳过提示词和参考图，只保存其它参数",
        status == 200 and data.get("updated") == 1
        and (saved_prompt.get("1", {}).get("inputs") or {}).get("image") == ""
        and (saved_prompt.get("2", {}).get("inputs") or {}).get("prompt") == ""
        and (saved_prompt.get("3", {}).get("inputs") or {}).get("steps") == 12
        and (saved_params.get("1.image") or {}).get("default") == ""
        and (saved_params.get("2.prompt") or {}).get("default") == ""
        and (saved_params.get("3.steps") or {}).get("default") == 12,
        f"{status} {str(data)[:120]} prompt={str(saved_prompt)[:160]} params={str(saved_params)[:160]}",
    )
    if custom_tid:
        with sqlite3.connect(DB) as conn:
            conn.execute(
                "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
                " VALUES(?,?,?,?,?,?,?,?,?,?)",
                ("custom-rename-run", custom_tid, "任意图生图测试", "{}", "done", "[]", time.time(), time.time(), "", ""),
            )
            conn.commit()
        status, data = jcall(
            f"{EXT}/workbench/api/templates/{custom_tid}",
            "PATCH",
            {"name": "任意图生图改名"},
            headers=admin_h,
        )
        with sqlite3.connect(DB) as conn:
            renamed_run = conn.execute(
                "SELECT template_name FROM runs WHERE id='custom-rename-run'"
            ).fetchone()
        check(
            "template: 重命名同步历史运行里的工作流显示名",
            status == 200 and renamed_run is not None and renamed_run[0] == "任意图生图改名",
            f"{status} {renamed_run}",
        )
        status_acc, data_acc = jcall(
            f"{EXT}/workbench/api/accounts",
            "POST",
            {"username": "custom_perm_user", "password": "custom1234", "role": "user", "templates": [custom_tid]},
            headers=admin_h,
        )
        custom_perm_id = (data_acc.get("account") or {}).get("id") or ""
        jcall(f"{EXT}/workbench/api/templates/{custom_tid}", "DELETE", headers=admin_h)
        with sqlite3.connect(DB) as conn:
            after_delete_perm = conn.execute(
                "SELECT templates FROM accounts WHERE id=?", (custom_perm_id,)
            ).fetchone()
            conn.execute("DELETE FROM runs WHERE id='custom-rename-run'")
            conn.commit()
        check(
            "template: 删除模板时清理账号权限里的遗留 id",
            status_acc == 200 and custom_perm_id and after_delete_perm is not None
            and json.loads(after_delete_perm[0] or "[]") == [],
            f"{status_acc} {after_delete_perm}",
        )
        if custom_perm_id:
            jcall(f"{EXT}/workbench/api/accounts/{custom_perm_id}", "DELETE", headers=admin_h)

    # 备份恢复同样校验模板参数，坏 manifest 跳过而不是导入零参数模板
    status, data = jcall(
        f"{EXT}/workbench/api/backup",
        "POST",
        {
            "version": 4,
            "templates": [{
                "id": "bad-restore-tpl",
                "name": "坏恢复模板",
                "prompt": {"1": {"class_type": "LoadImage", "inputs": {"image": "x.png"}}},
                "manifest": {"version": 1, "params": []},
            }],
            "prompts": [],
            "favorites": [],
            "packs": [],
        },
        headers=admin_h,
    )
    with sqlite3.connect(DB) as conn:
        bad_restore_row = conn.execute(
            "SELECT id FROM templates WHERE id='bad-restore-tpl'"
        ).fetchone()
    check(
        "backup: 恢复拒绝无参数/坏 manifest 的模板",
        status == 200 and data.get("skipped", 0) >= 1 and bad_restore_row is None,
        f"{status} skipped={data.get('skipped')} row={bad_restore_row}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "alice", "password": "alice123", "role": "user", "templates": ["tpl1"]},
        headers=admin_h,
    )
    alice_id = (data.get("account") or {}).get("id") or ""
    check("account: 新建普通账户", status == 200 and bool(alice_id), str(data)[:100])
    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "bad_tpl_user", "password": "bad12345", "role": "user", "templates": "tpl1"},
        headers=admin_h,
    )
    check(
        "account: templates 非数组时拒绝而不是静默授予全部模板",
        status == 400 and data.get("ok") is False,
        f"{status} {str(data)[:120]}",
    )

    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "alice", "password": "alice123"}
    )
    alice_session = session_of(headers)
    alice_h = {"Cookie": f"wb_session={alice_session}"}
    check("account: 普通账户登录", status == 200 and bool(alice_session))
    status, data = jcall(f"{EXT}/workbench/api/me", headers=alice_h)
    check(
        "account: 普通账户不是管理员",
        status == 200
        and data.get("admin") is False
        and (data.get("account") or {}).get("username") == "alice",
    )
    status, data = jcall(f"{EXT}/workbench/api/accounts", headers=alice_h)
    check("account: 普通账户进不了账户接口", status == 403, str(status))
    status, data = jcall(f"{EXT}/workbench/api/templates", headers=alice_h)
    check("account: 模板按账户授权过滤", status == 200 and len(data.get("templates") or []) == 1, str(len(data.get("templates") or [])))

    status, _ = jcall(f"{EXT}/workbench/api/login", "POST", {"username": "alice", "password": "wrong"})
    check("account: 密码错误 401", status == 401, str(status))

    status, data = jcall(
        f"{EXT}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.steps": 8}, "batch": 1},
        headers=alice_h,
    )
    alice_run = data.get("run_id") or ""
    detail = {}
    for _ in range(40):
        status, detail = jcall(f"{EXT}/workbench/api/runs/{alice_run}", headers=alice_h)
        if (detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    check("account: 普通账户能给自己生成", status == 200 and (detail.get("run") or {}).get("status") == "done", str(status))
    with sqlite3.connect(DB) as conn:
        owner = conn.execute("SELECT owner FROM runs WHERE id=?", (alice_run,)).fetchone()[0]
    check("account: 出图归属 acct:id", owner == f"acct:{alice_id}", str(owner))

    # 普通账号允许固定随机种子（只锁非种子参数），固定值必须按用户提交的原样下发
    before_guest_seed = len(jcall(f"{BASE}/__submitted")[1].get("prompts") or [])
    status, data = jcall(
        f"{EXT}/workbench/api/generate",
        "POST",
        {"template_id": "tpl1", "params": {"3.seed": 424242, "3.steps": 8}, "batch": 1, "random_seeds": []},
        headers=alice_h,
    )
    guest_seed_run = data.get("run_id") or ""
    for _ in range(40):
        _, guest_seed_detail = jcall(f"{EXT}/workbench/api/runs/{guest_seed_run}", headers=alice_h)
        if (guest_seed_detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    guest_seed_prompts = (jcall(f"{BASE}/__submitted")[1].get("prompts") or [])[before_guest_seed:]
    guest_seed = (guest_seed_prompts[0].get("3") or {}).get("inputs", {}).get("seed") if guest_seed_prompts else None
    check(
        "account: 普通账号固定种子按提交值生效且非种子参数仍锁定",
        status == 200 and guest_seed == 424242
        and len(guest_seed_prompts) == 1
        and (guest_seed_prompts[0].get("3") or {}).get("inputs", {}).get("steps") == 8,
        f"{status} seed={guest_seed} prompts={str(guest_seed_prompts)[:160]}",
    )

    status, data = jcall(f"{EXT}/workbench/api/gallery?limit=20", headers=admin_h)
    check("account: 管理员能看到所有图", any(row.get("id") in (alice_run, guest_seed_run) for row in data.get("runs") or []))

    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "bob", "password": "bob12345", "role": "user", "templates": []},
        headers=admin_h,
    )
    status, raw, headers = call_full(f"{EXT}/workbench/api/login", "POST", {"username": "bob", "password": "bob12345"})
    bob_h = {"Cookie": f"wb_session={session_of(headers)}"}
    status, data = jcall(f"{EXT}/workbench/api/gallery?limit=20", headers=bob_h)
    check("account: 别的账户看不到 alice 的图", all(row.get("id") not in (alice_run, guest_seed_run) for row in data.get("runs") or []))
    status, data = jcall(f"{EXT}/workbench/api/runs/{alice_run}", headers=bob_h)
    check("account: 越权读别人的 run 403", status == 403, str(status))

    # ---- 管理员降级为普通账号且未指定 templates：不能继续 NULL=全部模板 ----
    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "demote1", "password": "demote123", "role": "admin"},
        headers=admin_h,
    )
    demote_id = (data.get("account") or {}).get("id") or ""
    status, data = jcall(
        f"{EXT}/workbench/api/accounts/{demote_id}", "PATCH", {"role": "user"}, headers=admin_h
    )
    demote_account = data.get("account") or {}
    check(
        "account: 管理员降级未给模板时收紧为空集",
        status == 200 and demote_id and demote_account.get("role") == "user" and demote_account.get("templates") == [],
        f"{status} {demote_account}",
    )
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "demote1", "password": "demote123"}
    )
    demote_h = {"Cookie": f"wb_session={session_of(headers)}"}
    status, data = jcall(f"{EXT}/workbench/api/templates", headers=demote_h)
    check(
        "account: 降级后普通账号看不到未授权模板",
        status == 200 and (data.get("templates") or []) == [],
        f"{status} {data.get('templates')}",
    )
    jcall(f"{EXT}/workbench/api/accounts/{demote_id}", "DELETE", headers=admin_h)

    # 损坏的 templates 字段必须按空集处理（fail closed），不能因为解析失败变成全部模板
    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "corrupt_tpl", "password": "corrupt123", "role": "user", "templates": []},
        headers=admin_h,
    )
    corrupt_id = (data.get("account") or {}).get("id") or ""
    with sqlite3.connect(DB) as conn:
        conn.execute("UPDATE accounts SET templates='{bad' WHERE id=?", (corrupt_id,))
        conn.commit()
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "corrupt_tpl", "password": "corrupt123"}
    )
    corrupt_h = {"Cookie": f"wb_session={session_of(headers)}"}
    status_tpl, data_tpl = jcall(f"{EXT}/workbench/api/templates", headers=corrupt_h)
    check(
        "account: 损坏的 templates 记录按空权限处理",
        bool(corrupt_id) and status_tpl == 200 and (data_tpl.get("templates") or []) == [],
        f"{status_tpl} {data_tpl.get('templates')}",
    )
    jcall(f"{EXT}/workbench/api/accounts/{corrupt_id}", "DELETE", headers=admin_h)

    # ---- 提示词库：正/反向、共享、按 owner 的改删权限 ----
    with sqlite3.connect(DB) as conn:
        prompt_columns = {row[1] for row in conn.execute("PRAGMA table_info(prompts)")}
    check(
        "prompts: 迁移出 kind/shared/updated_at",
        {"kind", "shared", "updated_at"} <= prompt_columns,
        str(sorted(prompt_columns)),
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "lowres, bad hands, watermark", "label": "通用反向", "kind": "negative", "shared": True},
        headers=admin_h,
    )
    admin_neg = data.get("prompt") or {}
    check(
        "prompts: 管理员建反向共享提示词",
        status in (200, 201) and admin_neg.get("kind") == "negative" and admin_neg.get("shared") is True,
        f"{status} {str(data)[:120]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "masterpiece, best quality", "label": "管理员私有正向", "kind": "positive", "shared": False},
        headers=admin_h,
    )
    admin_pos = data.get("prompt") or {}
    check(
        "prompts: 管理员建正向不共享提示词",
        status in (200, 201) and admin_pos.get("kind") == "positive" and admin_pos.get("shared") is False,
        f"{status} {str(data)[:120]}",
    )
    check(
        "prompts: 管理员建正向只返回分类片段",
        status in (200, 201) and admin_pos.get("kind") == "positive"
        and admin_pos.get("shared") is False
        and admin_pos.get("category") in {
            "character", "clothing", "pose", "action", "expression",
            "scene", "camera", "lighting", "style",
        },
        f"{status} {str(data)[:120]}",
    )
    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    category_keys = {row.get("key") for row in data.get("categories") or []}
    check(
        "prompts: 分类列表已移除其他",
        status == 200 and len(category_keys) == 9 and "other" not in category_keys,
        str(sorted(category_keys)),
    )

    class_text = (
        "25岁女性，黑色长发，身穿白色衬衫，自然站立，手持手机，微笑，"
        "室内卧室，50mm镜头，柔和自然光，照片级写实摄影"
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": class_text, "label": "分类测试", "kind": "positive", "shared": False},
        headers=admin_h,
    )
    class_first = data.get("prompt") or {}
    class_id = class_first.get("id") or ""
    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    positives_list = data.get("prompts") or []
    class_parts = [
        row for row in positives_list
        if (row.get("label") or "").startswith("分类测试 · ")
    ]
    class_keys = {row.get("category") for row in class_parts}
    check(
        "prompts: 正向自动拆成多分类片段",
        status == 200
        and class_first.get("kind") == "positive"
        and {
            "character", "clothing", "pose", "action", "expression",
            "scene", "camera", "lighting", "style",
        } <= class_keys,
        str(sorted(class_keys)),
    )
    check(
        "prompts: 正向只保留分类片段无完整原文",
        bool(positives_list)
        and all(
            row.get("kind") == "positive"
            and row.get("category") in {
                "character", "clothing", "pose", "action", "expression",
                "scene", "camera", "lighting", "style",
            }
            and (row.get("parent_id") or "") == ""
            for row in positives_list
        ),
        str([(row.get("category"), row.get("label")) for row in positives_list[:3]]),
    )
    check(
        "prompts: 分类片段继承正向与标签",
        bool(class_parts)
        and all(
            row.get("kind") == "positive"
            and row.get("category_label")
            and "分类测试" in (row.get("label") or "")
            for row in class_parts
        ),
        str(class_parts[:2])[:200],
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {
            "text": "反推分类保存测试",
            "label": "反推分类",
            "kind": "positive",
            "template": "图片反推",
            "categories": [
                {"key": "character", "text": "一位银白长发的年轻女性，蓝眼睛，神情自信"},
                {"key": "camera", "text": "仰视低机位全身构图，主体位于画面中央"},
                {"key": "style", "text": "写实摄影质感，光影细腻"},
            ],
        },
        headers=admin_h,
    )
    status2, data2 = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    reverse_parts = [
        row for row in (data2.get("prompts") or [])
        if (row.get("label") or "").startswith("反推分类 · ")
    ]
    reverse_by_key = {row.get("category"): row for row in reverse_parts}
    check(
        "prompts: 图片反推按九大分类直接入库且不重分类",
        status == 201
        and int(data.get("saved") or 0) == 3
        and set(reverse_by_key) == {"character", "camera", "style"}
        and reverse_by_key.get("character", {}).get("text") == "一位银白长发的年轻女性，蓝眼睛，神情自信"
        and all(row.get("template") == "图片反推" for row in reverse_parts),
        f"{status} {str(data)[:160]} {sorted(reverse_by_key)}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {
            "text": "后膝在画面右下方贴地，手持透明玻璃杯，画面无文字无水印，3:4竖幅人物占画面约65%",
            "label": "真实样本规则",
            "kind": "positive",
            "shared": False,
        },
        headers=admin_h,
    )
    status2, data2 = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    rule_parts = [
        row for row in (data2.get("prompts") or [])
        if (row.get("label") or "").startswith("真实样本规则 · ")
    ]
    rule_keys = {row.get("category") for row in rule_parts}
    check(
        "prompts: 真实帖子常见维度增强规则生效",
        status == 201 and {"pose", "action", "camera", "style"} <= rule_keys,
        f"{status} {sorted(rule_keys)}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts/{class_id}",
        "PATCH",
        {
            "text": "一位男性，穿黑色外套，身体微侧，手持雨伞，表情平静，室内客厅，广角镜头，柔光照亮面部，电影感写实摄影",
            "label": "重分类测试",
        },
        headers=admin_h,
    )
    status2, data2 = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    class_parts2 = [
        row for row in (data2.get("prompts") or [])
        if (row.get("label") or "").startswith("重分类测试 · ")
    ]
    class_keys2 = {row.get("category") for row in class_parts2}
    check(
        "prompts: 修改正向正文后重新分类",
        status == 200 and bool(class_parts2)
        and {
            "character", "clothing", "pose", "action", "expression",
            "scene", "camera", "lighting", "style",
        } <= class_keys2,
        str(sorted(class_keys2)),
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "低清晰度，多余手指，模糊，水印", "label": "分类测试反向", "kind": "negative"},
        headers=admin_h,
    )
    class_neg = data.get("prompt") or {}
    status2, data2 = jcall(f"{EXT}/workbench/api/prompts?kind=negative", headers=admin_h)
    status3, data3 = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    neg_split_parts = [
        row for row in (data3.get("prompts") or [])
        if (row.get("label") or "").startswith("分类测试反向")
    ]
    check(
        "prompts: 反向提示词不拆分分类",
        status in (200, 201)
        and class_neg.get("category") == ""
        and data2.get("categories")
        and not neg_split_parts,
        str(class_neg)[:160],
    )

    jcall(f"{EXT}/workbench/api/prompts/{class_id}", "DELETE", headers=admin_h)
    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    remaining_ids = {row.get("id") for row in (data.get("prompts") or [])}
    check(
        "prompts: 删除单个分类片段不影响其他片段",
        class_id not in remaining_ids and bool(class_parts2),
        str(len(class_parts2)),
    )

    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=negative", headers=admin_h)
    negatives = data.get("prompts") or []
    check(
        "prompts: kind=negative 只返回反向",
        status == 200 and negatives and all(row.get("kind") == "negative" for row in negatives),
        str([row.get("kind") for row in negatives][:8]),
    )
    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=admin_h)
    positives = data.get("prompts") or []
    check(
        "prompts: kind=positive 只返回正向",
        status == 200 and positives and all(row.get("kind") == "positive" for row in positives),
        str([row.get("kind") for row in positives][:8]),
    )
    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=all", headers=admin_h)
    all_ids = {row.get("id") for row in data.get("prompts") or []}
    check("prompts: kind=all 两类都在", status == 200 and {admin_neg.get("id"), admin_pos.get("id")} <= all_ids)

    status, data = jcall(f"{EXT}/workbench/api/prompts", headers=alice_h)
    alice_ids = {row.get("id") for row in data.get("prompts") or []}
    check("prompts: 普通账号能看到共享的", status == 200 and admin_neg.get("id") in alice_ids)
    check("prompts: 普通账号看不到别人不共享的", admin_pos.get("id") not in alice_ids)

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "alice 自己的反向词", "label": "alice-反向", "kind": "negative", "shared": True},
        headers=alice_h,
    )
    alice_prompt = data.get("prompt") or {}
    check(
        "prompts: 普通账号建的被强制不共享",
        status in (200, 201) and alice_prompt.get("shared") is False and alice_prompt.get("kind") == "negative",
        f"{status} {str(data)[:120]}",
    )

    status, data = jcall(f"{EXT}/workbench/api/prompts", headers=bob_h)
    bob_ids = {row.get("id") for row in data.get("prompts") or []}
    check("prompts: 别的账号看不到 alice 的提示词", alice_prompt.get("id") not in bob_ids)

    status, data = jcall(
        f"{EXT}/workbench/api/prompts/{alice_prompt.get('id')}",
        "PATCH",
        {"text": "alice 改过的白色衬衫", "kind": "positive"},
        headers=alice_h,
    )
    patched = data.get("prompt") or {}
    check(
        "prompts: 本人能 PATCH 文本和类型",
        status == 200 and patched.get("text") == "alice 改过的白色衬衫" and patched.get("kind") == "positive",
        f"{status} {str(data)[:120]}",
    )
    status, _ = jcall(
        f"{EXT}/workbench/api/prompts/{alice_prompt.get('id')}", "PATCH", {"text": "hack"}, headers=bob_h
    )
    check("prompts: 别人 PATCH 403", status == 403, str(status))
    status, _ = jcall(
        f"{EXT}/workbench/api/prompts/{alice_prompt.get('id')}", "PATCH", {"shared": True}, headers=alice_h
    )
    check("prompts: 普通账号不能设共享 403", status == 403, str(status))
    status, data = jcall(
        f"{EXT}/workbench/api/prompts/{alice_prompt.get('id')}",
        "PATCH",
        {"label": "管理员改的名字", "shared": False},
        headers=admin_h,
    )
    check(
        "prompts: 管理员能改任何人的",
        status == 200 and (data.get("prompt") or {}).get("label") == "管理员改的名字",
        f"{status} {str(data)[:120]}",
    )

    status, data = jcall(f"{EXT}/workbench/api/prompts", "POST", {"text": "老客户端存的白色衬衫"}, headers=admin_h)
    legacy = data.get("prompt") or {}
    check(
        "prompts: 旧客户端不带 kind/shared 默认正向且不共享",
        status in (200, 201) and legacy.get("kind") == "positive" and legacy.get("shared") is False
        and legacy.get("category") == "clothing",
        f"{status} {str(data)[:120]}",
    )

    # 本机管理员创建的提示词 owner 落库为 NULL：普通账号不能拿空 owner 匹配并改写它。
    status, data = jcall(f"{BASE}/workbench/api/prompts", "POST", {"text": "本机管理员私有的白色衬衫"})
    local_prompt_id = (data.get("prompt") or {}).get("id") or ""
    check(
        "prompts: 本机管理员默认不共享且 owner 为空",
        status in (200, 201) and bool(local_prompt_id) and (data.get("prompt") or {}).get("shared") is False,
        f"{status} {str(data)[:120]}",
    )
    status, _ = jcall(
        f"{EXT}/workbench/api/prompts/{local_prompt_id}",
        "PATCH",
        {"text": "越权修改"},
        headers=alice_h,
    )
    check("prompts: 普通账号不能改本机管理员 NULL-owner 提示词", status == 403, str(status))

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "alice 第二条黑色长发", "label": "alice-2"},
        headers=alice_h,
    )
    alice_second = data.get("prompt") or {}
    status, _ = jcall(f"{EXT}/workbench/api/prompts/{alice_second.get('id')}", "DELETE", headers=bob_h)
    check("prompts: 别人 DELETE 404", status == 404, str(status))
    status, _ = jcall(f"{EXT}/workbench/api/prompts/{alice_prompt.get('id')}", "DELETE", headers=alice_h)
    check("prompts: 本人 DELETE 200", status == 200, str(status))
    status, _ = jcall(f"{EXT}/workbench/api/prompts/{alice_second.get('id')}", "DELETE", headers=admin_h)
    check("prompts: 管理员能删任何人的", status == 200, str(status))
    status, _ = jcall(f"{EXT}/workbench/api/prompts/{alice_second.get('id')}", "DELETE", headers=alice_h)
    check("prompts: 删过的再删 404", status == 404, str(status))

    # ---- 提示词库批量操作：开启共享 / 禁用 / 启用 / 删除 ----
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "bulk-probe-a lowres blurry", "label": "批量A", "kind": "negative"},
        headers=admin_h,
    )
    bulk_a = (data.get("prompt") or {}).get("id") or ""
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "bulk-probe-b bad hands extra fingers", "label": "批量B", "kind": "negative"},
        headers=admin_h,
    )
    bulk_b = (data.get("prompt") or {}).get("id") or ""
    check("prompts: 批量测试条目创建成功", bool(bulk_a) and bool(bulk_b))
    status, data = jcall(
        f"{EXT}/workbench/api/prompts/bulk", "POST",
        {"action": "share", "ids": [bulk_a, bulk_b]},
        headers=admin_h,
    )
    check(
        "prompts: 批量开启共享",
        status == 200 and data.get("updated") == 2 and data.get("skipped") == 0,
        f"{status} {data}",
    )
    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=negative", headers=admin_h)
    bulk_rows = {row.get("id"): row for row in (data.get("prompts") or []) if row.get("id") in {bulk_a, bulk_b}}
    check(
        "prompts: 批量共享后条目均为 shared",
        len(bulk_rows) == 2 and all(row.get("shared") for row in bulk_rows.values()),
        str(bulk_rows)[:200],
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompts/bulk", "POST",
        {"action": "disable", "ids": [bulk_a, bulk_b]},
        headers=admin_h,
    )
    status2, data2 = jcall(f"{EXT}/workbench/api/prompts?kind=negative", headers=admin_h)
    bulk_rows = {row.get("id"): row for row in (data2.get("prompts") or []) if row.get("id") in {bulk_a, bulk_b}}
    check(
        "prompts: 批量禁用",
        status == 200 and data.get("updated") == 2
        and len(bulk_rows) == 2 and all(row.get("disabled") for row in bulk_rows.values()),
        f"{status} {data} {str(bulk_rows)[:120]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompts/bulk", "POST",
        {"action": "enable", "ids": [bulk_a, bulk_b]},
        headers=admin_h,
    )
    status3, data3 = jcall(
        f"{EXT}/workbench/api/prompts/bulk", "POST",
        {"action": "share", "ids": [bulk_a]},
        headers=alice_h,
    )
    check(
        "prompts: 普通账号批量共享被拒 403",
        status3 == 403 and data3.get("ok") is False,
        f"{status3} {data3}",
    )
    status4, data4 = jcall(
        f"{EXT}/workbench/api/prompts/bulk", "POST",
        {"action": "delete", "ids": [bulk_a, bulk_b]},
        headers=admin_h,
    )
    status5, data5 = jcall(f"{EXT}/workbench/api/prompts?kind=negative", headers=admin_h)
    remaining_ids = {row.get("id") for row in (data5.get("prompts") or [])}
    check(
        "prompts: 批量启用后批量删除",
        status == 200 and data.get("updated") == 2
        and status4 == 200 and data4.get("updated") == 2
        and bulk_a not in remaining_ids and bulk_b not in remaining_ids,
        f"{status} {data} {status4} {data4}",
    )

    # ---- 提示词自动查重 / 去重 ----
    probe_neg = "selftest-dedupe-probe blurry edges"
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": probe_neg, "label": "查重A", "kind": "negative"},
        headers=admin_h,
    )
    dedupe_neg_id = (data.get("prompt") or {}).get("id") or ""
    check(
        "prompts: 新建唯一反向提示词正常保存",
        status == 201 and bool(dedupe_neg_id) and data.get("saved") == 1
        and data.get("skipped") == 0 and data.get("duplicate") is False,
        f"{status} {str(data)[:120]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "  SELFTEST-DEDUPE-PROBE，Blurry   edges!! ", "label": "查重A重复", "kind": "negative"},
        headers=admin_h,
    )
    check(
        "prompts: 规范化后重复的反向提示词自动跳过",
        status == 200 and data.get("saved") == 0 and data.get("skipped") == 1
        and data.get("duplicate") is True and data.get("id") == dedupe_neg_id,
        f"{status} {str(data)[:140]}",
    )

    split_probe = "查重测试独有角色，穿查重测试独有外套，站在查重测试独有场景"
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": split_probe, "label": "分段查重", "kind": "positive"},
        headers=admin_h,
    )
    split_saved = int(data.get("saved") or 0)
    status2, data2 = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": split_probe, "label": "分段查重重复", "kind": "positive"},
        headers=admin_h,
    )
    check(
        "prompts: 正向拆分的重复片段全部跳过",
        status == 201 and split_saved > 0 and status2 == 200
        and data2.get("saved") == 0 and data2.get("skipped") == split_saved
        and data2.get("duplicate") is True,
        f"{status}/{split_saved} {status2} {str(data2)[:120]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "selftest-dedupe-update-target", "label": "查重B", "kind": "negative"},
        headers=admin_h,
    )
    update_probe_id = (data.get("prompt") or {}).get("id") or ""
    status, data = jcall(
        f"{EXT}/workbench/api/prompts/{update_probe_id}", "PATCH",
        {"text": probe_neg},
        headers=admin_h,
    )
    check(
        "prompts: 修改成重复正文返回 409",
        status == 409 and data.get("code") == "duplicate" and data.get("existing_id") == dedupe_neg_id,
        f"{status} {str(data)[:140]}",
    )

    private_probe = "selftest-private-scope-dedupe"
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": private_probe, "label": "私有查重范围", "kind": "negative", "shared": False},
        headers=admin_h,
    )
    admin_private_id = (data.get("prompt") or {}).get("id") or ""
    status2, data2 = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": private_probe, "label": "bob 同名私有", "kind": "negative"},
        headers=bob_h,
    )
    bob_private_id = (data2.get("prompt") or {}).get("id") or ""
    check(
        "prompts: 查重只比较当前账号可见范围",
        status == 201 and status2 == 201 and data2.get("saved") == 1
        and data2.get("duplicate") is False,
        f"{status} {status2} {str(data2)[:120]}",
    )
    status3, data3 = jcall(
        f"{EXT}/workbench/api/prompts/dedupe", "POST", {}, headers=admin_h
    )
    status4, data4 = jcall(
        f"{EXT}/workbench/api/prompts?kind=all", "GET", headers=admin_h
    )
    remaining_ids = {item.get("id") for item in data4.get("prompts") or []}
    check(
        "prompts: 管理员全局去重不能删掉不同 owner 作用域的私有同文词",
        status3 == 200 and status4 == 200
        and admin_private_id in remaining_ids and bob_private_id in remaining_ids,
        f"{status3} {admin_private_id} {bob_private_id} remaining={admin_private_id in remaining_ids}/{bob_private_id in remaining_ids}",
    )
    status5, data5 = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": private_probe, "label": "共享同文", "kind": "negative", "shared": True},
        headers=admin_h,
    )
    shared_probe_id = (data5.get("prompt") or {}).get("id") or ""
    check(
        "prompts: 共享与私有作用域同文可共存（不被其他账号私有词挡住）",
        status5 == 201 and bool(shared_probe_id) and data5.get("saved") == 1
        and data5.get("duplicate") is False,
        f"{status5} {str(data5)[:140]}",
    )
    status6, data6 = jcall(
        f"{EXT}/workbench/api/prompts?kind=negative", headers=alice_h
    )
    shared_public = next(
        (row for row in data6.get("prompts") or [] if row.get("id") == shared_probe_id), None
    )
    own_public_can = data5.get("prompt", {}).get("can_manage")
    check(
        "prompts: 共享词对普通账号返回不可管理，管理员返回可管理",
        shared_public is not None and shared_public.get("can_manage") is False
        and own_public_can is True,
        f"{shared_public} {own_public_can}",
    )

    # ---- 移除「其他」分类：无法归类片段不入库、不全部分类时报错 ----
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "selftest无其他片段微笑。紫霞踏步机", "label": "小黑盒混排测试", "kind": "positive", "template": "小黑盒"},
        headers=admin_h,
    )
    mixed_prompt = data.get("prompt") or {}
    check(
        "prompts: 小黑盒入库只保存已分类片段且不产生其他分类",
        status == 201 and data.get("saved") == 1
        and mixed_prompt.get("category") == "expression"
        and "紫霞踏步机" not in str(mixed_prompt.get("text") or "")
        and "· 其他" not in str(mixed_prompt.get("label") or "") and "· 其他" not in str(mixed_prompt.get("category_label") or ""),
        f"{status} {str(data)[:180]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "紫霞踏步机", "label": "全部无法归类", "kind": "positive"},
        headers=admin_h,
    )
    check(
        "prompts: 无法归类的正向提示词拒绝保存且不入其他",
        status == 400 and data.get("ok") is False and "其他" in str(data.get("error") or ""),
        f"{status} {str(data)[:140]}",
    )

    status, _ = jcall(f"{EXT}/workbench/api/accounts/{alice_id}", "DELETE", headers=admin_h)
    check("account: 管理员能删账户", status == 200, str(status))

    # ---- 会话管理：管理员踢下线 / 全部下线（App 每次冷启动都会新建会话，需要有地方清） ----
    status, data = jcall(f"{EXT}/workbench/api/accounts", headers=admin_h)
    stale = next((item for item in data.get("accounts") or [] if item.get("username") == "sess1"), None)
    if stale:
        jcall(f"{EXT}/workbench/api/accounts/{stale.get('id')}", "DELETE", headers=admin_h)
    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "sess1", "password": "sess1234", "role": "user", "templates": []},
        headers=admin_h,
    )
    sess_id = (data.get("account") or {}).get("id") or ""

    first = {}
    for _ in range(2):
        status, raw, headers = call_full(
            f"{EXT}/workbench/api/login", "POST", {"username": "sess1", "password": "sess1234"}
        )
        first[session_of(headers)] = True
    status, data = jcall(f"{EXT}/workbench/api/accounts", headers=admin_h)
    row = next((item for item in data.get("accounts") or [] if item.get("id") == sess_id), {})
    first_tokens = list(first)
    dead_status = call_full(
        f"{EXT}/workbench/api/me", headers={"Cookie": f"wb_session={first_tokens[0]}"}
    )[0] if first_tokens else 0
    check(
        "sessions: 单设备登录只保留最新会话",
        bool(sess_id) and len(first_tokens) == 2 and row.get("sessions") == 1 and dead_status == 401,
        f"{status} {row.get('sessions')} dead={dead_status}",
    )

    kicked = next(iter(first))
    status, data = jcall(f"{EXT}/workbench/api/accounts/{sess_id}/logout", "POST", {}, headers=admin_h)
    status_after, _ = jcall(f"{EXT}/workbench/api/templates", headers={"Cookie": f"wb_session={kicked}"})
    check(
        "sessions: 踢下线撤销该账号全部会话且旧 Cookie 401",
        status == 200 and data.get("revoked") >= 1 and status_after == 401,
        f"{status} {data} / {status_after}",
    )

    for _ in range(2):
        call_full(f"{EXT}/workbench/api/login", "POST", {"username": "sess1", "password": "sess1234"})
    status, data = jcall(f"{EXT}/workbench/api/accounts/logout-all", "POST", {}, headers=admin_h)
    status_me, me = jcall(f"{EXT}/workbench/api/me", headers=admin_h)
    check(
        "sessions: 全部下线保留调用者自己的会话",
        status == 200 and data.get("revoked") >= 1 and status_me == 200 and (me.get("account") or {}).get("username") == "admin",
        f"{status} {data} / {status_me}",
    )
    status, _ = jcall(f"{EXT}/workbench/api/templates", headers=bob_h)
    check("sessions: 全部下线后别人的会话 401", status == 401, str(status))

    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "sess1", "password": "sess1234"}
    )
    sess_user = {"Cookie": f"wb_session={session_of(headers)}"}
    status, _ = jcall(f"{EXT}/workbench/api/accounts/logout-all", "POST", {}, headers=sess_user)
    check("sessions: 普通账号不能把别人下线 403", status == 403, str(status))

    # ---- 滑动会话：有操作就顺延 30 天并续期 Cookie；超过 30 天无操作才过期 ----
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "sess1", "password": "sess1234"}
    )
    slide_token = session_of(headers)
    slide_cookie = {"Cookie": f"wb_session={slide_token}"}
    old_now = time.time()
    with sqlite3.connect(DB) as conn:
        conn.execute(
            "UPDATE sessions SET last_seen=?, expires_at=? WHERE token=?",
            (old_now - 120, old_now + 10, slide_token),
        )
        conn.commit()
    status, _, headers2 = call_full(f"{EXT}/workbench/api/me", headers=slide_cookie)
    set_cookie = ""
    for key, value in headers2.items():
        if key.lower() == "set-cookie" and "wb_session=" in value:
            set_cookie = value
    with sqlite3.connect(DB) as conn:
        row = conn.execute(
            "SELECT last_seen, expires_at FROM sessions WHERE token=?", (slide_token,)
        ).fetchone()
    now2 = time.time()
    check(
        "session: 有操作自动顺延 30 天",
        status == 200 and row is not None and row[1] > now2 + 29 * 86400 and row[0] > now2 - 30,
        f"{status} {row}",
    )
    check(
        "session: 顺延时同步续期 Cookie 30 天",
        "max-age=2592000" in set_cookie.lower(),
        set_cookie[:140],
    )
    with sqlite3.connect(DB) as conn:
        conn.execute(
            "UPDATE sessions SET last_seen=?, expires_at=? WHERE token=?",
            (now2 - 40 * 86400, now2 - 10, slide_token),
        )
        conn.commit()
    status, _ = jcall(f"{EXT}/workbench/api/me", headers=slide_cookie)
    with sqlite3.connect(DB) as conn:
        gone = conn.execute("SELECT 1 FROM sessions WHERE token=?", (slide_token,)).fetchone()
    check(
        "session: 超过 30 天无操作会过期",
        status == 401 and gone is None,
        f"{status} gone={gone}",
    )

    with sqlite3.connect(DB) as conn:
        indexes = set()
        for table in ("sessions", "runs", "prompts", "favorites"):
            indexes |= {row[1] for row in conn.execute(f"PRAGMA index_list('{table}')")}
    check(
        "db: 会话 / 归属索引已建",
        {"idx_sessions_account", "idx_sessions_expires", "idx_runs_owner", "idx_prompts_owner", "idx_favorites_owner"}
        <= indexes,
        str(sorted(indexes)),
    )
    jcall(f"{EXT}/workbench/api/accounts/{sess_id}", "DELETE", headers=admin_h)

    # 收尾：清掉失败计数，后面的口令限流用例才有干净状态
    call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": ADMIN_PASSWORD})

    # ---- 单设备登录 + 本人全部下线 ----
    status, raw, headers = call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": ADMIN_PASSWORD})
    first_session = session_of(headers)
    check("session: 第一次登录成功", status == 200 and bool(first_session))
    status, raw, headers = call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": ADMIN_PASSWORD})
    second_session = session_of(headers)
    check("session: 第二次登录成功", status == 200 and bool(second_session))
    status, _, _ = call_full(f"{EXT}/workbench/api/me", headers={"Cookie": f"wb_session={first_session}"})
    check("session: 新登录顶掉旧会话", status == 401, str(status))
    status, data = jcall(
        f"{EXT}/workbench/api/sessions/logout-all",
        "POST",
        {},
        headers={"Cookie": f"wb_session={second_session}"},
    )
    check("session: 本人全部下线", status == 200 and "revoked" in data, str(data)[:80])
    status, _, _ = call_full(f"{EXT}/workbench/api/me", headers={"Cookie": f"wb_session={second_session}"})
    check("session: 全部下线保留当前会话", status == 200, str(status))

    # 未登录的远程客户端：页面给登录页、接口给 401
    status, raw, _ = call_full(f"{EXT}/workbench/api/templates")
    check("gate: 未登录访问接口 401", status == 401, str(status))
    status, raw, _ = call_full(f"{EXT}/workbench")
    check("gate: 未登录打开页面给登录表单", status == 401 and b"username" in raw, str(status))
    status, _ = jcall(f"{EXT}/workbench/api/templates", headers={"X-Workbench-Token": TOKEN})
    check("gate: 静态访问口令不再作为免登录凭据", status == 401, str(status))

    # 跨站 POST 仍然拦（登录接口除外）
    status, _ = jcall(
        f"{EXT}/workbench/api/publish",
        "POST",
        {"name": "x", "prompt": {}, "manifest": {}},
        headers={"Cookie": f"wb_session={admin_session}"},
        origin="https://evil.example",
    )
    check("gate: 跨站 POST 被拒", status == 403, str(status))

    for _ in range(5):
        jcall(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": "wrong"})
    status, _ = jcall(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": "wrong"})
    check("gate: 连续错密码 429", status == 429, str(status))
    # 清掉失败计数
    call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": ADMIN_PASSWORD})

    status, data = jcall(f"{PUB}/workbench/api/me")
    check("public: 匿名 admin=false", status == 200 and data.get("admin") is False, str(data)[:120])

    # 公网入口同样只按账号角色判断权限：管理员账号在公网仍是管理员
    status, raw, headers = call_full(
        f"{PUB}/workbench/api/login", "POST", {"username": "admin", "password": ADMIN_PASSWORD}
    )
    pub_admin_session = session_of(headers)
    pub_admin_h = {"Cookie": f"wb_session={pub_admin_session}"}
    check("public: 管理员账号登录成功", status == 200 and bool(pub_admin_session), f"{status} {raw[:80]}")
    status, data = jcall(f"{PUB}/workbench/api/me", headers=pub_admin_h)
    check(
        "public: 管理员账号 admin=true",
        status == 200
        and data.get("admin") is True
        and (data.get("account") or {}).get("role") == "admin",
        str(data)[:120],
    )
    status, data = jcall(f"{PUB}/workbench/api/accounts", headers=pub_admin_h)
    check("public: 管理员账号可访问账户接口", status == 200 and "accounts" in data, str(data)[:120])
    status, raw, _ = call_full(f"{PUB}/workbench/admin", headers=pub_admin_h)
    check("public: 管理员账号可打开管理页", status == 200 and b"<!doctype html>" in raw.lower(), str(status))

    # 小黑盒导入接口：未登录拒绝；不触发浏览器就能校验的输入错误直接返回
    status, data = jcall(f"{PUB}/workbench/api/xhh/status")
    check("xhh: 匿名访问被拒 401", status == 401, f"{status} {data}")
    status, data = jcall(f"{PUB}/workbench/api/xhh/feed")
    check("xhh feed: 匿名访问被拒 401", status == 401, f"{status} {data}")
    status, data = jcall(
        f"{PUB}/workbench/api/xhh/extract",
        "POST",
        {"input": "https://evil.example/app/bbs/link/123"},
        headers=pub_admin_h,
    )
    check(
        "xhh: 非小黑盒链接被拒",
        status == 400 and data.get("code") == "bad_input",
        f"{status} {data}",
    )
    status, data = jcall(
        f"{PUB}/workbench/api/xhh/extract",
        "POST",
        {"input": ""},
        headers=pub_admin_h,
    )
    check("xhh: 空链接被拒", status == 400 and data.get("code") == "bad_input", f"{status} {data}")
    status, data = jcall(
        f"{PUB}/workbench/api/xhh/login/send_code",
        "POST",
        {"phone": "123"},
        headers=pub_admin_h,
    )
    check("xhh: 手机号格式校验", status == 400 and data.get("code") == "bad_input", f"{status} {data}")
    status, data = jcall(
        f"{PUB}/workbench/api/xhh/login/qr/not-a-real-qr",
        headers=pub_admin_h,
    )
    check("xhh: 无效二维码状态返回 expired", status == 200 and data.get("status") == "expired", f"{status} {data}")

    # 小黑盒浏览器请求守卫：SPA 的 JS/CSS 在 max-c.com CDN，必须放行；其它主机一律阻断
    import importlib.util

    _xhh_spec = importlib.util.spec_from_file_location("wb_xhh_guard", os.path.join(HERE, "..", "xhh.py"))
    _xhh = importlib.util.module_from_spec(_xhh_spec)
    _xhh_spec.loader.exec_module(_xhh)
    # 证书轮换判断：SAN 中 IPv6 可能被解码成展开形式（0:0:0:0:0:0:0:1），不能误判为缺失并重签
    try:
        import ssl as _ssl

        _info = _ssl._ssl._test_decode_cert(os.path.join(HOME, "user", "workbench", "lan-cert.pem"))
        _san = _info.get("subjectAltName") or ()
        _have_ip = {str(v).lower() for k, v in _san if str(k).lower() in ("ip address", "ip")}
        _canon = lambda v: str(__import__("ipaddress").ip_address(str(v).strip("[]")))
        _have_canon = {_canon(v) for v in _have_ip}
        check(
            "tls: SAN IPv6 规范化后覆盖 ::1",
            "::1" in _have_canon,
            str(_have_canon),
        )
    except Exception as _exc:  # noqa: BLE001
        check("tls: SAN IPv6 规范化后覆盖 ::1", False, str(_exc))

    # LAN IP / Tailscale IP 变化只重签证书，必须沿用同一私钥（公钥身份不变），
    # 否则 App 固定证书指纹会被 LAN 地址变化意外带崩。
    try:
        import subprocess
        import tempfile

        _tls_spec = importlib.util.spec_from_file_location("wb_tls_cert", os.path.join(HERE, "..", "tls_cert.py"))
        _tls = importlib.util.module_from_spec(_tls_spec)
        _tls_spec.loader.exec_module(_tls)
        _openssl = shutil.which("openssl") or r"C:\Program Files\Git\mingw64\bin\openssl.exe"
        _tls_dir = tempfile.mkdtemp(prefix="wb-tls-")
        try:
            _cert_path = os.path.join(_tls_dir, "lan-cert.pem")
            _key_path = os.path.join(_tls_dir, "lan-key.pem")
            _base_dns = ["localhost", "box.local", "node.tailnet.ts.net"]
            _base_ips = ["127.0.0.1", "::1", "192.0.2.10", "198.51.100.10"]

            def _pubkey():
                return subprocess.check_output(
                    [_openssl, "x509", "-in", _cert_path, "-pubkey", "-noout"],
                    text=True,
                    timeout=15,
                )

            _tls.generate_self_signed_certificate(_cert_path, _key_path, _base_dns, _base_ips)
            with open(_key_path, "rb") as _h:
                _key_first = _h.read()
            with open(_cert_path, "rb") as _h:
                _cert_first = _h.read()
            _pub_first = _pubkey()
            _spki_first = _tls.certificate_spki_sha256(_cert_path)
            _pub_der = base64.b64decode("".join(_pub_first.splitlines()[1:-1]))
            _spki_expected = hashlib.sha256(_pub_der).hexdigest()
            _live_spki = ""
            try:
                with urllib.request.urlopen(f"{BASE}/workbench/api/health", timeout=5) as _resp:
                    _live_spki = str((json.loads(_resp.read().decode("utf-8")) or {}).get("tls_spki") or "")
            except Exception:
                _live_spki = ""
            _live_cert_spki = ""
            try:
                _live_cert_spki = _tls.certificate_spki_sha256(
                    os.path.join(HOME, "user", "workbench", "lan-cert.pem")
                )
            except Exception:
                _live_cert_spki = ""
            check(
                "tls: SPKI 指纹解析与 OpenSSL 一致且健康接口返回当前证书",
                _spki_first == _spki_expected and bool(_live_spki) and _live_spki == _live_cert_spki,
                f"py={_spki_first} openssl={_spki_expected} live={_live_spki} cert={_live_cert_spki}",
            )
            _tls.generate_self_signed_certificate(
                _cert_path,
                _key_path,
                _base_dns,
                ["127.0.0.1", "::1", "192.0.2.77", "198.51.100.10"],
            )
            with open(_key_path, "rb") as _h:
                _key_second = _h.read()
            with open(_cert_path, "rb") as _h:
                _cert_second = _h.read()
            _pub_second = _pubkey()
            _info = ssl._ssl._test_decode_cert(_cert_path)
            _san = _info.get("subjectAltName") or ()
            _san_dns = {str(v).lower() for k, v in _san if str(k).lower() == "dns"}
            _san_ips = {_canon(v) for k, v in _san if str(k).lower() in ("ip address", "ip")}
            check(
                "tls: LAN IP 变化重签证书复用同一私钥（公钥身份不变且更新 SAN）",
                _key_first == _key_second
                and _cert_first != _cert_second
                and _pub_first == _pub_second
                and "192.0.2.77" in _san_ips
                and "198.51.100.10" in _san_ips
                and "node.tailnet.ts.net" in _san_dns,
                f"key_same={_key_first == _key_second} pub_same={_pub_first == _pub_second} ips={sorted(_san_ips)}",
            )
        finally:
            shutil.rmtree(_tls_dir, ignore_errors=True)
    except Exception as _exc:  # noqa: BLE001
        check("tls: LAN IP 变化重签证书复用同一私钥（公钥身份不变且更新 SAN）", False, str(_exc))
    try:
        import tempfile

        _tls_spec2 = importlib.util.spec_from_file_location("wb_tls_cert_badkey", os.path.join(HERE, "..", "tls_cert.py"))
        _tls2 = importlib.util.module_from_spec(_tls_spec2)
        _tls_spec2.loader.exec_module(_tls2)
        _bad_dir = tempfile.mkdtemp(prefix="wb-tls-bad-")
        try:
            _bad_key = os.path.join(_bad_dir, "lan-key.pem")
            _bad_cert_tmp = os.path.join(_bad_dir, "lan-cert.pem.tmp")
            _bad_key_tmp = os.path.join(_bad_dir, "lan-key.pem.tmp")
            with open(_bad_key, "wb") as _handle:
                _handle.write(b"not a pem private key")
            _refused = False
            try:
                _tls2._write_with_openssl(
                    _bad_key, _bad_cert_tmp, _bad_key_tmp, ["localhost"], ["127.0.0.1"]
                )
            except RuntimeError:
                _refused = True
            with open(_bad_key, "rb") as _handle:
                _bad_after = _handle.read()
            check(
                "tls: OpenSSL 回退遇到损坏私钥拒绝静默换钥",
                _refused and _bad_after == b"not a pem private key" and not os.path.exists(_bad_cert_tmp),
                f"refused={_refused} after={_bad_after[:32]!r}",
            )
        finally:
            shutil.rmtree(_bad_dir, ignore_errors=True)
    except Exception as _exc:  # noqa: BLE001
        check("tls: OpenSSL 回退遇到损坏私钥拒绝静默换钥", False, str(_exc))

    check(
        "xhh: 放行小黑盒及静态 CDN 资源",
        _xhh._allowed_xhh_url("https://www.xiaoheihe.cn/app/bbs/link/abc")
        and _xhh._allowed_xhh_url("https://static.max-c.com/js/app.js")
        and _xhh._allowed_xhh_url("https://imgheybox1.max-c.com/a.jpg"),
    )
    check(
        "xhh: 图片计数线性扫描且不被病态输入拖垮",
        _xhh._count_data_original_images('<img src="a" data-original="x"><img src="b">') == 1
        and _xhh._count_data_original_images("<img" * 40000) == 0,
    )
    check(
        "xhh: 本机管理员档案按账号隔离",
        _xhh.local_owner_key("acct1") != _xhh.local_owner_key("acct2")
        and _xhh.local_owner_key("acct1").startswith("local:"),
    )
    _capped_resp = type("R", (), {"headers": {"content-length": "99999999"}, "body": lambda self: b"x"})()
    _capped_upper = type("R", (), {"headers": {"Content-Length": "99999999"}, "body": lambda self: b"x"})()
    _chunked_resp = type("R", (), {"headers": {"transfer-encoding": "chunked"}, "body": lambda self: b"ok"})()
    _huge_resp = type("R", (), {"headers": {}, "body": lambda self: b"x" * (_xhh.MAX_RESPONSE_BYTES + 1)})()
    check(
        "xhh: 响应体上限：声明超限/实际超限拒绝，chunked 正常读取",
        _xhh._response_text_capped(_capped_resp) is None
        and _xhh._response_text_capped(_capped_upper) is None
        and _xhh._response_text_capped(_huge_resp) is None
        and _xhh._response_text_capped(_chunked_resp) == "ok",
    )
    check(
        "xhh: 请求守卫阻断第三方/内网地址",
        not any(
            _xhh._allowed_xhh_url(u)
            for u in (
                "http://127.0.0.1/",
                "http://169.254.169.254/latest/meta-data/",
                "https://evil.example/",
                "https://xiaoheihe.cn.evil.example/",
                "file:///etc/passwd",
            )
        ),
    )
    check(
        "xhh: owner 键归一化（空串/local 同 profile）",
        _xhh.XhhService.profile_id("") == _xhh.XhhService.profile_id("local"),
    )
    _inst_a = _xhh.install_owner_key("acct1", "a" * 32)
    _inst_b = _xhh.install_owner_key("acct1", "b" * 32)
    _sess_key = _xhh.session_owner_key("acct1", "session-token")
    check(
        "xhh: 小黑盒档案按 App 安装身份隔离（会话顶号不影响同安装，新安装不继承）",
        _inst_a != _inst_b
        and _inst_a != _sess_key
        and _xhh.install_owner_key("acct1", "A" * 32) == _inst_a
        and _xhh.XhhService.profile_id(_inst_a) != _xhh.XhhService.profile_id(_inst_b)
        and "session-token" not in _sess_key,
        f"{_inst_a[:28]}…/{_sess_key[:24]}…",
    )
    _feed_payload = {
        "result": {
            "items": [
                {
                    "type": "link",
                    "info": {
                        "linkid": "199231252",
                        "title": "<em>ai提示词</em>（8）",
                        "description": "负面<em>提示词</em>：未成年、服装穿模、过度磨皮、模糊、水印",
                        "topics": [{"name": "AI"}],
                        "user": {"username": "测试作者"},
                        "create_at": 1797082285,
                        "comment_num": 12,
                        "imgs": ["a.png"],
                    },
                },
                {
                    "type": "link",
                    "info": {
                        "linkid": "197025105",
                        "title": "这个一点放不出来",
                        "description": "这个真放不出来我提示词试试群里能不能发",
                        "topics": [{"name": "AI"}],
                        "user": {"username": "测试作者"},
                        "create_at": 1797000000,
                    },
                },
                {"type": "space", "info": {"height": 10}},
            ]
        }
    }
    _feed_posts = _xhh.parse_search_items(_feed_payload)
    check(
        "xhh feed: 解析搜索接口只取 link 帖子",
        len(_feed_posts) == 2
        and _feed_posts[0]["title"] == "ai提示词（8）"
        and _feed_posts[0]["author"] == "测试作者"
        and _feed_posts[0]["topics"] == ["AI"]
        and _feed_posts[0]["image_count"] == 1,
        str(_feed_posts),
    )
    check(
        "xhh feed: 过滤非 AI 生图提示词帖子",
        _xhh.is_ai_prompt_post(_feed_posts[0])
        and not _xhh.is_ai_prompt_post(_feed_posts[1]),
        str([_xhh.is_ai_prompt_post(p) for p in _feed_posts]),
    )
    _feed_relevance_cases = [
        (True, {"title": "ai提示词（8）", "description": "负面提示词：未成年、服装穿模、过度磨皮、模糊、水印", "topics": ["AI"]}),
        (True, {"title": "Ai生图 | 隔窗一瞥", "description": "只使用提示词进行生图】以本提示词为唯一生图输入。沿镜头视线由近到远依次是窗外枝叶、白色下窗框、站在室内的人物和灰绿色内壁。下窗框从前方遮住大腿上段。", "topics": ["AI"]}),
        (True, {"title": "评论区自提圣诞女友！", "description": "long black hair, bangs, ponytail, pale skin, doll-like makeup, red bunny ears headband, red choker, red strapless mini dress", "topics": ["AI"]}),
        (True, {"title": "ai提示词（12）", "description": "正向提示词（约500字）：2:3竖幅构图，超写实真人Cosplay摄影，复古高雅音乐厅写真。游戏开发部活动室的粉色沙发上，人物拥有粉色长发和蓝色眼睛。", "topics": ["AI"]}),
        (True, {"title": "ai提示词（113）", "description": "AI痕迹, 表情僵硬, 塑料感, 五官畸变, 背景杂乱, 多余装饰, 强烈阴影", "topics": ["AI"]}),
        (True, {"title": "豆包丨AI生图口令焚决——37", "description": "一位年轻女性坐在别墅高楼的地板上，后面有个大玻璃窗，人物距离镜头较远，竖幅全身构图，低盘发，白皙消瘦，穿红色缎面抹胸短裙", "topics": ["AI"]}),
        (False, {"title": "【开源】锤子图标包及图标包制作工具", "description": "其团队自己绘制的图标是一刀切地让AI生成提示词，并强制其他创作者要求以该提示词生成图标，由于该提示词不符合规范", "topics": ["GitHub"]}),
        (False, {"title": "想看看hy们的小艺都长什么样", "description": "我是按照这个提示词生成的哦，就直接发给小艺就可以啦。小艺，我想看看你的样子，请生成一张你自己的自拍照，没有明确的主体或构图，就像随手一拍的快照，照片略带运动模糊，构图混乱，整体呈现出一种刻意的平庸感", "topics": ["校园生活", "AI"]}),
        (False, {"title": "外网爆火的AI提示词，给大肥鱼重新立规矩", "description": "让 AI 进化到「怪物级」的 7 条提示词。自我纠错模式：让 AI 自己给自己批改作业，每次回答完问题后，重新审视自己的答案，检查是否存在事实错误", "topics": ["AI"]}),
        (False, {"title": "关于codex的ai视频提示词", "description": "设计适合输出muss的视频提示词，结果那提示词一言难尽（设计了3种风格，日常分享，细节特写，光影质感，结果生成首尾帧的图片相似度在90%左右）", "topics": ["AI"]}),
        (False, {"title": "codex游戏提示词", "description": "然后让ai套到这列提示词上，查漏补缺。请制作一款完整可玩的游戏。类型为【游戏类型】，画风为【美术风格】。玩家操控【角色或操控对象】", "topics": ["独立游戏开发"]}),
        (False, {"title": "英国gg卡退款成功", "description": "直接交给自己的 Dot / Grokbot / Muse 提示词：我的 giffgaff SIM 因长期在中国大陆使用被停号，账户内还有未使用的话费。请帮我登录官网提交退款工单", "topics": ["AI", "数码硬件"]}),
        (False, {"title": "欢迎使用我的豆包生图插件", "description": "使用豆包账号免费额度生成，内置 AI 自动识别是否生图意图开关，AI 优化生图提示词开关，自己的豆包账号，内置浏览器 vnc 可视化调试面板，开箱即用，已上架插件市场", "topics": ["AI"]}),
        (False, {"title": "好兄弟们都用的什么模型来生图的", "description": "这两天看ai生图提示词跑出来一堆好康的，我就自己也让豆包给我装了个comfyui，但不知道是模型还是底模装错了，用好兄弟的整合包跑出来的", "topics": ["AI"]}),
        (False, {"title": "快过年了，让你的AI/ChatGPT给你写封信吧（附提示词）", "description": "提示词如下：2026年快要结束了，请给我写一封信吧。我们已经认识了很久，这一年里，你也见过许多不同状态下的我。我想知道，在今年即将结束的时候，你有什么想对我说的话。", "topics": ["AI"]}),
        (True, {"title": "AI画风校核｜游戏开发部", "description": "仅有正向提示词：粉色长发的女孩坐在游戏开发部活动室的沙发上，蓝色眼睛，身穿白色高领外套，桌面放着银色笔记本电脑，柔和自然光，写实插画，2:3竖版构图。", "topics": ["AI"]}),
        (False, {"title": "用 ChatGPT 写论文的提示词", "description": "masterpiece, best quality, photorealistic, 8k, portrait, long hair, pale skin, dress, standing, looking at viewer, 3:4, 构图, 光影, 细节", "topics": ["AI"]}),
    ]
    _feed_relevance_bad = []
    for _idx, (_want, _sample) in enumerate(_feed_relevance_cases):
        _got = _xhh.is_ai_prompt_post(_sample)
        if _got != _want:
            _feed_relevance_bad.append((_idx, _want, _got, _sample["title"]))
    check(
        "xhh feed: 只保留生图提示词分享，过滤闲聊/视频/编程/导流/求词",
        not _feed_relevance_bad,
        str(_feed_relevance_bad),
    )
    _captcha_err = _xhh._xhh_payload_error({"status": "show_captcha", "msg": "", "result": {}})
    _login_err = _xhh._xhh_payload_error({"status": "ok", "msg": "请登录后查看", "result": {}})
    _harvest_captcha = None
    try:
        _xhh.XhhService._feed_harvest(None, {
            "captured": [{"status": "show_captcha", "msg": "", "result": {}}],
            "harvest_index": 0,
            "raw_seen": set(),
            "buffer": [],
            "watermark": None,
        })
    except _xhh.XhhError as _exc:
        _harvest_captcha = _exc
    check(
        "xhh feed: 搜索接口返回 show_captcha / 请登录 时抛出 need_login 而不是当成空列表",
        _captcha_err is not None and _captcha_err.code == "need_login"
        and _captcha_err.status == 401
        and _login_err is not None and _login_err.code == "need_login"
        and _harvest_captcha is not None and _harvest_captcha.code == "need_login",
        f"captcha={_captcha_err and _captcha_err.code} login={_login_err and _login_err.code} harvest={_harvest_captcha and _harvest_captcha.code}",
    )
    try:
        import tempfile as _tempfile
        class _FakeCtx:
            closed = False
            def close(self):
                self.closed = True
        _svc_dir = _tempfile.mkdtemp(prefix="wb-xhh-invalid-")
        try:
            _svc = _xhh.XhhService(_svc_dir)
            try:
                _owner = "acct:test:inst:abc"
                _profile = _svc._profile_dir(_owner)
                os.makedirs(_profile, exist_ok=True)
                with open(os.path.join(_profile, "Cookies"), "wb") as _fh:
                    _fh.write(b"stale")
                _fake = _FakeCtx()
                _svc._contexts[_owner] = _fake
                _svc._invalidate_login_owner(_owner)
                check(
                    "xhh: 服务端确认登录/人机验证失效时清理旧档案与上下文",
                    _fake.closed and _owner not in _svc._contexts and not os.path.exists(_profile)
                    and bool(getattr(_captcha_err, "invalidate", False)),
                    f"closed={_fake.closed} contexts={list(_svc._contexts)} profile={os.path.exists(_profile)}",
                )
            finally:
                try:
                    _svc.close()
                except Exception:
                    pass
        finally:
            shutil.rmtree(_svc_dir, ignore_errors=True)
    except Exception as _exc:  # noqa: BLE001
        check("xhh: 服务端确认登录/人机验证失效时清理旧档案与上下文", False, repr(_exc))
    try:
        import tempfile as _tempfile
        class _FakePw:
            stopped = False
            def stop(self):
                self.stopped = True
        class _FakeCtx2:
            closed = False
            def close(self):
                self.closed = True
        _svc_dir = _tempfile.mkdtemp(prefix="wb-xhh-lifecycle-")
        try:
            _svc = _xhh.XhhService(_svc_dir)
            try:
                _owner = "acct:test:inst:lifecycle"
                _pdir = _svc._profile_dir(_owner)
                os.makedirs(_pdir, exist_ok=True)
                with open(os.path.join(_pdir, ".workbench-login-ok"), "w", encoding="utf-8") as _fh:
                    _fh.write("1")
                _orig_open = _svc._open_context
                _svc._open_context = lambda *_a, **_k: (_ for _ in ()).throw(AssertionError("status should not launch browser"))
                _status_ok = _svc._status_worker(_owner)
                _svc._open_context = _orig_open
                _fake2 = _FakeCtx2()
                _fake_pw = _FakePw()
                _svc._pw = _fake_pw
                _svc._live_contexts[id(_fake2)] = _svc.profile_id(_owner)
                _svc._live_context_objs[id(_fake2)] = _fake2
                _svc._close_context(_fake2)
                check(
                    "xhh: 登录标记免启动浏览器且最后一个上下文关闭后停止 Playwright",
                    _status_ok and _fake2.closed and not _svc._live_contexts
                    and _svc._pw is None and _fake_pw.stopped,
                    f"status={_status_ok} closed={_fake2.closed} live={len(_svc._live_contexts)} pw={_svc._pw} stopped={_fake_pw.stopped}",
                )
            finally:
                try:
                    _svc.close()
                except Exception:
                    pass
        finally:
            shutil.rmtree(_svc_dir, ignore_errors=True)
    except Exception as _exc:  # noqa: BLE001
        check("xhh: 登录标记免启动浏览器且最后一个上下文关闭后停止 Playwright", False, repr(_exc))
    _huge_text = "a," * 100000 + "low quality, blurry, watermark"
    _huge_html = "<p>" + "a/" * 50000 + "x.png</p>"
    _sorted_feed = sorted(
        [
            {"id": "old", "created_at": 100},
            {"id": "new", "created_at": 300},
            {"id": "mid", "created_at": 200},
        ],
        key=_xhh.feed_post_sort_key,
    )
    check(
        "xhh feed: 按发布时间降序排序",
        [p["id"] for p in _sorted_feed] == ["new", "mid", "old"],
        str(_sorted_feed),
    )
    _same_time = sorted(
        [{"id": "b", "created_at": 100}, {"id": "a", "created_at": 100}],
        key=_xhh.feed_post_sort_key,
    )
    check(
        "xhh feed: 同时间按 id 升序（与 App 比较器一致）",
        [p["id"] for p in _same_time] == ["a", "b"],
        str(_same_time),
    )
    _search_orig = (
        "https://api.xiaoheihe.cn/bbs/app/api/general/search/v1"
        "?offset=30&limit=30&q=AI&sort_filter=default&time_range=7"
    )
    _search_fixed = _xhh._xhh_feed_sort_url(_search_orig)
    _search_qs = urllib.parse.parse_qs(urllib.parse.urlsplit(_search_fixed).query)
    check(
        "xhh feed: 搜索接口强制按发布时间倒序且保留其它参数",
        _search_qs.get("sort_filter") == ["create_date"]
        and _search_qs.get("offset") == ["30"]
        and _search_qs.get("q") == ["AI"]
        and _search_qs.get("time_range") == ["7"]
        and _xhh._xhh_feed_sort_url("https://www.xiaoheihe.cn/app/bbs/link/abc") == "https://www.xiaoheihe.cn/app/bbs/link/abc",
        _search_fixed,
    )

    def _feed_item(link_id, created):
        return {
            "type": "link",
            "info": {
                "linkid": link_id,
                "title": "正向提示词：AI绘画 人像 光影",
                "description": "正向提示词：一位少女，人像写真，阳光，光影，8k，细节丰富，真实皮肤质感。" * 2,
                "topics": [{"name": "AI"}],
                "user": {"username": "测试作者"},
                "create_at": created,
                "imgs": ["a.png"],
            },
        }

    _feed_session = {
        "captured": [{"result": {"items": [
            _feed_item("a300", 300),
            _feed_item("b200", 200),
            _feed_item("c100", 100),
        ]}}],
        "harvest_index": 0,
        "raw_seen": set(),
        "buffer": [],
        "watermark": None,
    }
    _added_first = _xhh.XhhService._feed_harvest(None, _feed_session)
    _first_ids = [p["id"] for p in _feed_session["buffer"]]
    _feed_session["watermark"] = _xhh.feed_post_sort_key(_feed_session["buffer"].pop(0))
    _feed_session["captured"] = [{"result": {"items": [
        _feed_item("d400", 400),
        _feed_item("e250", 250),
        _feed_item("f150", 150),
    ]}}]
    _feed_session["harvest_index"] = 0
    _added_second = _xhh.XhhService._feed_harvest(None, _feed_session)
    _merged = sorted(_feed_session["buffer"], key=_xhh.feed_post_sort_key)
    _merged_ids = ["a300"] + [p["id"] for p in _merged]
    check(
        "xhh feed: 跨关键词分页水位过滤更新帖，输出严格时间递减不重排",
        _added_first == 3
        and _first_ids == ["a300", "b200", "c100"]
        and _added_second == 2
        and "d400" not in [p["id"] for p in _feed_session["buffer"]]
        and _merged_ids == ["a300", "e250", "b200", "f150", "c100"],
        f"first={_first_ids} second={_added_second} merged={_merged_ids}",
    )
    _parsed = _xhh.extract_prompt_fields(_huge_text)
    check(
        "xhh: 超长正文/HTML 限量解析",
        len(_xhh.html_to_text(_huge_html)) <= _xhh.MAX_RAW_HTML
        and len(_parsed["positive"]) <= _xhh.MAX_PROMPT
        and len(_parsed["negative"]) <= _xhh.MAX_PROMPT,
        f"{len(_parsed['positive'])}/{len(_parsed['negative'])}",
    )
    _t0 = time.time()
    _xhh.html_to_text("<" * 100000)
    _xhh._strip_media_noise("a/" * 4000)
    _t_pathological = time.time() - _t0
    check(
        "xhh: 病态 HTML/路径输入线性解析",
        _t_pathological < 0.5,
        f"{_t_pathological:.3f}s",
    )

    # ---- 小黑盒正文清洗 / 正反向识别（导入词库前剔除互动、备注、教程，避免风格词误判反向）----
    _xhh_social = _xhh.extract_prompt_fields(
        "最舒服的陪伴，大概就是：一个人放空，一个人忙碌，谁也不打扰谁。\n"
        "一盏暖灯、两把椅子、一段平凡的居家时光。没有刻意摆拍，却藏着生活最自然的松弛感。\n"
        "💬 互动一下：\n"
        "你是喜欢慵懒放空，还是安静做自己的事？\n"
        "如果是你，会选择哪把椅子？\n"
        "你理想中的居家生活是什么样的？\n"
        "评论区聊聊吧！喜欢这类生活纪实，记得点赞、收藏 ❤\n"
        "【ChatGPT Image 2.6 完整提示词】\n"
        "生成一张写实居家照片，25岁成年女性坐在沙发上，穿米色针织衫，柔和室内光，手机随拍质感，竖幅3:4。"
    )
    check(
        "xhh extract: 剔除互动引导与完整提示词前的帖子文案",
        "生成一张写实居家照片" in _xhh_social["positive"]
        and all(
            word not in _xhh_social["positive"] + _xhh_social["negative"]
            for word in ("最舒服", "互动一下", "评论区", "点赞", "收藏", "会选择", "理想中的")
        )
        and "完整提示词" not in _xhh_social["positive"],
        str(_xhh_social)[:240],
    )

    _xhh_style = _xhh.extract_prompt_fields(
        "提示词分享：2016怀旧，夜晚卧室书房场景，年轻女生坐在书桌白色塑料椅子上，回头看向镜头，"
        "露背细吊带闪片短裙，长发，桌面摆放打开的笔记本电脑，旧家用电脑摄像头截图，低清晰度，"
        "JPG压缩噪点，轻微色偏，微弱镜头眩光，颗粒感，暗角，氛围感\n"
        "2张：2016怀旧，夜晚卧室书房，年轻女生坐在深色木质靠背椅子上，低清晰度，JPG压缩噪点，画面朦胧复古"
    )
    check(
        "xhh extract: 正向风格描述（低清晰度/噪点/眩光）不误判为反向",
        _xhh_style["negative"] == ""
        and "低清晰度" in _xhh_style["positive"]
        and "2016怀旧" in _xhh_style["positive"]
        and "2张：" not in _xhh_style["positive"]
        and "提示词分享" not in _xhh_style["positive"],
        str(_xhh_style)[:240],
    )

    _xhh_label_style = _xhh.extract_prompt_fields(
        "【主体人设】年轻东亚女生24岁，教师，长发，穿黑色针织上衣\n"
        "【场景环境】明亮教室，柔和自然光\n"
        "【负面提示词】卡通，插画，动漫，畸形肢体，多余手指，过度磨皮，浓重滤镜，模糊，低分辨率。"
    )
    check(
        "xhh extract: 同行【负面提示词】正文归反向且不残留标签",
        "卡通" in _xhh_label_style["negative"]
        and "负面提示词" not in _xhh_label_style["negative"]
        and "黑色针织上衣" in _xhh_label_style["positive"]
        and "卡通" not in _xhh_label_style["positive"],
        str(_xhh_label_style)[:240],
    )

    _xhh_paren = _xhh.extract_prompt_fields(
        "正向提示词（Positive Prompt）：\n"
        "一张年轻东亚女性居家自拍，穿白色上衣，自然室内光。\n"
        "反向提示词（Negative Prompt）：\n"
        "多人入镜、男性、塑料皮肤、过度磨皮、水印、文字。"
    )
    check(
        "xhh extract: 括号补注的中英文标签识别",
        "居家自拍" in _xhh_paren["positive"]
        and "塑料皮肤" in _xhh_paren["negative"]
        and "Positive Prompt" not in _xhh_paren["positive"]
        and "Negative Prompt" not in _xhh_paren["negative"],
        str(_xhh_paren)[:240],
    )

    _xhh_figures = _xhh.extract_prompt_fields(
        "前言评论\n"
        "图一正向提示词\n"
        "人物坐在饮品店木椅上，穿米白色针织衫，柔和室内光，写实摄影。\n"
        "负向提示词\n"
        "鞋子不一致，脚部畸形，手指畸形，过度磨皮，模糊，水印。\n"
        "图二提示词\n"
        "Young Chinese woman, wearing black knit top, standing sideways, city street, photo, 8k."
    )
    check(
        "xhh extract: 图一/图二提示词与负向段落不串段",
        "米白色针织衫" in _xhh_figures["positive"]
        and "Young Chinese woman" in _xhh_figures["positive"]
        and "鞋子不一致" in _xhh_figures["negative"]
        and "Young Chinese woman" not in _xhh_figures["negative"]
        and "前言评论" not in _xhh_figures["positive"]
        and "图二提示词" not in _xhh_figures["positive"],
        str(_xhh_figures)[:260],
    )

    _xhh_inline = _xhh.extract_prompt_fields(
        "正向提示词（约300字）：\n"
        "22岁成年东亚女性，甜美微笑，泳池躺椅，柔和日光，手机原相机质感。\n"
        "负面提示词：\n"
        "未成年、人体畸形、多余手指、塑料皮肤、模糊、水印。\n\n"
        "生成一张竖版暗黑哥特童话风写真：年轻成年亚洲女性，黑色长直发，白色蕾丝短裙，"
        "巨大黑色十字架，室内复古摄影棚，高清精致写真质感。负面：血腥、暴力、背景杂乱、过曝、3D渲染、水印、文字。"
    )
    check(
        "xhh extract: 行内负面标签切分与新正向段落不被反向吞并",
        "泳池躺椅" in _xhh_inline["positive"]
        and "生成一张竖版暗黑" in _xhh_inline["positive"]
        and "血腥、暴力" in _xhh_inline["negative"]
        and "血腥、暴力" not in _xhh_inline["positive"]
        and "负面：" not in _xhh_inline["negative"],
        str(_xhh_inline)[:260],
    )

    _xhh_emphasis = _xhh.extract_prompt_fields(
        "正文提示词：\n"
        "超写实女性背影人像，浅香槟粉丝绸长裙，樱花枝影投在背部，暖米色墙面，9:16竖幅，85mm镜头。\n"
        "负面提示词：\n"
        "低清晰度，低分辨率，模糊，噪点，过度锐化，塑料皮肤，人体结构错误，水印，文字。\n\n"
        "特别强调：\n"
        "保持原图的人物背影角度、双臂提起裙摆、暖米色背景和低饱和暖色调。不要重新设计场景。"
    )
    _xhh_limit = _xhh.extract_prompt_fields(
        "image2.5提示词：\n"
        "9:16竖版，26岁东亚女性，黑色高马尾，浅灰色针织上衣，黑色短裙，公寓楼梯，柔和自然光，写实摄影。\n"
        "负面限制：胸部裸露，未成年人、极端广角畸变、膝盖扭曲、水印、Logo。"
    )
    check(
        "xhh extract: 特别强调归回正向，负面限制/工具前缀标签识别",
        "保持原图的人物背影角度" in _xhh_emphasis["positive"]
        and "保持原图的人物背影角度" not in _xhh_emphasis["negative"]
        and "低清晰度" in _xhh_emphasis["negative"]
        and "公寓楼梯" in _xhh_limit["positive"]
        and "image2.5提示词" not in _xhh_limit["positive"]
        and "胸部裸露" in _xhh_limit["negative"]
        and "负面限制" not in _xhh_limit["negative"],
        f"{str(_xhh_emphasis)[:150]} | {str(_xhh_limit)[:150]}",
    )

    _xhh_steps = _xhh.extract_prompt_fields(
        "1. 打开豆包→图片生成→模型选 5.5\n"
        "2.输入提示词：\n"
        "一张逼真竖构图复古CCD夜间闪光全身实拍照片，25岁成年韩国女性，单膝跪地姿势，白色短衬衫，黑色短裙，"
        "白色过膝长筒袜，旧校园走廊，柔和闪光灯，真实皮肤纹理。\n"
        "3. 交作业\n"
        "4.点点关注不迷路\n"
        "人物仅供参考，换服饰和生成写真直接用你的人物替换即可\n"
        "正向提示词：\n"
        "单人女性剪影保持固定姿态，暗黑战斗服，金色液态熔岩长发，纯黑背景，电影级光影，超写实概念艺术。\n"
        "负面提示词：\n"
        "人物移动，镜头推拉，低清晰度，背景杂乱，水印[heygirl_诶嘿][heygirl_诶嘿]"
    )
    _xhh_tutorial = _xhh.extract_prompt_fields(
        "一、前言\n"
        "最近我把 ComfyUI 捡回来玩，但是用手机操作不大方便，于是让 AI 帮我写了造梦工坊。\n"
        "二、使用\n"
        "打开浏览器访问页面，点击卡片，输入提示词，然后生成。\n"
        "这个工具免费分享，禁止倒卖，模型和 LoRA 下载后放到文件夹里。\n"
        "评论区欢迎交流。"
    )
    check(
        "xhh extract: 剔除使用步骤/作者备注/表情占位符，教程长文不导入",
        "单膝跪地姿势" in _xhh_steps["positive"]
        and "金色液态熔岩长发" in _xhh_steps["positive"]
        and "保持固定姿态" not in _xhh_steps["negative"]
        and all(
            word not in _xhh_steps["positive"] + _xhh_steps["negative"]
            for word in ("打开豆包", "交作业", "点点关注", "人物仅供参考", "heygirl")
        )
        and "单膝跪地姿势" in _xhh_steps["positive"]
        and _xhh_tutorial["positive"] == ""
        and _xhh_tutorial["negative"] == "",
        f"{str(_xhh_steps)[:170]} | {str(_xhh_tutorial)[:100]}",
    )

    _xhh_cn_neg = _xhh.extract_prompt_fields(
        "一位成年女性站在窗边，暖色日光，写实摄影，真实皮肤纹理。\n"
        "七、负面提示词\n"
        "低清晰度，模糊，水印，塑料皮肤。"
    )
    _xhh_short_neg = _xhh.extract_prompt_fields(
        "生成一张室内人像：年轻成年女性坐在沙发上，柔和自然光，写实摄影。\n"
        "负面短词：低清晰度、模糊、水印、手机状态栏、电量图标、播放按钮、控制条、界面UI"
    )
    _xhh_meta_label = _xhh.extract_prompt_fields(
        "写在前面：最近拖更抱歉，图片生成来自GPT\n"
        "保存这段完整提示词分享如下：\n"
        "[整体风格] 商业时尚摄影质感，暗调私房氛围\n"
        "服饰提示词：白色蕾丝长裙，珍珠配饰\n"
        "七、负面提示词：低清晰度、模糊、水印、播放按钮"
    )
    check(
        "xhh extract: 中文序号负面标题/负面短词/标签清单不被清洗流程吞掉",
        "真实皮肤纹理" in _xhh_cn_neg["positive"]
        and "低清晰度" in _xhh_cn_neg["negative"]
        and "塑料皮肤" not in _xhh_cn_neg["positive"]
        and "负面提示词" not in _xhh_cn_neg["negative"]
        and "沙发上" in _xhh_short_neg["positive"]
        and "播放按钮" in _xhh_short_neg["negative"]
        and "界面UI" in _xhh_short_neg["negative"]
        and "播放按钮" not in _xhh_short_neg["positive"]
        and "负面短词" not in _xhh_short_neg["negative"],
        f"{str(_xhh_cn_neg)[:130]} | {str(_xhh_short_neg)[:130]}",
    )
    check(
        "xhh extract: 帖子前言/元信息剔除且中段分类标签不吞前面的正向正文",
        "商业时尚摄影质感" in _xhh_meta_label["positive"]
        and "白色蕾丝长裙" in _xhh_meta_label["positive"]
        and "低清晰度" in _xhh_meta_label["negative"]
        and all(
            word not in _xhh_meta_label["positive"] + _xhh_meta_label["negative"]
            for word in ("写在前面", "拖更", "图片生成来自", "分享如下")
        )
        and "负面提示词" not in _xhh_meta_label["negative"],
        str(_xhh_meta_label)[:220],
    )

    # ---- 限流：账户级失败桶只用于观察/退避，绝不能在验密前拦住正确密码 ----
    for source_ip in ("203.0.113.10", "203.0.113.11"):
        for index in range(5):
            jcall(
                f"{PUB}/workbench/api/login",
                "POST",
                {"username": "admin", "password": "wrong-cross-source"},
                # 公网反代把真实地址追加在 X-Forwarded-For 末尾；客户端伪造的前缀不能换来源桶
                headers={"X-Forwarded-For": f"198.51.100.{index}, {source_ip}"},
            )
        status_extra, _ = jcall(
            f"{PUB}/workbench/api/login",
            "POST",
            {"username": "admin", "password": "wrong-cross-source"},
            headers={"X-Forwarded-For": f"198.51.100.200, {source_ip}"},
        )
        check(
            f"auth: 伪造 XFF 前缀不绕过来源限流 {source_ip}",
            status_extra == 429,
            str(status_extra),
        )
    status, raw, headers = call_full(
        f"{PUB}/workbench/api/login",
        "POST",
        {"username": "admin", "password": ADMIN_PASSWORD},
        headers={"X-Forwarded-For": "198.51.100.201, 203.0.113.12"},
    )
    fresh_admin_session = session_of(headers)
    check(
        "auth: 多来源失败后正确密码仍可登录并清除计数",
        status == 200 and bool(fresh_admin_session),
        f"{status} {raw[:80]}",
    )

    # 不存在的用户名也必须记录账户级失败桶并进入同样的退避，不能靠耗时枚举真实账号
    for source_ip in ("203.0.113.20", "203.0.113.21"):
        for _ in range(5):
            jcall(
                f"{PUB}/workbench/api/login",
                "POST",
                {"username": "ghost-user-not-exist", "password": "wrong-ghost"},
                headers={"X-Forwarded-For": source_ip},
            )
    started = time.time()
    status, _ = jcall(
        f"{PUB}/workbench/api/login",
        "POST",
        {"username": "ghost-user-not-exist", "password": "wrong-ghost"},
        headers={"X-Forwarded-For": "203.0.113.22"},
    )
    ghost_elapsed = time.time() - started
    check(
        "auth: 不存在用户名同样进入账户级退避",
        status == 401 and ghost_elapsed >= 0.5,
        f"{status} {ghost_elapsed:.2f}s",
    )

    fresh_admin_h = {"Cookie": f"wb_session={fresh_admin_session}"}

    # ---- manifest/图标登录前可访问（PWA 安装与离线壳需要） ----
    status, raw, _ = call_full(f"{BASE}/workbench/manifest.webmanifest", local_auth=False)
    check("gate: 登录前 manifest 可访问", status == 200 and b"ComfyUI" in raw, str(status))

    # ---- 提示词主题：保存/修改自动调用本地 Ollama 分类（假 Ollama 桩），批量补全 ----
    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "theme_owner", "password": "theme1234", "role": "user", "templates": ["tpl1"]},
        headers=fresh_admin_h,
    )
    theme_owner_id = (data.get("account") or {}).get("id") or ""
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "theme_owner", "password": "theme1234"}
    )
    theme_owner_h = {"Cookie": f"wb_session={session_of(headers)}"}
    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "theme_other", "password": "theme5678", "role": "user", "templates": []},
        headers=fresh_admin_h,
    )
    theme_other_id = (data.get("account") or {}).get("id") or ""
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "theme_other", "password": "theme5678"}
    )
    theme_other_h = {"Cookie": f"wb_session={session_of(headers)}"}
    check(
        "themes: 准备测试账户",
        bool(theme_owner_id) and bool(theme_other_id) and "wb_session=" in theme_owner_h["Cookie"],
    )

    status, data = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=fresh_admin_h)
    theme_catalog = [item.get("label") for item in data.get("themes") or []]
    check(
        "themes: 提示词接口附带固定主题目录",
        status == 200 and len(theme_catalog) == 15 and "人像写真" in theme_catalog and "通用" in theme_catalog,
        str(theme_catalog),
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "古风 测试人物", "label": "共享古风主题", "kind": "positive", "shared": True,
         "categories": [{"key": "character", "text": "古风 测试人物"}]},
        headers=fresh_admin_h,
    )
    shared_theme_pid = (data.get("prompt") or {}).get("id") or ""
    shared_theme_prompt = data.get("prompt") or {}
    deadline = time.time() + 3
    while time.time() < deadline and "古风国风" not in (shared_theme_prompt.get("themes") or []):
        time.sleep(0.05)
        _, listed = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=fresh_admin_h)
        shared_theme_prompt = next((p for p in listed.get("prompts") or [] if p.get("id") == shared_theme_pid), {})
    check(
        "themes: 准备共享可抽主题提示词",
        bool(shared_theme_pid) and shared_theme_prompt.get("themes") == ["古风国风"],
        str(shared_theme_prompt)[:200],
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "25岁女性，人像写真，身穿白色衬衫，室内卧室，50mm镜头，柔和自然光，照片级摄影",
         "label": "主题自动分类", "kind": "positive", "shared": False},
        headers=theme_owner_h,
    )
    theme_prompt = data.get("prompt") or {}
    theme_pid = theme_prompt.get("id") or ""
    deadline = time.time() + 3
    while time.time() < deadline and "人像写真" not in (theme_prompt.get("themes") or []):
        time.sleep(0.05)
        _, listed = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=theme_owner_h)
        theme_prompt = next((p for p in listed.get("prompts") or [] if p.get("id") == theme_pid), {})
    check(
        "themes: 保存提示词后自动打主题标签",
        status in (200, 201) and bool(theme_pid)
        and "人像写真" in (theme_prompt.get("themes") or [])
        and theme_prompt.get("themed") is True,
        f"{status} {theme_prompt}",
    )

    # 主题分类后台任务结束后必须主动释放模型，不能让它沉默占着显存到 5 分钟保活
    deadline = time.time() + 3
    _, ollama_stats = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    while time.time() < deadline and ollama_stats.get("loaded"):
        time.sleep(0.05)
        _, ollama_stats = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    check(
        "ollama: 主题分类完成后自动卸载模型",
        not ollama_stats.get("loaded") and int(ollama_stats.get("generate", 0)) >= 1,
        str(ollama_stats)[:200],
    )
    status, data = jcall(
        f"{EXT}/workbench/api/generate", "POST",
        {"template_id": "tpl1", "params": {"3.steps": 8}, "batch": 1},
        headers=theme_owner_h,
    )
    unload_run_id = data.get("run_id") or ""
    unload_detail = {}
    for _ in range(40):
        _, unload_detail = jcall(f"{EXT}/workbench/api/runs/{unload_run_id}", headers=theme_owner_h)
        if (unload_detail.get("run") or {}).get("status") in ("done", "error", "partial", "cancelled"):
            break
        time.sleep(0.25)
    _, ollama_after = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    with sqlite3.connect(DB) as conn:
        conn.execute("DELETE FROM runs WHERE id=?", (unload_run_id,))
        conn.commit()
    check(
        "ollama: 主题分类后提交生成正常且模型保持未加载",
        status == 200 and (unload_detail.get("run") or {}).get("status") == "done"
        and not ollama_after.get("loaded"),
        f"{status} run={unload_detail.get('run', {}).get('status')} stats={ollama_after}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts/{theme_pid}",
        "PATCH",
        {"text": "美食静物特写，85mm镜头，暖光"},
        headers=theme_owner_h,
    )
    updated_prompt = data.get("prompt") or {}
    deadline = time.time() + 3
    while time.time() < deadline and "美食静物" not in (updated_prompt.get("themes") or []):
        time.sleep(0.05)
        _, listed = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=theme_owner_h)
        updated_prompt = next((p for p in listed.get("prompts") or [] if p.get("id") == theme_pid), {})
    check(
        "themes: 修改正文后重置并重新自动分类",
        status == 200 and updated_prompt.get("themes") == ["美食静物"] and updated_prompt.get("themed") is True,
        f"{status} {updated_prompt}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "主题键测试", "label": "主题键映射", "kind": "positive", "shared": False,
         "categories": [{"key": "character", "text": "主题键测试"}]},
        headers=theme_owner_h,
    )
    key_prompt = data.get("prompt") or {}
    deadline = time.time() + 3
    while time.time() < deadline and not key_prompt.get("themes"):
        time.sleep(0.05)
        _, listed = jcall(f"{EXT}/workbench/api/prompts?kind=positive", headers=theme_owner_h)
        key_prompt = next((p for p in listed.get("prompts") or [] if p.get("id") == key_prompt.get("id")), key_prompt)
    check(
        "themes: 模型返回英文 key/非法标签时归一为最多 3 个合法主题",
        key_prompt.get("themes") == ["人像写真", "夏日海边", "冬日雪景"],
        str(key_prompt)[:200],
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "lowres, bad hands, watermark", "label": "主题反向默认", "kind": "negative", "shared": False},
        headers=theme_owner_h,
    )
    neg_prompt = data.get("prompt") or {}
    check(
        "themes: 反向提示词直接归为通用主题",
        status in (200, 201) and neg_prompt.get("themes") == ["通用"] and neg_prompt.get("themed") is True,
        str(neg_prompt)[:200],
    )

    # 分类任务在途时提示词被改成反向：旧分类结果不能覆盖新的「通用」状态
    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "延迟主题测试", "label": "在途改反向", "kind": "positive", "shared": False,
         "categories": [{"key": "character", "text": "延迟主题测试"}]},
        headers=theme_owner_h,
    )
    delayed_pid = (data.get("prompt") or {}).get("id") or ""
    status, data = jcall(
        f"{EXT}/workbench/api/prompts/{delayed_pid}",
        "PATCH",
        {"kind": "negative"},
        headers=theme_owner_h,
    )
    time.sleep(1.5)
    _, listed_neg = jcall(f"{EXT}/workbench/api/prompts?kind=negative", headers=theme_owner_h)
    delayed_row = next((p for p in listed_neg.get("prompts") or [] if p.get("id") == delayed_pid), {})
    check(
        "themes: 在途旧分类任务不会覆盖已改反向的通用主题",
        status == 200 and delayed_row.get("themes") == ["通用"] and delayed_row.get("themed") is True,
        str(delayed_row)[:200],
    )

    status, _ = jcall(f"{EXT}/workbench/api/prompts/themes/status", headers=theme_owner_h)
    check("themes: 普通账号不能看主题任务状态", status == 403, str(status))
    status, data = jcall(f"{EXT}/workbench/api/prompts/themes/classify", "POST", {}, headers=theme_owner_h)
    check("themes: 普通账号不能触发批量分类", status == 403, str(status))
    status, data = jcall(f"{EXT}/workbench/api/prompts/themes/status", headers=fresh_admin_h)
    check(
        "themes: 管理员可看主题任务状态",
        status == 200 and data.get("total", 0) >= 3 and isinstance(data.get("themes"), list),
        str(data)[:200],
    )
    status, data = jcall(f"{EXT}/workbench/api/prompts/themes/classify", "POST", {}, headers=fresh_admin_h)
    check("themes: 管理员可触发主题补全任务", status == 200 and data.get("started") is True, str(data)[:120])
    deadline = time.time() + 5
    status_data = {}
    while time.time() < deadline:
        _, status_data = jcall(f"{EXT}/workbench/api/prompts/themes/status", headers=fresh_admin_h)
        if not (status_data.get("job") or {}).get("running") and status_data.get("pending") == 0:
            break
        time.sleep(0.05)
    check(
        "themes: 批量补全把未分类提示词补齐",
        status_data.get("pending") == 0 and not (status_data.get("job") or {}).get("running"),
        str(status_data)[:240],
    )

    _, title_before = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    status, data = jcall(
        f"{EXT}/workbench/api/title", "POST",
        {"text": "雨夜霓虹下的银发少女，黑色皮衣，透明雨伞", "kind": "positive"},
        headers=theme_owner_h,
    )
    _, title_after = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    check(
        "ollama: 标题接口正向生效",
        status == 200 and data.get("title") == "测试标题" and data.get("model") == "test-model",
        f"{status} {str(data)[:120]}",
    )
    check(
        "ollama: 标题接口单次请求后立即卸载模型",
        not title_after.get("loaded")
        and int(title_after.get("keep_alive_zero", 0)) > int(title_before.get("keep_alive_zero", 0)),
        f"{title_before} -> {title_after}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/title", "POST",
        {"text": "多余手指，肢体畸形，塑料皮肤，水印文字", "kind": "negative"},
        headers=theme_owner_h,
    )
    _, neg_title_after = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    check(
        "ollama: 标题接口反向使用反向命名提示",
        status == 200 and data.get("title") == "反向测试标题",
        f"{status} {str(data)[:120]}",
    )
    check(
        "ollama: 反向标题请求后模型同样不常驻",
        not neg_title_after.get("loaded"),
        str(neg_title_after)[:160],
    )
    status, data = jcall(
        f"{EXT}/workbench/api/expand", "POST",
        {"tags": "1girl, solo, red eyes, white dress"},
        headers=theme_owner_h,
    )
    _, expand_after = jcall(f"{BASE}/__ollama/__stats", headers=theme_owner_h)
    expanded = {item.get("key"): item.get("text") for item in data.get("categories") or []}
    check(
        "ollama: 反推标签扩写返回九大分类",
        status == 200 and set(expanded) == {
            "character", "clothing", "pose", "action", "expression", "scene", "camera", "lighting", "style",
        } and "测试人物描述" in (data.get("prompt") or ""),
        f"{status} {str(data)[:180]}",
    )
    check(
        "ollama: 扩写请求完成后立即卸载模型",
        not expand_after.get("loaded"),
        str(expand_after)[:160],
    )

    # ---- 主题搭配包：CRUD / 权限 / 抽卡（按分类随机 + 补充）----
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "", "positive_text": "【人物】25岁女性"},
        headers=theme_owner_h,
    )
    check("packs: 空名称拒绝", status == 400, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "越权模板", "template": "demo", "positive_text": "【人物】25岁女性"},
        headers=theme_other_h,
    )
    check("packs: 无权访问的模板不能建包", status == 403, f"{status} {str(data)[:120]}")

    pack_tpl = "demo"
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {
            "name": "室内人像搭配",
            "template": pack_tpl,
            "slots": {
                "character": [{"text": "25岁女性"}],
                "clothing": [{"text": "白色衬衫"}, {"text": "黑色连衣裙"}],
                "pose": [{"text": "自然站立"}],
                "scene": [{"text": "室内卧室"}, {"text": "夏日海边"}],
                "camera": [{"text": "50mm镜头"}],
            },
            "supplements": ["高画质，8k"],
        },
        headers=theme_owner_h,
    )
    pack = data.get("pack") or {}
    pack_id = pack.get("id") or ""
    slot_labels = [slot.get("label") for slot in pack.get("slots") or []]
    check(
        "packs: 创建搭配包并返回完整分类槽位",
        status == 201 and bool(pack_id) and "人物" in slot_labels and "场景环境" in slot_labels
        and pack.get("supplements") == ["高画质，8k"] and pack.get("can_manage") is True,
        f"{status} {str(pack)[:240]}",
    )

    status, data = jcall(f"{EXT}/workbench/api/prompt-packs", headers=theme_other_h)
    other_pack_ids = [item.get("id") for item in data.get("packs") or []]
    other_theme_options = {item.get("label"): item for item in data.get("library_themes") or []}
    check(
        "packs: 非共享搭配包对其他账号不可见",
        status == 200 and pack_id not in other_pack_ids,
        f"{status} {other_pack_ids}",
    )
    check(
        "themes: 无需保存搭配包即可获取词库可用主题",
        status == 200 and "古风国风" in other_theme_options
        and other_theme_options["古风国风"].get("count", 0) >= 1
        and bool(other_theme_options["古风国风"].get("categories")),
        str(other_theme_options)[:240],
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/draw", "POST", {"template_id": "tpl1"}, headers=theme_other_h
    )
    check(
        "themes: 没有搭配包时随机主题可直接从词库主题抽卡",
        status == 200 and data.get("pack") is None and bool(data.get("theme"))
        and bool(data.get("positive")),
        f"{status} {str(data)[:200]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/draw",
        "POST",
        {"template_id": "tpl1", "theme": "古风国风"},
        headers=theme_other_h,
    )
    check(
        "themes: 指定词库主题抽卡只取该主题片段且无需搭配包",
        status == 200 and data.get("pack") is None and data.get("theme") == "古风国风"
        and data.get("positive") == "【人物】古风 测试人物",
        f"{status} {str(data)[:220]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/draw",
        "POST",
        {"template_id": "tpl1", "theme": "不存在的主题"},
        headers=theme_other_h,
    )
    check("themes: 不存在的抽卡主题返回 404", status == 404, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/draw", "POST", {"pack_id": pack_id}, headers=theme_other_h
    )
    check("packs: 不能抽取别人的私有搭配包", status == 403, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}", "PATCH", {"name": "偷改"}, headers=theme_other_h
    )
    check("packs: 看不见的包改名返回 404", status == 404, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}", "DELETE", headers=theme_other_h
    )
    check("packs: 看不见的包删除返回 404", status == 404, f"{status} {str(data)[:120]}")

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/draw",
        "POST",
        {"template_id": "tpl1", "exclude": ["室内卧室"]},
        headers=theme_owner_h,
    )
    drawn = data.get("items") or []
    drawn_texts = {item.get("category"): item.get("text") for item in drawn}
    drawn_labels = {item.get("label") for item in drawn}
    drawn_positive = data.get("positive", "")
    check(
        "packs: 一键抽卡按当前工作流匹配搭配包，每类抽一条并避开排除项",
        status == 200 and (data.get("pack") or {}).get("id") == pack_id
        and drawn_texts.get("scene") == "夏日海边"
        and len(drawn_texts) == 5
        and drawn_labels == {"人物", "服装配饰", "姿势", "场景环境", "镜头构图"}
        and drawn_positive.endswith("高画质，8k")
        and "【场景环境】夏日海边" in drawn_positive,
        f"{status} {str(data)[:300]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "抽卡回存验证", "template": pack_tpl, "positive_text": drawn_positive},
        headers=theme_owner_h,
    )
    roundtrip_pack = data.get("pack") or {}
    roundtrip_slots = {
        slot.get("category"): [item.get("text") for item in slot.get("items") or []]
        for slot in roundtrip_pack.get("slots") or []
    }
    check(
        "packs: 抽卡结果再存为搭配时补充词不并入最后一个分类",
        status == 201 and roundtrip_pack.get("supplements") == ["高画质，8k"]
        and roundtrip_slots.get("scene") == [drawn_texts.get("scene")]
        and roundtrip_slots.get("clothing") == [drawn_texts.get("clothing")]
        and set(roundtrip_slots) == {"character", "clothing", "pose", "scene", "camera"},
        f"{status} {str(roundtrip_pack)[:300]}",
    )
    roundtrip_pack_id = roundtrip_pack.get("id") or ""
    if roundtrip_pack_id:
        jcall(f"{EXT}/workbench/api/prompt-packs/{roundtrip_pack_id}", "DELETE", headers=theme_owner_h)

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}",
        "PATCH",
        {"supplements": ["高画质，8k", "电影感"]},
        headers=theme_owner_h,
    )
    supplement_patch = data.get("pack") or {}
    check(
        "packs: 仅更新补充词时保留原分类槽位",
        status == 200 and supplement_patch.get("supplements") == ["高画质，8k", "电影感"]
        and len(supplement_patch.get("slots") or []) == 5,
        f"{status} {str(supplement_patch)[:240]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}",
        "PATCH",
        {"name": "室内人像搭配 v2", "slots": {
            "character": [{"text": "25岁女性"}],
            "scene": [{"text": "室内卧室"}],
        }},
        headers=theme_owner_h,
    )
    patched_pack = data.get("pack") or {}
    check(
        "packs: 拥有者可编辑搭配包",
        status == 200 and patched_pack.get("name") == "室内人像搭配 v2"
        and [slot.get("category") for slot in patched_pack.get("slots") or []] == ["character", "scene"],
        f"{status} {str(patched_pack)[:200]}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}", "PATCH", {"shared": True}, headers=theme_owner_h
    )
    check("packs: 普通账号不能把搭配包设为共享", status == 403, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}", "PATCH", {"shared": True}, headers=fresh_admin_h
    )
    check("packs: 管理员可共享搭配包", status == 200 and (data.get("pack") or {}).get("shared") is True, f"{status}")
    status, data = jcall(f"{EXT}/workbench/api/prompt-packs", headers=theme_other_h)
    shared_ids = [item.get("id") for item in data.get("packs") or []]
    check("packs: 共享后其他账号可见", status == 200 and pack_id in shared_ids, str(shared_ids))
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}", "PATCH", {"name": "越权"}, headers=theme_other_h
    )
    check("packs: 共享包非拥有者不能修改", status == 403, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{pack_id}", "DELETE", headers=theme_other_h
    )
    check("packs: 共享包非拥有者不能删除", status == 403, f"{status} {str(data)[:120]}")
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/draw", "POST", {"pack_id": pack_id}, headers=theme_other_h
    )
    check(
        "packs: 共享包可被其他账号抽取",
        status == 200 and bool(data.get("positive")) and (data.get("pack") or {}).get("id") == pack_id,
        f"{status} {str(data)[:160]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "文本解析搭配", "positive_text": "【人物】30岁男性\n【服装配饰】黑色西装\n【补充】影棚布光"},
        headers=theme_owner_h,
    )
    text_pack = data.get("pack") or {}
    text_slots = {slot.get("category"): slot for slot in text_pack.get("slots") or []}
    check(
        "packs: 支持从带【分类】标记的文本解析搭配包",
        status == 201 and set(text_slots) == {"character", "clothing"}
        and text_pack.get("supplements") == ["影棚布光"],
        f"{status} {str(text_pack)[:200]}",
    )
    text_pack_id = text_pack.get("id") or ""
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs/{text_pack_id}", "DELETE", headers=theme_owner_h
    )
    check("packs: 拥有者可删除搭配包", status == 200 and data.get("ok") is True, f"{status}")
    status, data = jcall(f"{EXT}/workbench/api/prompt-packs", headers=fresh_admin_h)
    remaining_pack_ids = [item.get("id") for item in data.get("packs") or []]
    check(
        "packs: 删除后列表不再包含",
        status == 200 and text_pack_id not in remaining_pack_ids,
        f"{status} {remaining_pack_ids}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "仅补充词搭配", "supplements": ["高画质", "电影感"]},
        headers=theme_owner_h,
    )
    only_supp = data.get("pack") or {}
    check(
        "packs: 支持只含固定补充词的搭配包",
        status == 201 and (only_supp.get("slots") or []) == []
        and only_supp.get("supplements") == ["高画质", "电影感"],
        f"{status} {str(only_supp)[:200]}",
    )
    if only_supp.get("id"):
        jcall(f"{EXT}/workbench/api/prompt-packs/{only_supp.get('id')}", "DELETE", headers=theme_owner_h)

    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "前缀文本搭配", "positive_text": "前置说明\n【人物】35岁男性\n【服装配饰】风衣"},
        headers=theme_owner_h,
    )
    prefix_pack = data.get("pack") or {}
    prefix_slots = {slot.get("category"): slot for slot in prefix_pack.get("slots") or []}
    check(
        "packs: 【分类】标记前的文本不会丢失",
        status == 201 and prefix_pack.get("supplements") == ["前置说明"]
        and (prefix_slots.get("character", {}).get("items") or [{}])[0].get("text") == "35岁男性"
        and (prefix_slots.get("clothing", {}).get("items") or [{}])[0].get("text") == "风衣",
        f"{status} {str(prefix_pack)[:240]}",
    )
    if prefix_pack.get("id"):
        jcall(f"{EXT}/workbench/api/prompt-packs/{prefix_pack.get('id')}", "DELETE", headers=theme_owner_h)
    # 清理共享包与测试账户的提示词，后面备份回归会单独重建一份
    jcall(f"{EXT}/workbench/api/prompt-packs/{pack_id}", "DELETE", headers=fresh_admin_h)
    if shared_theme_pid:
        jcall(f"{EXT}/workbench/api/prompts/{shared_theme_pid}", "DELETE", headers=fresh_admin_h)
    for kind in ("positive", "negative"):
        _, listed = jcall(f"{EXT}/workbench/api/prompts?kind={kind}", headers=theme_owner_h)
        for row in listed.get("prompts") or []:
            if row.get("can_manage"):
                jcall(f"{EXT}/workbench/api/prompts/{row.get('id')}", "DELETE", headers=theme_owner_h)
    jcall(f"{EXT}/workbench/api/accounts/{theme_owner_id}", "DELETE", headers=fresh_admin_h)
    jcall(f"{EXT}/workbench/api/accounts/{theme_other_id}", "DELETE", headers=fresh_admin_h)

    # ---- 备份往返保留提示词 disabled / owner / shared 与收藏，且不再导出明文令牌 ----
    backup_dir = os.path.join(HOME, "user", "workbench", "backups")
    backups_before = set(os.listdir(backup_dir)) if os.path.isdir(backup_dir) else set()
    status, data = jcall(
        f"{EXT}/workbench/api/backup", "POST",
        {"version": "not-a-number", "templates": [], "prompts": [], "favorites": []},
        headers=fresh_admin_h,
    )
    backups_after = set(os.listdir(backup_dir)) if os.path.isdir(backup_dir) else set()
    check(
        "backup: 非法版本号返回 400 且不会先生成预恢复备份",
        status == 400 and data.get("ok") is False and backups_before == backups_after,
        f"{status} {str(data)[:120]} before={len(backups_before)} after={len(backups_after)}",
    )
    status, data = jcall(
        f"{EXT}/workbench/api/backup", "POST",
        {"version": 3, "templates": {"bad": True}, "prompts": [], "favorites": []},
        headers=fresh_admin_h,
    )
    check(
        "backup: 字段类型不对返回 400",
        status == 400 and data.get("ok") is False,
        f"{status} {str(data)[:120]}",
    )

    with sqlite3.connect(DB) as conn:
        conn.execute(
            "INSERT OR REPLACE INTO templates(id,name,prompt_json,manifest_json,created_at,updated_at,source,sync_hash)"
            " VALUES('tpl-broken-json','broken','{','{\"params\":[]}',?,?,?,?)",
            (time.time(), time.time(), "test", "broken"),
        )
        conn.commit()
    status, data = jcall(
        f"{EXT}/workbench/api/generate", "POST",
        {"template_id": "tpl-broken-json", "params": {}, "batch": 1},
        headers=fresh_admin_h,
    )
    with sqlite3.connect(DB) as conn:
        dangling = conn.execute("SELECT COUNT(*) FROM runs WHERE template_id='tpl-broken-json'").fetchone()[0]
        conn.execute("DELETE FROM templates WHERE id='tpl-broken-json'")
        conn.commit()
    check(
        "generate: 模板 JSON 损坏时直接报错且不产生悬挂任务",
        status == 500 and data.get("ok") is False and dangling == 0,
        f"{status} dangling={dangling} {str(data)[:120]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "backup-preserve-probe lowres blurry", "label": "备份保留", "kind": "negative", "shared": True},
        headers=fresh_admin_h,
    )
    keep_pid = (data.get("prompt") or {}).get("id") or ""
    status, _ = jcall(
        f"{EXT}/workbench/api/prompts/{keep_pid}", "PATCH", {"shared": False}, headers=fresh_admin_h
    )
    status, _ = jcall(
        f"{EXT}/workbench/api/prompts/bulk", "POST", {"action": "disable", "ids": [keep_pid]}, headers=fresh_admin_h
    )
    fav_key_probe = "output/image/2026-12-09/b.png"
    status, data = jcall(
        f"{EXT}/workbench/api/favorites", "POST",
        {"filename": "b.png", "subfolder": "image/2026-12-09", "type": "output", "on": True},
        headers=fresh_admin_h,
    )
    deadline = time.time() + 3
    keep_theme_row = None
    while time.time() < deadline:
        with sqlite3.connect(DB) as conn:
            keep_theme_row = conn.execute(
                "SELECT themes, themed_at FROM prompts WHERE id=?", (keep_pid,)
            ).fetchone()
        if keep_theme_row and float(keep_theme_row[1] or 0) > 0:
            break
        time.sleep(0.05)
    status, data = jcall(
        f"{EXT}/workbench/api/prompt-packs",
        "POST",
        {"name": "备份搭配", "positive_text": "【人物】25岁女性\n【场景环境】室内卧室\n【补充】高画质，8k"},
        headers=fresh_admin_h,
    )
    backup_pack_id = (data.get("pack") or {}).get("id") or ""
    check(
        "backup: 准备测试提示词 / 收藏 / 搭配包",
        bool(keep_pid) and bool(backup_pack_id) and bool(keep_theme_row and keep_theme_row[0] != "[]")
        and status == 201,
        f"{keep_pid} {backup_pack_id} {keep_theme_row} {status}",
    )
    status, raw = call(f"{EXT}/workbench/api/backup", headers=fresh_admin_h)
    payload = json.loads(raw)
    check(
        "backup: v4 不导出 devices/tokens 等凭据",
        payload.get("version") == 4 and "devices" not in payload and "tokens" not in payload
        and "prompts" in payload and "packs" in payload,
        str(sorted(payload.keys())),
    )
    stored_prompt = next((item for item in payload.get("prompts") or [] if item.get("id") == keep_pid), None)
    stored_pack = next((item for item in payload.get("packs") or [] if item.get("id") == backup_pack_id), None)
    check(
        "backup: 导出保留 disabled / owner / 主题与搭配包",
        bool(stored_prompt) and stored_prompt.get("disabled") is True
        and stored_prompt.get("owner") == f"acct:{admin_id}"
        and stored_prompt.get("themes") == ["通用"]
        and bool(stored_pack) and stored_pack.get("name") == "备份搭配"
        and stored_pack.get("supplements") == ["高画质，8k"],
        f"{str(stored_prompt)[:160]} / {str(stored_pack)[:160]}",
    )
    with sqlite3.connect(DB) as conn:
        conn.execute("DELETE FROM prompts WHERE id=?", (keep_pid,))
        conn.execute("DELETE FROM favorites WHERE key=?", (fav_key_probe,))
        conn.execute("DELETE FROM prompt_packs WHERE id=?", (backup_pack_id,))
        conn.commit()
    status, data = jcall(f"{EXT}/workbench/api/backup", "POST", payload, headers=fresh_admin_h)
    check("backup: 再次导入成功", status == 200 and data.get("ok"), f"{status} {str(data)[:120]}")
    with sqlite3.connect(DB) as conn:
        row = conn.execute(
            "SELECT disabled, owner, shared, themes, themed_at FROM prompts WHERE id=?", (keep_pid,)
        ).fetchone()
        fav = conn.execute("SELECT owner FROM favorites WHERE key=?", (fav_key_probe,)).fetchone()
        pack_row = conn.execute(
            "SELECT name, owner, shared, slots_json FROM prompt_packs WHERE id=?", (backup_pack_id,)
        ).fetchone()
        conn.execute("DELETE FROM prompts WHERE id=?", (keep_pid,))
        conn.execute("DELETE FROM favorites WHERE key=?", (fav_key_probe,))
        conn.execute("DELETE FROM prompt_packs WHERE id=?", (backup_pack_id,))
        conn.commit()
    try:
        restored_pack_slots = json.loads(pack_row[3] or "{}") if pack_row else {}
    except (TypeError, ValueError):
        restored_pack_slots = {}
    check(
        "backup: 恢复保留 disabled / owner / shared / 主题与搭配包",
        row is not None and row[0] == 1 and row[1] == f"acct:{admin_id}" and row[2] == 0
        and row[3] == '["通用"]' and float(row[4] or 0) > 0
        and fav is not None and fav[0] == f"acct:{admin_id}"
        and pack_row is not None and pack_row[0] == "备份搭配" and pack_row[1] == f"acct:{admin_id}"
        and (restored_pack_slots.get("supplements") or []) == ["高画质，8k"]
        and (restored_pack_slots.get("slots") or {}).get("scene"),
        f"row={row} fav={fav} pack={pack_row}",
    )

    v3_pid = "v3legacyprobe"
    status, data = jcall(
        f"{EXT}/workbench/api/backup",
        "POST",
        {
            "version": 3,
            "templates": [],
            "prompts": [{
                "id": v3_pid,
                "text": "v3 legacy negative probe",
                "label": "v3兼容",
                "kind": "negative",
                "template": "",
                "owner": None,
                "shared": False,
                "disabled": False,
                "created_at": time.time() - 100,
            }],
            "favorites": [],
        },
        headers=fresh_admin_h,
    )
    with sqlite3.connect(DB) as conn:
        v3_row = conn.execute(
            "SELECT themes, themed_at FROM prompts WHERE id=?", (v3_pid,)
        ).fetchone()
        conn.execute("DELETE FROM prompts WHERE id=?", (v3_pid,))
        conn.commit()
    check(
        "backup: v3 旧备份（无 themes/packs）仍可导入且主题留空待补",
        status == 200 and data.get("ok") is True
        and v3_row is not None and v3_row[0] == "[]" and float(v3_row[1] or 0) == 0,
        f"{status} {v3_row} {str(data)[:120]}",
    )

    # ---- 管理员删除图片接口只能删 output 图片，不能删任意文本文件 ----
    junk_path = os.path.join(OUT, "not-an-image.txt")
    with open(junk_path, "w", encoding="utf-8") as handle:
        handle.write("keep me")
    status, data = jcall(
        f"{EXT}/workbench/api/images/delete", "POST",
        {"items": [{"filename": "not-an-image.txt", "subfolder": "", "type": "output"}]},
        headers=fresh_admin_h,
    )
    check(
        "images: 管理员删除接口拒绝非图片文件且文件仍在",
        status == 400 and os.path.isfile(junk_path),
        f"{status} exists={os.path.isfile(junk_path)}",
    )
    try:
        os.remove(junk_path)
    except OSError:
        pass

    # ---- 删图不能把仍在执行/排队的 run 行删掉，否则后续出图记录会丢失 ----
    active_png = os.path.join(OUT, "image", "2026-12-09", "active-delete.png")
    with open(active_png, "wb") as handle:
        handle.write(b"\x89PNG\r\n\x1a\n" + b"0" * 128)
    active_items = [
        {"index": 0, "status": "done", "prompt_id": "p1", "images": [
            {"filename": "active-delete.png", "subfolder": "image/2026-12-09", "type": "output"}
        ], "error": None},
        {"index": 1, "status": "running", "prompt_id": "p2", "images": [], "error": None},
    ]
    with sqlite3.connect(DB) as conn:
        conn.execute(
            "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
            " VALUES(?,?,?,?,?,?,?,?,?,?)",
            ("active-delete-run", "tpl1", "demo", "{}", "running", json.dumps(active_items),
             time.time(), None, f"acct:{admin_id}", ""),
        )
        conn.commit()
    status, data = jcall(
        f"{EXT}/workbench/api/images/delete", "POST",
        {"items": [{"filename": "active-delete.png", "subfolder": "image/2026-12-09", "type": "output"}]},
        headers=fresh_admin_h,
    )
    with sqlite3.connect(DB) as conn:
        row = conn.execute("SELECT status, items_json FROM runs WHERE id='active-delete-run'").fetchone()
        conn.execute("DELETE FROM runs WHERE id='active-delete-run'")
        conn.commit()
    active_remaining = json.loads(row[1]) if row else []
    check(
        "images: 删除活跃批次的已出图不会删掉 run 行",
        status == 200 and data.get("removed") == 1 and row is not None and row[0] == "running"
        and len(active_remaining) == 2 and active_remaining[0].get("images") == [],
        f"{status} row={row and row[0]} items={active_remaining}",
    )
    try:
        if os.path.exists(active_png):
            os.remove(active_png)
    except OSError:
        pass

    # ---- 重启残留的幽灵任务：取消必须直接落库终态，不再永远运行 ----
    with sqlite3.connect(DB) as conn:
        conn.execute(
            "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
            " VALUES(?,?,?,?,?,?,?,?,?,?)",
            ("broken-items-run", "tpl1", "demo", "{}", "error", "{not-json", time.time(), time.time(), "", ""),
        )
        conn.commit()
    status, listed_broken = jcall(f"{BASE}/workbench/api/runs?limit=10", headers=fresh_admin_h)
    broken_row = next((item for item in listed_broken.get("runs") or [] if item.get("id") == "broken-items-run"), None)
    status2, detail_broken = jcall(f"{BASE}/workbench/api/runs/broken-items-run", headers=fresh_admin_h)
    check(
        "runs: 损坏的 items_json 不会让列表/详情接口 500",
        status == 200 and broken_row is not None and broken_row.get("batch") == 0
        and status2 == 200 and (detail_broken.get("run") or {}).get("items") == [],
        f"{status} {status2} {str(detail_broken)[:160]}",
    )
    with sqlite3.connect(DB) as conn:
        conn.execute("DELETE FROM runs WHERE id='broken-items-run'")
        conn.commit()

    stale_items = [
        {"index": 0, "status": "running", "prompt_id": "ghost1", "images": [], "error": None},
        {"index": 1, "status": "queued", "prompt_id": None, "images": [], "error": None},
    ]
    with sqlite3.connect(DB) as conn:
        conn.execute(
            "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr)"
            " VALUES(?,?,?,?,?,?,?,?,?,?)",
            ("ghost-run", "tpl1", "demo", "{}", "running", json.dumps(stale_items), time.time(), None, "", ""),
        )
        conn.commit()
    status, data = jcall(f"{BASE}/workbench/api/runs/ghost-run/cancel", "POST", {}, headers=fresh_admin_h)
    check("runs: 取消无活跃协程的残留任务直接落库", status == 200 and data.get("cancelled") is True and data.get("stale") is True, str(data))
    status, data = jcall(f"{BASE}/workbench/api/runs/ghost-run", headers=fresh_admin_h)
    ghost = data.get("run") or {}
    ghost_statuses = [item.get("status") for item in ghost.get("items") or []]
    check(
        "runs: 残留任务取消后状态为 cancelled 且所有项终态",
        status == 200 and ghost.get("status") == "cancelled" and ghost_statuses == ["cancelled", "cancelled"],
        str(ghost)[:160],
    )
    with sqlite3.connect(DB) as conn:
        conn.execute("DELETE FROM runs WHERE id='ghost-run'")
        conn.commit()

    # ---- 私有图片响应必须是 private/no-store，不能被共享缓存标成 public ----
    query = "filename=b.png&subfolder=image/2026-12-09&type=output"
    status, raw, headers = call_full(f"{EXT}/workbench/api/image?{query}&w=128", headers=fresh_admin_h)
    cc = {key.lower(): value for key, value in headers.items()}.get("cache-control", "")
    check(
        "image: 私有图片响应 no-store 且不是 public",
        "private" in cc and "no-store" in cc and "public" not in cc,
        f"{status} {cc}",
    )
    status, raw, headers = call_full(f"{EXT}/workbench/api/download?{query}", headers=fresh_admin_h)
    cc = {key.lower(): value for key, value in headers.items()}.get("cache-control", "")
    check(
        "download: 私有下载响应 no-store 且不是 public",
        "private" in cc and "no-store" in cc and "public" not in cc,
        f"{status} {cc}",
    )

    # ---- HTML 表单登录：账号会话不再依赖任何旧设备 Cookie ----
    class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None
    form_body = urllib.parse.urlencode(
        {"username": LOCAL_ADMIN_USER, "password": LOCAL_ADMIN_PASSWORD}
    ).encode()
    form_req = urllib.request.Request(
        f"{BASE}/workbench/_auth",
        data=form_body,
        headers={"Content-Type": "application/x-www-form-urlencoded"},
        method="POST",
    )
    form_status = 0
    form_cookie = ""
    form_loc = ""
    try:
        with urllib.request.build_opener(_NoRedirectHandler()).open(form_req, timeout=15) as form_resp:
            form_status = form_resp.status
    except urllib.error.HTTPError as exc:
        form_status = exc.code
        form_headers = {key.lower(): value for key, value in exc.headers.items()}
        form_loc = form_headers.get("location", "")
        form_cookie = session_of(exc.headers)
    check(
        "gate: HTML 表单登录成功并下发会话 Cookie",
        form_status == 302 and bool(form_cookie) and form_loc == "/workbench/",
        f"{form_status} {form_loc} {form_cookie[:8]}",
    )
    page_req = urllib.request.Request(
        f"{BASE}/workbench",
        headers={"Cookie": f"wb_session={form_cookie}"},
    )
    page_status = 0
    page_loc = ""
    try:
        with urllib.request.build_opener(_NoRedirectHandler()).open(page_req, timeout=15) as page_resp:
            page_status = page_resp.status
    except urllib.error.HTTPError as exc:
        page_status = exc.code
        page_loc = {key.lower(): value for key, value in exc.headers.items()}.get("location", "")
    check(
        "gate: 本页面统一重定向到 /workbench/（Service Worker scope 覆盖首页）",
        page_status == 302 and page_loc == "/workbench/",
        f"{page_status} {page_loc}",
    )

    # ---- 新增回归：提示词识别/分类、手动纠正、禁用、同步冲突、备份自动恢复、安全头、分页 ----
    import importlib.util as _ilu

    _pc_spec = _ilu.spec_from_file_location(
        "wb_prompt_classifier_test", os.path.join(HERE, "..", "prompt_classifier.py")
    )
    _pc = _ilu.module_from_spec(_pc_spec)
    _pc_spec.loader.exec_module(_pc)
    _pc_parts = dict(_pc.split_positive_prompt(
        "masterpiece, best quality, 1girl, standing, smile, classroom, from above, soft lighting, film grain"
    ))
    check(
        "prompt classifier: 英文常见标签可归入对应分类",
        {"character", "pose", "expression", "scene", "camera", "lighting", "style"} <= set(_pc_parts)
        and "1girl" in _pc_parts.get("character", "")
        and "from above" in _pc_parts.get("camera", "")
        and "masterpiece" in _pc_parts.get("style", ""),
        str(_pc_parts)[:240],
    )
    _pc_weighted = dict(_pc.split_positive_prompt("(masterpiece:1.2), (1girl:1.1), (smile:1.05)"))
    check(
        "prompt classifier: 括号权重标签仍可识别",
        {"character", "expression", "style"} <= set(_pc_weighted),
        str(_pc_weighted)[:160],
    )

    _xhh_short = _xhh.extract_prompt_fields("正向提示词：1girl, reading book\n反向提示词：blurry, lowres")
    _xhh_md = _xhh.extract_prompt_fields("**Negative Prompt:** lowres, watermark\n**Prompt:** 1girl, classroom, smile")
    _xhh_noneg = _xhh.extract_prompt_fields("不要文字，无水印，无标志，画面干净，1girl，微笑，教室")
    check(
        "xhh extract: 短正向标签提示词不因缺少信号词被丢弃",
        "1girl" in _xhh_short["positive"] and "blurry" in _xhh_short["negative"]
        and "classroom" in _xhh_md["positive"] and "lowres" in _xhh_md["negative"]
        and _xhh_noneg["negative"] == "" and "画面干净" in _xhh_noneg["positive"],
        f"{_xhh_short} | {_xhh_md} | {_xhh_noneg}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts", "POST",
        {"text": "微笑", "label": "手动纠错测试", "kind": "positive"},
        headers=fresh_admin_h,
    )
    fix_pid = ((data.get("prompt") or {}).get("id")) or ""
    status2, data2 = jcall(
        f"{EXT}/workbench/api/prompts/{fix_pid}", "PATCH",
        {"category": "action"}, headers=fresh_admin_h,
    )
    fix_prompt = data2.get("prompt") or {}
    status3, data3 = jcall(
        f"{EXT}/workbench/api/prompts/{fix_pid}", "PATCH",
        {"disabled": True}, headers=fresh_admin_h,
    )
    fix_disabled = data3.get("prompt") or {}
    check(
        "prompts: 手动纠正分类并锁定、可单独禁用",
        status2 == 200 and fix_prompt.get("category") == "action"
        and fix_prompt.get("category_locked") is True
        and "动作" in (fix_prompt.get("label") or "")
        and status3 == 200 and fix_disabled.get("disabled") is True,
        f"{status2} {str(fix_prompt)[:160]} | {status3} {str(fix_disabled)[:120]}",
    )
    status4, data4 = jcall(
        f"{EXT}/workbench/api/prompts/{fix_pid}", "PATCH",
        {"category": ""}, headers=fresh_admin_h,
    )
    fix_unlocked = data4.get("prompt") or {}
    check(
        "prompts: 选择自动分类可解除锁定并重新分类（保留禁用状态）",
        status4 == 200 and fix_unlocked.get("category_locked") is False
        and fix_unlocked.get("category") == "expression"
        and fix_unlocked.get("disabled") is True,
        f"{status4} {str(fix_unlocked)[:180]}",
    )
    if fix_pid:
        jcall(f"{EXT}/workbench/api/prompts/{fix_pid}", "DELETE", headers=fresh_admin_h)

    # 同步冲突检测：旧 base_hash 必须 409，而不是覆盖其他窗口的修改
    conflict_prompt = {"1": {"class_type": "CLIPTextEncode", "inputs": {"text": "hello", "seed": 1}}}
    conflict_manifest = {"version": 1, "params": [
        {"key": "1.text", "node": "1", "input": "text", "label": "正向提示词", "type": "text"},
    ]}
    status, data = jcall(
        f"{EXT}/workbench/api/publish", "POST",
        {"name": "同步冲突测试", "prompt": conflict_prompt, "manifest": conflict_manifest, "source": "file:conflict-test.json"},
        headers=fresh_admin_h,
    )
    conflict_tid = data.get("id") or ""
    status_c, data_c = jcall(
        f"{EXT}/workbench/api/templates/{conflict_tid}/sync", "POST",
        {"prompt": {"1": {"class_type": "CLIPTextEncode", "inputs": {"text": "changed", "seed": 1}}}, "base_hash": "stale-hash"},
        headers=fresh_admin_h,
    )
    check(
        "templates: 自动同步带旧 base_hash 返回 409 冲突",
        status_c == 409 and (data_c.get("code") == "conflict"),
        f"{status_c} {str(data_c)[:140]}",
    )
    if conflict_tid:
        jcall(f"{EXT}/workbench/api/templates/{conflict_tid}", "DELETE", headers=fresh_admin_h)

    # 备份自动恢复：导入前自动生成的备份可列出、下载、恢复
    status, data = jcall(
        f"{EXT}/workbench/api/backup", "POST",
        {"version": 4, "templates": [], "prompts": [], "favorites": [], "packs": []},
        headers=fresh_admin_h,
    )
    pre_name = ""
    status2, data2 = jcall(f"{EXT}/workbench/api/backup/pre-restore", headers=fresh_admin_h)
    pre_items = data2.get("items") or []
    if pre_items:
        pre_name = pre_items[0].get("name") or ""
    status3, raw3, _h3 = call_full(f"{EXT}/workbench/api/backup/pre-restore/{pre_name}", headers=fresh_admin_h)
    raw3_text = raw3.decode("utf-8", "replace") if isinstance(raw3, (bytes, bytearray)) else str(raw3)
    status4, data4 = jcall(
        f"{EXT}/workbench/api/backup/pre-restore/{pre_name}/restore", "POST", {},
        headers=fresh_admin_h,
    )
    check(
        "backup: 导入前自动备份可列出/下载/恢复",
        status == 200 and status2 == 200 and bool(pre_name)
        and status3 == 200 and "version" in raw3_text
        and status4 == 200 and data4.get("ok") is True,
        f"{status} {status2} {pre_name} {status3} {status4}",
    )

    # 安全响应头 & 密码最短 8 位
    h_status, _h_raw, h_headers = call_full(f"{EXT}/workbench/api/health")
    h_lower = {key.lower(): value for key, value in h_headers.items()}
    check(
        "security: 响应带 nosniff / frame / CSP 头",
        h_lower.get("x-content-type-options") == "nosniff"
        and h_lower.get("x-frame-options") == "SAMEORIGIN"
        and "script-src 'self'" in (h_lower.get("content-security-policy") or ""),
        str(h_lower)[:240],
    )
    status, data = jcall(
        f"{EXT}/workbench/api/accounts", "POST",
        {"username": "shortpw1", "password": "short12", "role": "user", "templates": []},
        headers=fresh_admin_h,
    )
    check(
        "security: 新建账号密码少于 8 位被拒绝",
        status == 400 and "8" in str(data.get("error") or ""),
        f"{status} {str(data)[:120]}",
    )
    gate_status, _gate_raw, gate_headers = call_full(f"{EXT}/workbench/", local_auth=False)
    gh = {key.lower(): value for key, value in gate_headers.items()}
    check(
        "security: 登录页/拦截响应同样带安全头",
        gate_status == 401 and gh.get("x-content-type-options") == "nosniff"
        and gh.get("x-frame-options") == "SAMEORIGIN"
        and "frame-ancestors 'self'" in (gh.get("content-security-policy") or ""),
        f"{gate_status} {str(gh)[:220]}",
    )

    # 分页参数：runs / gallery 的 before 与 prompts 的 limit/offset
    status, data = jcall(f"{EXT}/workbench/api/runs?limit=1", headers=fresh_admin_h)
    first_runs = data.get("runs") or []
    next_before = data.get("next_before")
    status2, data2 = jcall(f"{EXT}/workbench/api/runs?limit=1&before={next_before}", headers=fresh_admin_h) if next_before else (0, {})
    check(
        "runs: 支持 before 游标分页",
        status == 200 and len(first_runs) <= 1 and (next_before is None or (status2 == 200 and len(data2.get("runs") or []) <= 1)),
        f"{status} next={next_before} {status2}",
    )

    # ---- 重分类启动迁移遇到同作用域同文片段时，不能因唯一索引冲突中断（会拖垮整个插件导入） ----
    try:
        import re as _re
        import unicodedata as _unicodedata
        import importlib.util as _ilu
        _pc_spec = _ilu.spec_from_file_location("wb_pc_regression", os.path.join(HERE, "..", "prompt_classifier.py"))
        _pc = _ilu.module_from_spec(_pc_spec)
        _pc_spec.loader.exec_module(_pc)
        _parts = _pc.split_positive_prompt(class_text)
        _first_cat, _first_text = _parts[0]
        _dedupe_re = _re.compile(
            r"[\s　，,。.、；;：:！!？?·・…\-—_/\|~`'\"“”‘’（）()【】\[\]{}<>《》]+"
        )

        def _dedupe_key(value):
            return _dedupe_re.sub("", _unicodedata.normalize("NFKC", str(value or "")).lower())

        _scope = "owner:acct:dupe-test"
        _now = time.time()
        _owner = "acct:dupe-test"
        _disabled_owner = "acct:disabled-mig"
        with sqlite3.connect(DB) as _conn:
            _conn.execute("DELETE FROM prompts WHERE owner=?", (_owner,))
            _conn.execute("DELETE FROM prompts WHERE owner=?", (_disabled_owner,))
            _conn.execute(
                "INSERT INTO prompts(id,text,label,kind,template,owner,shared,disabled,created_at,updated_at,"
                "category,parent_id,dedupe_key,dedupe_scope) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ("dupfirst01", _first_text, "重复首段", "positive", None, _owner, 0, 0,
                 _now, _now, _first_cat, None, _dedupe_key(_first_text), _scope),
            )
            _conn.execute(
                "INSERT INTO prompts(id,text,label,kind,template,owner,shared,disabled,created_at,updated_at,"
                "category,parent_id,dedupe_key,dedupe_scope) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ("dupfull01", class_text, "重复完整", "positive", None, _owner, 0, 0,
                 _now + 0.001, _now + 0.001, _first_cat, None, _dedupe_key(class_text), _scope),
            )
            _conn.execute(
                "INSERT INTO prompts(id,text,label,kind,template,owner,shared,disabled,created_at,updated_at,"
                "category,parent_id,dedupe_key,dedupe_scope) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ("legacy-disabled01", class_text, "禁用旧提示词", "positive", None, _disabled_owner, 0, 1,
                 _now, _now, "", None, None, ""),
            )
            _conn.execute("UPDATE meta SET value='0' WHERE key='prompt_classifier_version'")
            _conn.commit()
        status, raw, _hdr = call_full(
            f"{BASE}/workbench/api/login", "POST", {"username": "admin", "password": ADMIN_PASSWORD},
            local_auth=False,
        )
        _test_admin = session_of(_hdr)
        status_restore, _restore_raw = call(f"{BASE}/workbench/api/backup", "POST", {"version": 4},
                                            headers={"Cookie": f"wb_session={_test_admin}"} if _test_admin else {})
        with sqlite3.connect(DB) as _conn:
            _remaining = {r[0] for r in _conn.execute("SELECT id FROM prompts WHERE owner=?", (_owner,))}
            _version = _conn.execute("SELECT value FROM meta WHERE key='prompt_classifier_version'").fetchone()
            _disabled_rows = _conn.execute(
                "SELECT disabled FROM prompts WHERE owner=?", (_disabled_owner,)
            ).fetchall()
            _conn.execute("DELETE FROM prompts WHERE owner=?", (_owner,))
            _conn.execute("DELETE FROM prompts WHERE owner=?", (_disabled_owner,))
            _conn.commit()
        check(
            "prompts: 重分类迁移同文唯一键冲突自动清理重复行且恢复成功",
            bool(_test_admin) and status_restore == 200
            and "dupfirst01" in _remaining and "dupfull01" not in _remaining
            and _version is not None and str(_version[0]) == str(_pc.CLASSIFIER_VERSION),
            f"login={status} restore={status_restore} remaining={sorted(_remaining)} version={_version}",
        )
        check(
            "prompts: 旧正向提示词拆分迁移保留 disabled 标记",
            len(_disabled_rows) >= 1 and all(int(r[0] or 0) == 1 for r in _disabled_rows),
            f"rows={_disabled_rows}",
        )
    except Exception as _exc:  # noqa: BLE001
        check("prompts: 重分类迁移同文唯一键冲突自动清理重复行且恢复成功", False, repr(_exc))

    print()
    print(f"passed={len(passed)} failed={len(failed)}")
    if failed:
        print("FAILED:", ", ".join(failed))
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
