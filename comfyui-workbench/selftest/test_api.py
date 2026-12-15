"""comfyui-workbench 后端回归（配合 selftest/run.py 或 selftest/run_all.py 使用）。

覆盖：健康检查、状态缓存、运行归属、收藏归属、配置白名单、磁盘统计/清理、
日志尾部、备份往返、口令门限流、跨站拦截、公网入口降权、提示词库（正/反向、
共享、按 owner 的改删权限、旧客户端默认正向）、会话管理（踢下线 / 全部下线、
受影响的会话立刻 401）、数据库索引。
"""
import json
import os
import shutil
import sqlite3
import time
import urllib.error
import urllib.request

TOKEN = os.environ.get("WB_TEST_TOKEN", "selftest-token")
PORT = os.environ.get("WB_TEST_PORT", "8199")
BASE = f"http://127.0.0.1:{PORT}"
LAN = "http://127.0.0.1:8190"
PUB = "http://127.0.0.1:8191"


def _lan_ip():
    import socket

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        return sock.getsockname()[0]
    finally:
        sock.close()


EXT = f"http://{_lan_ip()}:8190"

HERE = os.path.dirname(os.path.abspath(__file__))
HOME = os.environ.get("WB_TEST_HOME") or os.path.join(HERE, ".sandbox")
DB = os.path.join(HOME, "user", "workbench", "workbench.db")
OUT = os.path.join(HOME, "output")

passed = []
failed = []


def check(name, condition, detail=""):
    (passed if condition else failed).append(name)
    print(("PASS " if condition else "FAIL ") + name + (f"  [{detail}]" if detail and not condition else ""))


def call(url, method="GET", body=None, headers=None, origin=None):
    hdrs = dict(headers or {})
    if origin:
        hdrs["Origin"] = origin
    payload = None
    if body is not None:
        payload = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=payload, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(request, timeout=15) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()


def jcall(*args, **kwargs):
    status, raw = call(*args, **kwargs)
    try:
        return status, json.loads(raw or b"{}")
    except ValueError:
        return status, {"raw": raw[:200]}


def call_full(url, method="GET", body=None, headers=None):
    hdrs = dict(headers or {})
    payload = None
    if body is not None:
        payload = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=payload, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return response.status, response.read(), dict(response.headers)
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read(), dict(exc.headers)


def session_of(headers):
    for key, value in headers.items():
        if key.lower() == "set-cookie" and "wb_session=" in value:
            return value.split("wb_session=", 1)[1].split(";", 1)[0]
    return ""


def seed():
    # 清掉上一次测试（或别的审计脚本）留在输出目录里的图，保证 disk 用例只看到下面种的两个目录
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
    for day, name in (("2026-12-08", "a.png"), ("2026-12-09", "b.png")):
        with open(os.path.join(OUT, "image", day, name), "wb") as handle:
            handle.write(b"\x89PNG\r\n\x1a\n" + b"0" * 2048)
    with open(os.path.join(HOME, "user", "comfyui.log"), "w", encoding="utf-8") as handle:
        for index in range(300):
            handle.write(f"line {index}\n")
    now = time.time()
    conn = sqlite3.connect(DB)
    conn.execute("DELETE FROM runs")
    conn.execute(
        "INSERT OR REPLACE INTO runs(id,template_id,template_name,params_json,status,items_json,created_at,finished_at,owner,addr,token_id)"
        " VALUES(?,?,?,?,?,?,?,?,?,?,?)",
        (
            "run-test",
            "tpl1",
            "zimage",
            "{}",
            "done",
            json.dumps([{"images": [{"filename": "a.png", "subfolder": "image/2026-12-08", "type": "output"}]}]),
            now - 10,
            now,
            "dev-phone",
            "100.64.0.11",
            None,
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
        " VALUES('tpl1','zimage',?,?,?,?,?,?)",
        (json.dumps(prompt), json.dumps(manifest), now - 100, now, "file:selftest", "x"),
    )
    conn.execute(
        "INSERT OR REPLACE INTO devices(id,name,ua,status,created_at,is_admin) VALUES('dev-phone','TEST-DEVICE','','approved',?,1)",
        (now,),
    )
    conn.execute("DELETE FROM favorites")
    conn.commit()
    conn.close()


def main():
    seed()

    status, data = jcall(f"{BASE}/workbench/api/health")
    check("health", status == 200 and data.get("ok"))

    status, data = jcall(f"{BASE}/workbench/api/status")
    check("status: load/queue/system", status == 200 and {"load", "queue", "system"} <= set(data))
    check("status: 队列来自桩", data.get("queue") == {"running": 0, "pending": 0}, str(data.get("queue")))
    check("status: GPU 负载有值", (data.get("load") or {}).get("gpu", {}).get("util") is not None)
    started = time.time()
    jcall(f"{BASE}/workbench/api/status")
    second = time.time() - started
    check("status: 第二次 <100ms（缓存生效）", second < 0.1, f"{second * 1000:.0f}ms")

    status, data = jcall(f"{BASE}/workbench/api/info")
    check("info", status == 200 and data.get("ok"))

    status, data = jcall(f"{BASE}/workbench/api/runs")
    runs = data.get("runs") or []
    check(
        "runs: owner/owner_name/template_id",
        status == 200
        and runs
        and runs[0].get("owner") == "dev-phone"
        and runs[0].get("owner_name") == "TEST-DEVICE"
        and runs[0].get("template_id") == "tpl1",
        str(runs[:1]),
    )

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
    check("backup: version 2", payload.get("version") == 2)
    check("backup: 含 devices/tokens/favorites", all(key in payload for key in ("devices", "tokens", "favorites")))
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

    # ---- 账户体系（走 8190 门口，才会真正过闸门） ----
    status, raw, headers = call_full(
        f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": TOKEN}
    )
    admin_session = session_of(headers)
    check("account: 管理员登录", status == 200 and bool(admin_session), f"{status} {raw[:80]}")
    admin_h = {"Cookie": f"wb_session={admin_session}"}

    status, data = jcall(f"{EXT}/workbench/api/me", headers=admin_h)
    check(
        "account: me 返回账户",
        status == 200
        and (data.get("account") or {}).get("username") == "admin"
        and data.get("admin") is True,
    )

    status, data = jcall(f"{EXT}/workbench/api/accounts", headers=admin_h)
    check("account: 管理员能列账户", status == 200 and len(data.get("accounts") or []) >= 1)

    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "alice", "password": "alice123", "role": "user", "templates": ["tpl1"]},
        headers=admin_h,
    )
    alice_id = (data.get("account") or {}).get("id") or ""
    check("account: 新建普通账户", status == 200 and bool(alice_id), str(data)[:100])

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

    status, data = jcall(f"{EXT}/workbench/api/gallery?limit=20", headers=admin_h)
    check("account: 管理员能看到所有图", any(row.get("id") == alice_run for row in data.get("runs") or []))

    status, data = jcall(
        f"{EXT}/workbench/api/accounts",
        "POST",
        {"username": "bob", "password": "bob1234", "role": "user", "templates": []},
        headers=admin_h,
    )
    status, raw, headers = call_full(f"{EXT}/workbench/api/login", "POST", {"username": "bob", "password": "bob1234"})
    bob_h = {"Cookie": f"wb_session={session_of(headers)}"}
    status, data = jcall(f"{EXT}/workbench/api/gallery?limit=20", headers=bob_h)
    check("account: 别的账户看不到 alice 的图", all(row.get("id") != alice_run for row in data.get("runs") or []))
    status, data = jcall(f"{EXT}/workbench/api/runs/{alice_run}", headers=bob_h)
    check("account: 越权读别人的 run 403", status == 403, str(status))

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
        {"text": "alice 改过的词", "kind": "positive"},
        headers=alice_h,
    )
    patched = data.get("prompt") or {}
    check(
        "prompts: 本人能 PATCH 文本和类型",
        status == 200 and patched.get("text") == "alice 改过的词" and patched.get("kind") == "positive",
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

    status, data = jcall(f"{EXT}/workbench/api/prompts", "POST", {"text": "老客户端存的词"}, headers=admin_h)
    legacy = data.get("prompt") or {}
    check(
        "prompts: 旧客户端不带 kind 默认正向",
        status in (200, 201) and legacy.get("kind") == "positive",
        f"{status} {str(data)[:120]}",
    )

    status, data = jcall(
        f"{EXT}/workbench/api/prompts",
        "POST",
        {"text": "alice 第二条", "label": "alice-2"},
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
    call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": TOKEN})

    # ---- 单设备登录 + 本人全部下线 ----
    status, raw, headers = call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": TOKEN})
    first_session = session_of(headers)
    check("session: 第一次登录成功", status == 200 and bool(first_session))
    status, raw, headers = call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": TOKEN})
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
    call_full(f"{EXT}/workbench/api/login", "POST", {"username": "admin", "password": TOKEN})

    status, data = jcall(f"{PUB}/workbench/api/me")
    check("public: admin=false", status == 200 and data.get("admin") is False, str(data)[:120])

    print()
    print(f"passed={len(passed)} failed={len(failed)}")
    if failed:
        print("FAILED:", ", ".join(failed))
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
