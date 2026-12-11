"""comfyui-workbench 后端回归（配合 selftest/run.py 或 selftest/run_all.py 使用）。

覆盖：健康检查、状态缓存、运行归属、收藏归属、配置白名单、磁盘统计/清理、
日志尾部、备份往返、口令门限流、跨站拦截、公网入口降权。
"""
import json
import os
import sqlite3
import time
import urllib.error
import urllib.request

TOKEN = os.environ.get("WB_TEST_TOKEN", "selftest-token")
PORT = os.environ.get("WB_TEST_PORT", "8199")
BASE = f"http://127.0.0.1:{PORT}"
LAN = "http://127.0.0.1:8190"
PUB = "http://127.0.0.1:8191"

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


def seed():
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

    status, _ = call(f"{LAN}/workbench/api/me", headers={"X-Workbench-Token": TOKEN})
    check("lan: 正确口令 200", status == 200, str(status))
    status, _ = jcall(
        f"{LAN}/workbench/api/publish",
        "POST",
        {"name": "x", "prompt": {}, "manifest": {}},
        headers={"X-Workbench-Token": TOKEN},
        origin="https://evil.example",
    )
    check("lan: 跨站 POST 被拒", status == 403, str(status))
    status, _ = jcall(f"{LAN}/workbench/api/me", headers={"X-Workbench-Token": TOKEN}, origin="http://127.0.0.1:8190")
    check("lan: 同源放行", status == 200, str(status))
    for _ in range(5):
        call(f"{LAN}/workbench/api/me", headers={"X-Workbench-Token": "wrong"})
    status, _ = call(f"{LAN}/workbench/api/me", headers={"X-Workbench-Token": "wrong"})
    check("lan: 第 6 次错误口令 429", status == 429, str(status))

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
