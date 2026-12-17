"""Tasks inside Lock Me In (docs/PLAN-TASKS.md, docs/MERGE-DECISIONS.md).

The phone's Today, Routines and Plan screens read and change the same tasks the My Day web app and Claude use. In this first
version the tasks still live in the task app (Vikunja behind its MCP), reached only through TASKS_MCP_URL, so the laptop, the
night planning and Self Discovery keep working unchanged. What the task app cannot hold lives here, in SQLite on the relay's
volume:
  task_ext     per task: short, place, floor, insist, kind (fields the notes stood in for, decisions D3/D4/O3)
  answers      every answer from the phone or the prompt: start, done, floor_done, later, not_now, drop, retime (O1/O2)
  daily_log    per daily item and day: done, floor, missed, skipped (D1: daily items never become a decision)
  day_mode     the plan mode per day, the same on every device (O13)
  day_scores   bed (and mood) per day, sent by the phone for the week strip (O4/O8)

Daily items (D1) are repeating tasks with a 1-day repeat. Each night (and before any read) a daily item still dated before
today is logged as missed for each day it was not done and moved to today at its own clock time, so it never piles up as an
overdue decision on the phone or on the laptop.
"""
import asyncio
import json
import os
import re
import sqlite3
import time as _time
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

ZONE = ZoneInfo(os.environ.get("TASKS_ZONE", "Africa/Casablanca"))
DB_PATH = os.path.join(os.environ.get("DATA_DIR", "/data"), "tasks.db")
PLACES = ("home", "out", "office", "parents")
ACTIONS = ("start", "done", "floor_done", "later", "not_now", "drop", "retime", "undo")
REASONS = ("not_today", "no_time", "blocked", "dont_want", "other")
MODES = ("reset", "normal")
DEFAULT_MODE = "normal"  # the reset (D-2026-11-21-1) ended on 2026-12-05

# The task app's MCP, set by relay.py (its _tasks_call). Tests replace it.
call = None


def now() -> datetime:
    return datetime.now(ZONE)


def db() -> sqlite3.Connection:
    c = sqlite3.connect(DB_PATH)
    c.row_factory = sqlite3.Row
    c.executescript(
        """
        CREATE TABLE IF NOT EXISTS task_ext (task_id INTEGER PRIMARY KEY, short TEXT, place TEXT, floor TEXT, insist INTEGER,
            kind TEXT, updated REAL);
        CREATE TABLE IF NOT EXISTS answers (id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER, title TEXT, day TEXT, at TEXT,
            action TEXT, reason TEXT, words TEXT, new_time TEXT, source TEXT, app TEXT);
        CREATE TABLE IF NOT EXISTS daily_log (task_id INTEGER, day TEXT, state TEXT, at TEXT, source TEXT, title TEXT,
            PRIMARY KEY (task_id, day));
        CREATE TABLE IF NOT EXISTS day_mode (day TEXT PRIMARY KEY, mode TEXT, at TEXT);
        CREATE TABLE IF NOT EXISTS day_scores (day TEXT PRIMARY KEY, bed INTEGER, at TEXT);
        CREATE TABLE IF NOT EXISTS day_time (task_id INTEGER, day TEXT, time TEXT, PRIMARY KEY (task_id, day));
        """
    )
    cols = {r[1] for r in c.execute("PRAGMA table_info(answers)")}
    if "anchor" not in cols:
        c.execute("ALTER TABLE answers ADD COLUMN anchor INTEGER")
    if "prev_due" not in cols:  # what Undo puts back: a repeating task's due date moves on when it is marked done
        c.execute("ALTER TABLE answers ADD COLUMN prev_due TEXT")
        c.execute("ALTER TABLE answers ADD COLUMN prev_reminders TEXT")
    return c


# ---------------------------------------------------------------------------------------------------------------- reading

def parse_due(value: str | None) -> datetime | None:
    if not value:
        return None
    d = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if d.year < 1900:
        return None
    return d.astimezone(ZONE) if d.tzinfo else d.replace(tzinfo=ZONE)


def has_time(d: datetime | None) -> bool:
    """A real clock time, not the 23:59 'some time that day' marker."""
    return d is not None and not (d.hour == 23 and d.minute == 59)


def note_line(text: str | None, key: str) -> str:
    """A 'Key: value' line in a task's notes (plain text or the web editor's HTML)."""
    plain = re.sub(r"<[^>]+>", "\n", text or "")
    m = re.search(rf"^\s*{key}\s*(?:\([^)]*\))?\s*:\s*(.+)$", plain, re.I | re.M)
    return m.group(1).strip() if m else ""


def floor_of(task: dict, why: str | None = None) -> str:
    # "Floor: 3 verses", "Floor (10 min): ...", "Floor 10 min: link sent", "Floor on a bad morning: one reply", "floor is ..."
    for text in (task.get("description"), why):
        plain = re.sub(r"<[^>]+>", "\n", text or "")
        m = re.search(r"\bfloor\b[^:.;\n]{0,30}:\s*([^;\n]+?)\s*(?:\.(?:\s|$)|;|\n|$)", plain, re.I) or \
            re.search(r"\bfloor (?:is|=)\s+([^.;\n]+)", plain, re.I)
        if m:
            return m.group(1).strip()[:120]
    m = re.search(r"\(floor:\s*([^)]+)\)", task.get("title") or "", re.I)
    return m.group(1).strip()[:120] if m else ""


def kind_of(task: dict) -> str:
    title = task.get("title") or ""
    if re.match(r"^W\d+\s*:", title) or task.get("project_id") == 2:
        return "objective"
    if task.get("project_id") == 3:
        return "milestone"
    if (task.get("repeat_after_days") or 0) == 1:
        return "daily"
    return "task"


def is_bedtime(task: dict) -> bool:
    return (task.get("title") or "").lower().startswith("bedtime")


def shape(task: dict, ext: dict | None, plan: dict | None) -> dict:
    """One task as the phone reads it: the task app's fields, the plan for its day, and the fields kept here."""
    ext = ext or {}
    plan = plan or {}
    labels = [l if isinstance(l, str) else l.get("title", "") for l in task.get("labels") or []]
    place = ext.get("place") or note_line(task.get("description"), "place").lower() or next((l for l in labels if l in PLACES), "")
    kind = ext.get("kind") or kind_of(task)
    insist = ext.get("insist")
    if insist is None:
        insist = 1 if (task.get("priority") or 0) >= 5 or is_bedtime(task) or "prompt" in labels else 0
    return {
        "id": task["id"],
        "title": task.get("title") or "",
        "notes": task.get("description") or "",
        "due": task.get("due"),
        "done": bool(task.get("done")),
        "priority": task.get("priority") or 0,
        "list": task.get("project_id") or 1,
        "labels": labels,
        "repeat_days": task.get("repeat_after_days"),
        "reminders": len(task.get("reminders") or []),
        "kind": kind,
        "short": ext.get("short") or note_line(task.get("description"), "short")[:30],
        "place": place,
        "floor": ext.get("floor") or floor_of(task, plan.get("why")),
        "insist": bool(insist),
        "why": plan.get("why"),
        "weight": plan.get("weight"),
        "locked": bool(plan.get("locked")),
        "bedtime": is_bedtime(task),
    }


async def roll_daily(c: sqlite3.Connection, tasks: list[dict]) -> list[int]:
    """D1: a daily item dated before today is logged missed for each day not done, and moved to today at its clock time."""
    today = now().date()
    moved = []
    for t in tasks:
        if t.get("done") or kind_of(t) != "daily":
            continue
        due = parse_due(t.get("due"))
        if due is None or due.date() >= today:
            continue
        d = due.date()
        while d < today and (today - d).days <= 14:
            c.execute("INSERT OR IGNORE INTO daily_log (task_id, day, state, at, source, title) VALUES (?,?,?,?,?,?)",
                      (t["id"], d.isoformat(), "missed", now().isoformat(timespec="seconds"), "roll", t.get("title")))
            d += timedelta(days=1)
        new_due = datetime.combine(today, due.timetz().replace(tzinfo=None), ZONE) if has_time(due) else datetime.combine(today, time(23, 59), ZONE)
        await call("update_task", {"task_id": t["id"], "due": new_due.isoformat(timespec="minutes")})
        t["due"] = new_due.isoformat(timespec="minutes")
        moved.append(t["id"])
    c.commit()
    return moved


_last_roll = 0.0


async def day_view(day: date | None = None) -> dict:
    """Everything the phone's task screens need, in one answer."""
    global _last_roll
    today = now().date()
    c = db()
    try:
        tasks = await call("list_tasks", {}) or []
        if _time.time() - _last_roll > 300:
            await roll_daily(c, tasks)
            _last_roll = _time.time()
        overview = await call("day_overview", {}) or {}
        routines = await call("routine_status", {}) or []
        plans = {}
        for key in ("anchors", "picks", "also_today"):
            for t in overview.get(key) or []:
                plans[t["id"]] = {k: t.get(k) for k in ("why", "weight", "locked")}
        ext = {r["task_id"]: dict(r) for r in c.execute("SELECT * FROM task_ext")}
        shaped = [shape(t, ext.get(t["id"]), plans.get(t["id"])) for t in tasks]
        # A daily item moved for today only (its own clock in the task app is left as it is).
        moved = {r["task_id"]: r["time"] for r in c.execute("SELECT task_id, time FROM day_time WHERE day = ?", (today.isoformat(),))}
        for t in shaped:
            if t["kind"] == "daily" and t["id"] in moved:
                t["due"] = datetime.combine(today, _clock(moved[t["id"]]), ZONE).isoformat(timespec="minutes")
        done_today = [shape(t, ext.get(t["id"]), plans.get(t["id"])) | {"done_at": t.get("done_at")}
                      for t in overview.get("done_today") or []]
        week_start = today - timedelta(days=(today.weekday() + 1) % 7)  # Sunday
        days = [(week_start + timedelta(days=i)).isoformat() for i in range(7)]
        log = [dict(r) for r in c.execute("SELECT task_id, day, state FROM daily_log WHERE day >= ?",
                                          ((today - timedelta(days=13)).isoformat(),))]
        scores = {r["day"]: bool(r["bed"]) for r in c.execute("SELECT day, bed FROM day_scores WHERE day >= ? AND bed IS NOT NULL", (days[0],))}
        anchor_days = {r["day"]: True for r in c.execute(
            "SELECT DISTINCT day FROM answers WHERE day >= ? AND anchor = 1 AND action IN ('done', 'floor_done')", (days[0],))}
        answers = [dict(r) for r in c.execute("SELECT task_id, action, reason, words, new_time, at, source FROM answers WHERE day = ? ORDER BY id",
                                              (today.isoformat(),))]
        mode = c.execute("SELECT mode FROM day_mode WHERE day = ?", (today.isoformat(),)).fetchone()
        return {
            "date": today.isoformat(),
            "time": now().strftime("%H:%M"),
            "zone": str(ZONE),
            "mode": mode["mode"] if mode else DEFAULT_MODE,
            "tasks": shaped,
            "done_today": done_today,
            "suggested": [t["id"] for t in (overview.get("suggested") or {}).get("still_open") or []],
            "routines": [slim_routine(r) for r in routines],
            "daily_log": log,
            "week": {"days": days, "bed": scores, "anchor": anchor_days},
            "answers_today": answers,
        }
    finally:
        c.close()


def slim_routine(r: dict) -> dict:
    out = {k: r.get(k) for k in ("id", "name", "kind", "streak", "best", "day", "floor_note", "level_today")}
    out["today"] = r.get("today")
    out["week"] = {k: (r.get("week") or {}).get(k) for k in ("score", "target")}
    out["history"] = [h if isinstance(h, dict) else {"state": h} for h in (r.get("history") or [])][-7:]
    out["breaks"] = (r.get("breaks") or [])[-5:]
    return out


# ---------------------------------------------------------------------------------------------------------------- changing

def _clock(value: str) -> time:
    h, m = (int(x) for x in value.split(":"))
    return time(h, m)


def _note_line(task: dict, line: str) -> str:
    text = task.get("description") or ""
    if "<" in text:
        return f"{text}<p>{line.replace('<', '&lt;')}</p>"
    return f"{text}\n\n{line}" if text else line


async def act(body: dict, source: str = "phone") -> dict:
    """One answer on a task: logged here, and applied to the task app where it changes the task."""
    action = body.get("action")
    if action not in ACTIONS:
        raise ValueError(f"action must be one of {', '.join(ACTIONS)}")
    task_id = int(body["task_id"])
    reason = body.get("reason")
    if reason is not None and reason not in REASONS:
        raise ValueError(f"reason must be one of {', '.join(REASONS)}")
    words = (body.get("words") or "").strip()[:500] or None
    tasks = await call("list_tasks", {}) or []
    task = next((t for t in tasks if t["id"] == task_id), None)
    if task is None and action != "undo":
        raise LookupError("no open task with this id")
    title = (task or {}).get("title") or body.get("title") or ""
    today = now().date()
    daily = task is not None and kind_of(task) == "daily"
    tomorrow = reason == "not_today" or bool(body.get("tomorrow"))
    new_time = None
    prev_due = prev_reminders = None
    if action in ("done", "floor_done", "drop") and task is not None:
        prev_due = task.get("due")
        prev_reminders = json.dumps(task.get("reminders") or [])
    if action in ("done", "floor_done"):
        await call("update_task", {"task_id": task_id, "done": True})
    elif action == "drop":
        if not words:
            raise ValueError("drop needs one line of why (words)")
        if daily:  # a daily item is skipped for today, never closed
            pass
        else:
            line = f"Dropped {today.strftime('%-d %b')}: {words}"
            await call("update_task", {"task_id": task_id, "done": True, "description": _note_line(task, line)})
    elif action in ("retime", "not_now") and (body.get("time") or (action == "not_now" and tomorrow)):
        due = parse_due(task.get("due")) or datetime.combine(today, time(19, 0), ZONE)
        if body.get("time"):
            target = datetime.combine(date.fromisoformat(body.get("date") or today.isoformat()), _clock(body["time"]), ZONE)
        else:
            target = datetime.combine(today + timedelta(days=1), due.timetz().replace(tzinfo=None), ZONE)
        if not daily:
            await call("update_task", {"task_id": task_id, "due": target.isoformat(timespec="minutes")})
        elif body.get("time") and target.date() == today:
            # A daily item keeps its own clock: today's new time is kept here and shown for today only.
            c0 = db()
            try:
                c0.execute("INSERT OR REPLACE INTO day_time (task_id, day, time) VALUES (?,?,?)", (task_id, today.isoformat(), body["time"]))
                c0.commit()
            finally:
                c0.close()
        new_time = target.isoformat(timespec="minutes")
    elif action == "retime":
        raise ValueError("retime needs a time (HH:MM)")
    elif action == "undo":
        # Puts the task back as it was before the last done, floor done or drop today: open, its due date and reminders
        # (a repeating task had moved to its next date), and that answer taken out of the log.
        c1 = db()
        try:
            last = c1.execute("SELECT id, prev_due, prev_reminders FROM answers WHERE task_id = ? AND day = ? AND action IN "
                              "('done','floor_done','drop') ORDER BY id DESC LIMIT 1", (task_id, today.isoformat())).fetchone()
            args = {"task_id": task_id, "done": False}
            if last and last["prev_due"]:
                args["due"] = last["prev_due"]
                if last["prev_reminders"]:
                    args["reminders"] = json.loads(last["prev_reminders"])
            await call("update_task", args)
            if last:
                c1.execute("DELETE FROM answers WHERE id = ?", (last["id"],))
                c1.commit()
        finally:
            c1.close()
        _undo_daily(task_id, today)  # a daily item's log for today goes too (it was done, floor or skipped)
        return {"ok": True, "action": action, "new_time": None, "restored_due": last["prev_due"] if last else None}
    c = db()
    try:
        c.execute("INSERT INTO answers (task_id, title, day, at, action, reason, words, new_time, source, app, anchor, prev_due, prev_reminders) "
                  "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                  (task_id, title, today.isoformat(), now().isoformat(timespec="seconds"), action, reason, words, new_time, source,
                   body.get("app"), int(((task or {}).get("priority") or 0) >= 5), prev_due, prev_reminders))
        if daily:
            # Not now with a time later today is not a skip; not now for tomorrow is.
            state = {"done": "done", "floor_done": "floor", "drop": "skipped"}.get(action)
            if action == "not_now" and (tomorrow or not body.get("time")):
                state = "skipped"
            if action == "undo":
                c.execute("DELETE FROM daily_log WHERE task_id = ? AND day = ?", (task_id, today.isoformat()))
            elif state:
                c.execute("INSERT OR REPLACE INTO daily_log (task_id, day, state, at, source, title) VALUES (?,?,?,?,?,?)",
                          (task_id, today.isoformat(), state, now().isoformat(timespec="seconds"), source, title))
        c.commit()
    finally:
        c.close()
    return {"ok": True, "action": action, "new_time": new_time}


def _undo_daily(task_id: int, today: date) -> dict:
    c = db()
    try:
        c.execute("DELETE FROM daily_log WHERE task_id = ? AND day = ?", (task_id, today.isoformat()))
        c.commit()
    finally:
        c.close()


EDITABLE = ("title", "notes", "due", "priority", "list")
EXT = ("short", "place", "floor", "insist", "kind")


async def edit(body: dict) -> dict:
    task_id = int(body["task_id"])
    args = {"task_id": task_id}
    if "title" in body:
        title = (body["title"] or "").strip()
        if not title:
            raise ValueError("a task needs a title")
        args["title"] = title[:250]
    if "notes" in body:
        args["description"] = body["notes"] or ""
    if "due" in body:
        args["due"] = body["due"] or ""
    if "priority" in body:
        args["priority"] = int(body["priority"])
    if "list" in body:
        args["project_id"] = int(body["list"])
    if len(args) > 1:
        await call("update_task", args)
    ext = {k: body[k] for k in EXT if k in body}
    if "place" in ext and ext["place"] and ext["place"] not in PLACES:
        raise ValueError(f"place must be one of {', '.join(PLACES)}")
    if "kind" in ext and ext["kind"] not in (None, "task", "daily", "objective", "milestone"):
        raise ValueError("kind must be task, daily, objective or milestone")
    if ext:
        c = db()
        try:
            row = c.execute("SELECT * FROM task_ext WHERE task_id = ?", (task_id,)).fetchone()
            cur = dict(row) if row else {"task_id": task_id}
            cur.update({k: (int(v) if k == "insist" and v is not None else v) for k, v in ext.items()})
            c.execute("INSERT OR REPLACE INTO task_ext (task_id, short, place, floor, insist, kind, updated) VALUES (?,?,?,?,?,?,?)",
                      (task_id, cur.get("short"), cur.get("place"), cur.get("floor"), cur.get("insist"), cur.get("kind"), _time.time()))
            c.commit()
        finally:
            c.close()
    return {"ok": True}


async def add(body: dict) -> dict:
    """A new task: for today at a time (a pick: start now, priority 3, two reminders), or into the Inbox (no date)."""
    title = (body.get("title") or "").strip()
    if not title:
        raise ValueError("a task needs a title")
    args: dict = {"title": title[:250]}
    if body.get("time"):
        due = datetime.combine(date.fromisoformat(body.get("date") or now().date().isoformat()), _clock(body["time"]), ZONE)
        args["due"] = due.isoformat(timespec="minutes")
        args["reminders"] = [(due - timedelta(minutes=30)).isoformat(timespec="minutes"), due.isoformat(timespec="minutes")]
        args["start"] = now().isoformat(timespec="minutes")
        args["priority"] = 3
    elif body.get("date"):
        args["due"] = body["date"]
    else:
        args["start"] = now().isoformat(timespec="minutes")
        args["priority"] = 3
    if body.get("notes"):
        args["description"] = body["notes"]
    created = await call("create_task", args)
    if body.get("place") and isinstance(created, dict) and created.get("id"):
        await edit({"task_id": created["id"], "place": body["place"]})
    return {"ok": True, "task": created}


async def routine(body: dict) -> dict:
    name = body.get("routine")
    day = body.get("date") or now().date().isoformat()
    if body.get("break") is not None:
        return {"ok": True, "routines": await call("routine_break", {"routine": name, "date": day, "undo": not body["break"]})}
    return {"ok": True, "routines": await call("routine_log", {"routine": name, "date": day, "done": bool(body.get("done", True)),
                                                               "level": body.get("level") or "full"})}


def set_mode(day: str, mode: str) -> dict:
    if mode not in MODES:
        raise ValueError("mode must be reset or normal")
    date.fromisoformat(day)
    c = db()
    try:
        c.execute("INSERT OR REPLACE INTO day_mode (day, mode, at) VALUES (?,?,?)", (day, mode, now().isoformat(timespec="seconds")))
        c.commit()
    finally:
        c.close()
    return {"ok": True, "day": day, "mode": mode}


def set_scores(body: dict) -> dict:
    """The phone sends the night's bed score each morning (O4): the Bedtime daily item of that day counts as done."""
    day = date.fromisoformat(body["day"]).isoformat()
    bed = body.get("bed")
    c = db()
    try:
        c.execute("INSERT OR REPLACE INTO day_scores (day, bed, at) VALUES (?,?,?)",
                  (day, None if bed is None else int(bool(bed)), now().isoformat(timespec="seconds")))
        if bed:
            for tid, title in body.get("bedtime_ids") or []:
                c.execute("INSERT OR REPLACE INTO daily_log (task_id, day, state, at, source, title) VALUES (?,?,?,?,?,?)",
                          (int(tid), day, "done", now().isoformat(timespec="seconds"), "phone_bed", title))
        c.commit()
    finally:
        c.close()
    return {"ok": True}


def insist_ids() -> set[int]:
    """Tasks he marked for the full-screen prompt on the phone (the prompt feed adds the prompt label to them)."""
    c = db()
    try:
        return {r["task_id"] for r in c.execute("SELECT task_id FROM task_ext WHERE insist = 1")}
    finally:
        c.close()


def answers_view(days: int = 7) -> dict:
    since = (now().date() - timedelta(days=max(1, min(days, 60)) - 1)).isoformat()
    c = db()
    try:
        answers = [dict(r) for r in c.execute("SELECT task_id, title, day, at, action, reason, words, new_time, source, app FROM answers WHERE day >= ? ORDER BY id", (since,))]
        log = [dict(r) for r in c.execute("SELECT task_id, title, day, state, source FROM daily_log WHERE day >= ? ORDER BY day, task_id", (since,))]
        modes = {r["day"]: r["mode"] for r in c.execute("SELECT day, mode FROM day_mode WHERE day >= ?", (since,))}
    finally:
        c.close()
    return {"since": since, "answers": answers, "daily_items": log, "modes": modes}


# ---------------------------------------------------------------------------------------------------------------- wiring

def register(mcp, phone_ok, tasks_call):
    """Adds the phone routes and the MCP tools to the relay. Returns the routes and the nightly loop."""
    from starlette.requests import Request
    from starlette.responses import JSONResponse
    from starlette.routing import Route

    global call
    call = tasks_call

    def guarded(fn, method="POST"):
        async def endpoint(request: Request):
            if not phone_ok(request):
                return JSONResponse({"error": "not this phone"}, status_code=401)
            try:
                body = await request.json() if method == "POST" else dict(request.query_params)
                result = fn(body)
                if asyncio.iscoroutine(result):
                    result = await result
                return JSONResponse(result)
            except (KeyError, ValueError, TypeError) as e:
                return JSONResponse({"error": str(e) or "bad request"}, status_code=400)
            except LookupError as e:
                return JSONResponse({"error": str(e)}, status_code=404)
            except Exception as e:
                print(f"tasks {fn.__name__}: {e!r}", flush=True)
                return JSONResponse({"error": "the task app did not answer"}, status_code=502)
        return endpoint

    routes = [
        Route("/phone/day", guarded(lambda _b: day_view(), "GET")),
        Route("/phone/act", guarded(lambda b: act(b, b.get("source") or "phone")), methods=["POST"]),
        Route("/phone/edit", guarded(edit), methods=["POST"]),
        Route("/phone/add", guarded(add), methods=["POST"]),
        Route("/phone/routine", guarded(routine), methods=["POST"]),
        Route("/phone/mode", guarded(lambda b: set_mode(b.get("date") or now().date().isoformat(), b.get("mode"))), methods=["POST"]),
        Route("/phone/scores", guarded(set_scores), methods=["POST"]),
    ]

    @mcp.tool(name="task_answers", description=(
        "His answers on tasks from the phone (Today screen, the full-screen prompt, notifications) over the last `days` days "
        "(default 7): start, done, floor_done, later, not_now (with reason not_today, no_time, blocked, dont_want, other and "
        "his words, and the new time if he gave one), drop (with why), retime, undo; and the daily items (repeating daily "
        "tasks: Bedtime, Good night, walk...) per day: done, floor, missed, skipped. A daily item is never an overdue "
        "decision: at night a missed one is logged here and moved to today at its time. Bedtime counts as done when the phone "
        "saw him in bed by 22:00 (source phone_bed)."))
    async def task_answers(days: int = 7) -> dict:
        return answers_view(days)

    @mcp.tool(name="set_day_mode", description=(
        "Sets the plan mode of a day (YYYY-MM-DD) for every device: 'reset' = one anchor, no picks or suggestions shown; "
        "'normal' = the anchor plus picks and Suggested. Default when unset: normal."))
    async def set_day_mode(day: str, mode: str) -> dict:
        return set_mode(day, mode)

    async def nightly():
        """Just after midnight (and every 30 minutes in case the relay was down then) roll the daily items."""
        while True:
            try:
                c = db()
                try:
                    await roll_daily(c, await call("list_tasks", {}) or [])
                finally:
                    c.close()
            except Exception as e:
                print(f"tasks roll: {e!r}", flush=True)
            await asyncio.sleep(1800)

    return routes, nightly
