"""本地网页版服务（对应 Android 的 Activity 界面）。

启动：
    python app.py
然后浏览器打开 http://127.0.0.1:8848
"""

from __future__ import annotations

import threading
from typing import Optional

from fastapi import FastAPI, Form
from fastapi.responses import HTMLResponse, JSONResponse
from fastapi.templating import Jinja2Templates
from fastapi.requests import Request
from fastapi.staticfiles import StaticFiles

import os
from contextlib import asynccontextmanager

from cdhouse.core import rules
from cdhouse.core.amap import AMapClient
from cdhouse.core.beike import Beike
from cdhouse.service import amap_key, analyze, analyze_board, save_config, load_config
from dataclasses import asdict

BASE = os.path.dirname(os.path.abspath(__file__))

# 单例浏览器：Playwright 不是线程安全的，用锁串行化所有抓取
_lock = threading.Lock()
_beike: Optional[Beike] = None


def get_beike() -> Beike:
    global _beike
    if _beike is None:
        _beike = Beike(headless=True)
        _beike.start()
    return _beike


@asynccontextmanager
async def lifespan(_app: FastAPI):
    yield
    global _beike
    if _beike is not None:
        _beike.close()
        _beike = None


app = FastAPI(title="成都买房打分 · 桌面版", lifespan=lifespan)
templates = Jinja2Templates(directory=os.path.join(BASE, "templates"))
app.mount("/static", StaticFiles(directory=os.path.join(BASE, "static")), name="static")


# ══════════ 页面 ══════════

@app.get("/", response_class=HTMLResponse)
def index(request: Request):
    key = amap_key()
    return templates.TemplateResponse(request, "index.html", {
        "boards": rules.BOARD_PICKER,
        "amap_set": bool(key),
        "amap_tail": key[-4:] if key else "",
    })


# ══════════ 接口 ══════════

@app.get("/api/status")
def api_status():
    bk = None
    try:
        bk = get_beike()
        logged = bk.has_login_marker()
        cookies = len(bk.cookie_names())
        err = ""
    except Exception as e:
        logged, cookies, err = False, 0, str(e)
    key = amap_key()
    return {
        "logged_in": logged,
        "cookies": cookies,
        "amap_set": bool(key),
        "amap_tail": key[-4:] if key else "",
        "error": err,
    }


@app.post("/api/analyze")
def api_analyze(name: str = Form(...), budget: float = Form(100.0),
                elevator: bool = Form(False)):
    with _lock:
        try:
            bk = get_beike()
        except Exception as e:
            return JSONResponse({"ok": False, "stage": "浏览器", "error": str(e)},
                                status_code=500)
        rep = analyze(name.strip(), budget, elevator, beike=bk,
                      amap=AMapClient(amap_key()))
    return JSONResponse(asdict(rep))


@app.post("/api/board")
def api_board(board: str = Form(...)):
    with _lock:
        res = analyze_board(board, beike=get_beike())
    return JSONResponse(res)


@app.post("/api/amap_key")
def api_set_key(key: str = Form("")):
    key = key.strip()
    if key and len(key) < 20:
        return JSONResponse({"ok": False, "error": "Key 长度不对，应为 32 位左右"})
    cfg = load_config()
    cfg.setdefault("amap", {})["key"] = key
    save_config(cfg)
    if not key:
        return JSONResponse({"ok": True, "msg": "已清空"})
    # 测试
    r = AMapClient(key).test_key()
    if r.located:
        return JSONResponse({
            "ok": True,
            "msg": f"Key 已保存并测试通过：地铁 {r.metro_count} 站 · "
                   f"商场 {r.mall_count} 个 · 公园 {r.park_count} 个",
        })
    return JSONResponse({
        "ok": False,
        "error": r.error or "测试失败（可能配额用尽或 Key 类型不对）",
    })


def main() -> None:
    import uvicorn
    print("=" * 64)
    print("  成都买房打分 · 桌面版")
    print("  打开浏览器访问：http://127.0.0.1:8848")
    print("  首次使用请先运行： python login.py")
    print("=" * 64)
    uvicorn.run(app, host="127.0.0.1", port=8848, log_level="info")


if __name__ == "__main__":
    main()
