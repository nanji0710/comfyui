"""一条命令跑完回归：起隔离实例 → 跑 test_api.py → 关进程。

    python selftest/run_all.py
退出码 0 = 全过。不会碰正在运行的 ComfyUI（用 8199/8190/8191）。
"""
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = os.environ.get("WB_TEST_PORT", "8199")
PYTHON = os.environ.get("WB_PYTHON") or sys.executable


def wait_health(timeout=30.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/workbench/api/health", timeout=2) as response:
                if response.status == 200:
                    return True
        except (urllib.error.URLError, OSError):
            time.sleep(0.4)
    return False


def main():
    env = dict(os.environ)
    env.setdefault("PYTHONUTF8", "1")
    server = subprocess.Popen([PYTHON, os.path.join(HERE, "run.py")], env=env)
    try:
        if not wait_health():
            print("selftest: 实例没起来（看上面的日志）")
            return 1
        result = subprocess.call([PYTHON, os.path.join(HERE, "test_api.py")], env=env)
        return result
    finally:
        server.terminate()
        try:
            server.wait(timeout=10)
        except subprocess.TimeoutExpired:
            server.kill()


if __name__ == "__main__":
    raise SystemExit(main())
