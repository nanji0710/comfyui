"""一条命令跑完回归：起隔离实例 → 跑 test_api.py → 关进程。

    python selftest/run_all.py
退出码 0 = 全过。不会碰正在运行的 ComfyUI（用 8199/8190/8191）。
"""
import os
import shutil
import socket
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
    # 三端设计令牌一致性：design/tokens.json 与生成物（tokens.css / Tokens.kt）必须同步。
    token_checker = os.path.join(os.path.dirname(os.path.dirname(HERE)), "tools", "gen_tokens.py")
    if os.path.isfile(token_checker):
        if subprocess.call([PYTHON, token_checker, "--check"], env=env) != 0:
            print("selftest: 设计令牌过期，先运行 python tools/gen_tokens.py")
            return 1
    # 默认沙箱每次重跑都从空库开始：管理员初始密码是一次性凭据，旧沙箱无法复用。
    if "WB_TEST_HOME" not in env:
        shutil.rmtree(os.path.join(HERE, ".sandbox"), ignore_errors=True)
    # 端口上已经有实例（上一次没退干净 / 别的审计脚本起的沙箱）时，别再起第二个：
    # 新实例绑不上端口会静默失败，测试就会打到那个旧实例上，结果不可信。
    def port_busy(port):
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.4):
                return True
        except OSError:
            return False

    if wait_health(timeout=1.5) or any(port_busy(p) for p in (int(PORT), 8190, 8191)):
        print(f"selftest: 端口 {PORT}/8190/8191 上已经有实例在跑，先结束它再跑（可能是上一次测试或审计脚本留下的）")
        return 1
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
