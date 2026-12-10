"""登录贝壳（只需跑一次）。

用法：
    python login.py

会打开一个真实 Chrome 窗口。用手机号 + 密码/短信验证完成登录，
然后回到命令行按 Enter。登录态写入 .data/ke_state.json，之后长期复用。
"""

import sys

from cdhouse.core.beike import STATE_PATH, Beike


def main() -> int:
    print("启动 Chrome（非无头模式）…")
    bk = Beike(headless=False)
    try:
        bk.start()
        ok, msg = bk.login_interactive()
        print()
        print("=" * 64)
        print(("[✓] " if ok else "[!] ") + msg)
        print("登录态文件：", STATE_PATH)
        names = bk.cookie_names()
        print(f"当前 cookie {len(names)} 个：", ", ".join(names[:14]))
        print("=" * 64)
        return 0 if ok else 1
    except Exception as e:
        print(f"登录失败：{type(e).__name__}: {e}", file=sys.stderr)
        return 2
    finally:
        bk.close()


if __name__ == "__main__":
    raise SystemExit(main())
