"""命令行版：不启网页，直接终端输出报告。

用法：
    python cli.py 瑞雪港湾 --budget 100
    python cli.py 蓝岸丽景 --budget 100 --elevator
    python cli.py --board 华阳A学区
    python cli.py --status
"""

from __future__ import annotations

import argparse
import sys

from cdhouse.core.beike import STATE_PATH, Beike
from cdhouse.service import amap_key, analyze, analyze_board


def fmt_items(items, indent="  "):
    for it in items:
        w = it["weight"]
        s = it["score"]
        print(f"{indent}{it['name']:<6} {s:>5.1f}/{w:<3.0f}  {it['reason']}")


def print_report(rep):
    print()
    print("═" * 68)
    print(f"  {rep.name}   {rep.district} {rep.board}".rstrip())
    print("═" * 68)

    if not rep.ok:
        print(f"\n✗ [{rep.stage}] {rep.error}\n")
        return

    print(f"\n预算 {rep.budget:g} 万")
    if rep.avg_price:
        print(f"均价 {rep.avg_price:.0f} 元/㎡")
    if rep.metro_info:
        print(rep.metro_info)
    print(f"数据置信度 {rep.confidence}")
    if not rep.poi_ok and rep.poi_error:
        print(f"⚠ {rep.poi_error}")

    if rep.rejected:
        print(f"\n✗ 出局：{rep.reject_reason}\n")
        return
    if rep.need_data:
        print(f"\n⚠ 数据不足：{rep.reject_reason}\n")
        return

    print("\n" + "─" * 68)
    print(f"板块分 {rep.board_score:.1f}  （{rep.board_grade}）")
    print("─" * 68)
    fmt_items(rep.board_items)

    print("\n" + "─" * 68)
    print(f"产品分 {rep.product_score:.1f}")
    print("─" * 68)
    fmt_items(rep.product_items)

    print("\n" + "─" * 68)
    print(f"预算匹配：{rep.verdict}")
    print("─" * 68)
    print(f"  房型 {rep.house_type}　安全线 {rep.safety_line:.0f}"
          f"（{rep.bucket_name}）　差值 {rep.gap:+.1f}")
    print(f"  {rep.advice}")

    if rep.matched:
        print(f"\n预算内房源 共 {rep.matched_total or len(rep.matched)} 套"
              f"（展示价格最低的 {len(rep.matched)} 套）：")
        for l in rep.matched:
            print(f"  {l['area']:>6.1f}㎡ {l['rooms']:<8} {l['price']:>5.0f}万 "
                  f"{l['unit_price']:>6.0f}元/㎡")
    if rep.listings:
        print(f"\n在售房源 共 {rep.listings_total or len(rep.listings)} 套"
              f"（展示价格最低的 {len(rep.listings)} 套）：")
        for l in rep.listings:
            elev = "有电梯" if l["elevator"] is True else \
                   "无电梯" if l["elevator"] is False else "电梯未标注"
            floor = f"{l['floor']}{l['total_floors'] or ''}层" if l["floor"] else ""
            print(f"  {l['area']:>6.1f}㎡ {l['rooms']:<8} {l['price']:>5.0f}万 "
                  f"{l['unit_price']:>6.0f}元/㎡ {floor} {elev}")
    print()


def cmd_status():
    import os
    print("登录态文件：", STATE_PATH,
          "（存在）" if os.path.exists(STATE_PATH) else "（不存在，请先跑 python login.py）")
    key = amap_key()
    print("高德 Key：", f"已设置（尾号 {key[-4:]}）" if key else "未设置（板块分将回退到规则推算）")
    bk = Beike(headless=True)
    try:
        bk.start()
        print("cookie 数：", len(bk.cookie_names()))
        print("登录标记：", "有" if bk.has_login_marker() else "无")
    except Exception as e:
        print("浏览器启动失败：", e)
    finally:
        bk.close()


def main() -> int:
    ap = argparse.ArgumentParser(description="成都买房打分 · 桌面版")
    ap.add_argument("name", nargs="?", help="小区名")
    ap.add_argument("--budget", "-b", type=float, default=100.0, help="预算（万），默认 100")
    ap.add_argument("--elevator", "-e", action="store_true", help="要求电梯")
    ap.add_argument("--board", help="按板块浏览")
    ap.add_argument("--status", action="store_true", help="查看登录/Key 状态")
    args = ap.parse_args()

    if args.status:
        cmd_status()
        return 0

    if args.board:
        res = analyze_board(args.board)
        if not res.get("ok"):
            print("✗", res.get("error"))
            return 1
        print(f"\n板块「{res['board']}」共 {len(res['items'])} 个小区：\n")
        for it in res["items"]:
            score = f"{it['score']:.1f}" if it["score"] is not None else "—"
            print(f"  {score:>5}  {it['grade']:<4}  {it['name']:<20} {it['price']} 元/㎡")
        print()
        return 0

    if not args.name:
        ap.print_help()
        return 1

    rep = analyze(args.name, args.budget, args.elevator)
    print_report(rep)
    return 0 if rep.ok else 1


if __name__ == "__main__":
    sys.exit(main())
