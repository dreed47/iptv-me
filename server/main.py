"""IPTV Me server: the TV app's settings, and the page that edits them."""

import json
import logging
import os
import re
import threading
import time
import urllib.error
import urllib.request

from fastapi import FastAPI, HTTPException
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from store import PRESETS, SPORTS, Store, check_address

logger = logging.getLogger("uvicorn.error")
HERE = os.path.dirname(os.path.abspath(__file__))
LINEUP_FRESH_SECONDS = 60
LINEUP_MAX_BYTES = 5_000_000


def clean_name(raw):
    """"US: MOTORTREND HD" becomes "MOTORTREND HD". Keep in step with cleanName in Server.kt."""
    name = re.sub(r"^(24/7|[A-Z&]{2,5}): *(: *)?", "", raw)
    return re.sub("[\u1d2c-\u1d6a]+", "", name).strip() or raw


def fetch_lineup(base):
    with urllib.request.urlopen(f"{base}/lineup.json", timeout=8) as response:
        rows = json.loads(response.read(LINEUP_MAX_BYTES))
    return [{"number": str(r["GuideNumber"]), "name": clean_name(r["GuideName"])} for r in rows]


class Settings(BaseModel):
    changes: dict


class ChannelChange(BaseModel):
    shown: bool | None = None
    preset: str | None = None


class Order(BaseModel):
    numbers: list[str] = Field(max_length=5000)


class Reset(BaseModel):
    confirm: bool


class Source(BaseModel):
    address: str = Field(min_length=1, max_length=300)


class Session(BaseModel):
    id: str = Field(min_length=8, max_length=64)
    number: str = Field(min_length=1, max_length=20)
    name: str = Field(max_length=200)
    preset: str
    watched: float = Field(ge=0, le=7 * 86400)
    stops: int = Field(ge=0, le=100_000)
    stopped: float = Field(ge=0, le=7 * 86400)


def create_app(data_dir, manager_url, fetch=fetch_lineup):
    app = FastAPI(title="IPTV Me", docs_url=None, redoc_url=None)
    store = Store(os.path.join(data_dir, "iptv-me.db"))
    lock = threading.Lock()
    state = {"at": None, "ok": False}
    try:
        first_address = check_address(manager_url) if manager_url else ""
    except ValueError as exc:
        logger.warning("IPTV_MANAGER_URL ignored: %s", exc)
        first_address = ""

    def address():
        return store.manager_url() or first_address

    def lineup():
        """IPTV Manager's channels, or the last list seen if it is not answering."""
        with lock:
            if state["at"] is None or time.monotonic() - state["at"] > LINEUP_FRESH_SECONDS:
                state["at"] = time.monotonic()
                state["ok"] = False
                if address():
                    try:
                        store.cache_put("lineup", read_channels(address()))
                        state["ok"] = True
                    except ValueError as exc:
                        logger.warning("Channel list from IPTV Manager failed: %s", exc)
            return store.cache_get("lineup") or [], state["ok"]

    def read_channels(base):
        """The channel list, or a ValueError the page can show."""
        try:
            rows = fetch(base)
        except urllib.error.HTTPError:
            raise ValueError("Something answered, but it isn\u2019t IPTV Manager")
        except OSError:
            raise ValueError("Nothing answered at that address")
        except Exception:
            raise ValueError("Something answered, but it isn\u2019t IPTV Manager")
        if not rows:
            raise ValueError("IPTV Manager answered, but its channel list is empty")
        return rows

    def checked(work, *args):
        try:
            return work(*args)
        except ValueError as exc:
            raise HTTPException(422, str(exc))

    @app.get("/", include_in_schema=False)
    def page():
        return FileResponse(os.path.join(HERE, "static", "index.html"), headers={"Cache-Control": "no-cache"})

    @app.get("/health")
    def health():
        store.settings()
        return {"ok": True}

    @app.get("/api/config")
    def config():
        rows, fresh = lineup()
        return {
            "manager_url": address(),
            "settings": store.settings(),
            "channels": [
                {"number": r["number"], "name": r["name"], "preset": r["preset"]}
                for r in store.merge(rows) if r["shown"]
            ],
            "manager_ok": fresh,
        }

    @app.get("/api/source")
    def source():
        rows, fresh = lineup()
        return {"address": address(), "ok": fresh, "channels": len(rows)}

    @app.post("/api/source/test")
    def test_source(body: Source):
        base = checked(check_address, body.address)
        return {"address": base, "channels": len(checked(read_channels, base))}

    @app.put("/api/source")
    def save_source(body: Source):
        """Saves only an address that works, so a typo can't cut the TV off."""
        base = checked(check_address, body.address)
        rows = checked(read_channels, base)
        with lock:
            store.save_manager_url(base)
            store.cache_put("lineup", rows)
            state.update(at=time.monotonic(), ok=True)
        return {"address": base, "ok": True, "channels": len(rows)}

    @app.get("/api/sports")
    def sports():
        return SPORTS

    @app.get("/api/settings")
    def settings():
        return store.settings()

    @app.put("/api/settings")
    def save_settings(body: Settings):
        return checked(store.save_settings, body.changes)

    @app.post("/api/settings/reset")
    def reset(body: Reset):
        if not body.confirm:
            raise HTTPException(422, "confirm must be true")
        return store.reset_settings()

    @app.get("/api/channels")
    def channels():
        rows, fresh = lineup()
        return {"channels": store.merge(rows), "manager_ok": fresh}

    @app.put("/api/channels/order")
    def order(body: Order):
        store.save_order(body.numbers)
        return {"ok": True}

    @app.put("/api/channels/{number}")
    def channel(number: str, body: ChannelChange):
        changes = body.model_dump(exclude_unset=True)
        if changes.get("shown", True) is None:
            raise HTTPException(422, "shown must be true or false")
        if len(number) > 20:
            raise HTTPException(422, "channel number is too long")
        checked(store.save_channel, number, changes)
        return {"ok": True}

    @app.post("/api/sessions")
    def session(body: Session):
        if body.preset not in PRESETS:
            raise HTTPException(422, "preset must be FAST, BALANCED or SMOOTH")
        store.save_session(body.model_dump())
        return {"ok": True}

    @app.get("/api/history")
    def history():
        return store.history()

    return app


def from_env():
    """The real app, started by uvicorn --factory. Tests build their own on a temp folder."""
    return create_app(os.path.join(HERE, "data"), os.environ.get("IPTV_MANAGER_URL", ""))
