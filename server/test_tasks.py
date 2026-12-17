"""Tests for server/tasks.py against a fake task app (no network, no live data). Run: python server/test_tasks.py"""
import asyncio
import os
import sys
import tempfile
from datetime import datetime, timedelta

os.environ["DATA_DIR"] = tempfile.mkdtemp()
sys.path.insert(0, os.path.dirname(__file__))
import tasks  # noqa: E402

TZ = tasks.ZONE


class FakeApp:
    def __init__(self, items):
        self.items = {t["id"]: t for t in items}
        self.calls = []

    async def __call__(self, name, args):
        self.calls.append((name, args))
        if name == "list_tasks":
            return [dict(t) for t in self.items.values() if not t.get("done")]
        if name == "day_overview":
            return {"anchors": [{"id": 1, "why": "Floor 10 min: link sent to 3 people.", "weight": "high"}],
                    "suggested": {"still_open": [{"id": 4}]}, "done_today": []}
        if name == "routine_status":
            return [{"id": "gym", "name": "Gym", "kind": "do", "week": {"score": 1, "target": 4}, "history": ["full", "missed"]}]
        if name == "update_task":
            t = self.items[args["task_id"]]
            if args.get("done") and t.get("repeat_after_days"):
                due = datetime.fromisoformat(t["due"]) + timedelta(days=t["repeat_after_days"])
                t["due"] = due.isoformat()
            else:
                for k, v in args.items():
                    if k == "description":
                        t["description"] = v
                    elif k != "task_id":
                        t[k] = v
            return t
        if name == "create_task":
            new = {"id": max(self.items) + 1, **args}
            self.items[new["id"]] = new
            return new
        if name in ("routine_log", "routine_break"):
            return [{"id": args["routine"]}]
        raise AssertionError(name)


def at(days, hh, mm):
    d = datetime.now(TZ).replace(hour=hh, minute=mm, second=0, microsecond=0) + timedelta(days=days)
    return d.isoformat()


def sample():
    return FakeApp([
        {"id": 1, "title": "Testers: send the link", "priority": 5, "due": at(0, 19, 45), "labels": ["outward"], "project_id": 1},
        {"id": 2, "title": "Bedtime: in bed, audio only", "priority": 2, "due": at(-3, 22, 0), "repeat_after_days": 1.0, "project_id": 1},
        {"id": 3, "title": "Walk after work", "priority": 2, "due": at(-1, 17, 15), "repeat_after_days": 1.0, "labels": ["out"],
         "description": "Floor: 10 min round the block", "project_id": 1},
        {"id": 4, "title": "Money app: read the spec", "priority": 3, "due": at(-1, 9, 45), "labels": ["quick", "home"], "project_id": 1},
        {"id": 5, "title": "W1: 12 testers opted in", "priority": 4, "due": at(2, 8, 0), "project_id": 1},
    ])


def run(coro):
    return asyncio.run(coro)


def test_daily_items_roll_to_today_and_log_missed():
    app = sample()
    tasks.call = app
    tasks._last_roll = 0
    view = run(tasks.day_view())
    by = {t["id"]: t for t in view["tasks"]}
    today = datetime.now(TZ).date()
    assert tasks.parse_due(by[2]["due"]).date() == today and tasks.parse_due(by[2]["due"]).hour == 22
    assert tasks.parse_due(by[3]["due"]).date() == today and tasks.parse_due(by[3]["due"]).minute == 15
    missed = {(r["task_id"], r["day"]) for r in view["daily_log"] if r["state"] == "missed"}
    assert (2, (today - timedelta(days=3)).isoformat()) in missed and (2, (today - timedelta(days=1)).isoformat()) in missed
    assert (3, (today - timedelta(days=1)).isoformat()) in missed
    # a one-off overdue task is not moved: it stays a decision
    assert tasks.parse_due(by[4]["due"]).date() < today


def test_shape_reads_kind_place_floor_insist():
    app = sample()
    tasks.call = app
    tasks._last_roll = 0
    by = {t["id"]: t for t in run(tasks.day_view())["tasks"]}
    assert by[1]["insist"] and by[1]["floor"] == "link sent to 3 people" and by[1]["weight"] == "high"
    assert by[2]["kind"] == "daily" and by[2]["bedtime"] and by[2]["insist"]
    assert by[3]["place"] == "out" and by[3]["floor"] == "10 min round the block" and not by[3]["insist"]
    assert by[4]["place"] == "home"
    assert by[5]["kind"] == "objective"


def test_done_on_a_daily_item_logs_it_and_the_app_moves_it():
    app = sample()
    tasks.call = app
    run(tasks.day_view())
    run(tasks.act({"task_id": 3, "action": "floor_done"}))
    run(tasks.act({"task_id": 1, "action": "floor_done"}))
    tasks._last_roll = 0
    assert run(tasks.day_view())["week"]["anchor"] == {datetime.now(TZ).date().isoformat(): True}
    today = datetime.now(TZ).date().isoformat()
    log = tasks.answers_view(1)
    assert any(r["task_id"] == 3 and r["day"] == today and r["state"] == "floor" for r in log["daily_items"])
    assert any(a["task_id"] == 3 and a["action"] == "floor_done" for a in log["answers"])


def test_not_now_with_a_time_moves_the_task_and_drop_needs_words():
    app = sample()
    tasks.call = app
    r = run(tasks.act({"task_id": 1, "action": "not_now", "reason": "no_time", "time": "21:00"}))
    assert "T21:00" in r["new_time"] and tasks.parse_due(app.items[1]["due"]).hour == 21
    try:
        run(tasks.act({"task_id": 4, "action": "drop"}))
        raise AssertionError("drop without words must fail")
    except ValueError:
        pass
    run(tasks.act({"task_id": 4, "action": "drop", "words": "not needed any more"}))
    assert app.items[4]["done"] and "Dropped" in app.items[4]["description"]
    try:
        run(tasks.act({"task_id": 1, "action": "not_now", "reason": "lazy"}))
        raise AssertionError("an unknown reason must fail")
    except ValueError:
        pass


def test_not_today_moves_a_one_off_to_tomorrow_same_time():
    app = sample()
    tasks.call = app
    run(tasks.act({"task_id": 1, "action": "not_now", "reason": "not_today"}))
    due = tasks.parse_due(app.items[1]["due"])
    assert due.date() == datetime.now(TZ).date() + timedelta(days=1) and (due.hour, due.minute) == (19, 45)


def test_edit_keeps_extra_fields_here_and_add_makes_a_pick():
    app = sample()
    tasks.call = app
    run(tasks.edit({"task_id": 4, "short": "Money spec", "place": "office", "insist": True}))
    tasks._last_roll = 0
    by = {t["id"]: t for t in run(tasks.day_view())["tasks"]}
    assert by[4]["short"] == "Money spec" and by[4]["place"] == "office" and by[4]["insist"]
    try:
        run(tasks.edit({"task_id": 4, "place": "moon"}))
        raise AssertionError("unknown place must fail")
    except ValueError:
        pass
    r = run(tasks.add({"title": "Call the bank", "time": "16:30"}))
    assert r["task"]["priority"] == 3 and "T16:30" in r["task"]["due"] and len(r["task"]["reminders"]) == 2


def test_mode_and_bed_score():
    app = sample()
    tasks.call = app
    today = datetime.now(TZ).date().isoformat()
    tasks.set_mode(today, "reset")
    tasks._last_roll = 0
    assert run(tasks.day_view())["mode"] == "reset"
    yesterday = (datetime.now(TZ).date() - timedelta(days=1)).isoformat()
    tasks.set_scores({"day": yesterday, "bed": True, "bedtime_ids": [[2, "Bedtime"]]})
    log = tasks.answers_view(3)["daily_items"]
    assert any(r["task_id"] == 2 and r["day"] == yesterday and r["state"] == "done" and r["source"] == "phone_bed" for r in log)



def test_a_daily_items_new_time_is_for_today_only():
    app = sample()
    tasks.call = app
    tasks._last_roll = 0
    run(tasks.day_view())  # rolls Walk to today 17:15
    before = app.items[3]["due"]
    run(tasks.act({"task_id": 3, "action": "retime", "time": "19:05"}))
    assert app.items[3]["due"] == before, "the habit's own clock is left as it is"
    by = {t["id"]: t for t in run(tasks.day_view())["tasks"]}
    assert "T19:05" in by[3]["due"], by[3]["due"]
    today = datetime.now(TZ).date().isoformat()
    log = tasks.answers_view(1)["daily_items"]
    assert not any(r["task_id"] == 3 and r["day"] == today and r["state"] == "skipped" for r in log)


def test_tomorrow_works_with_any_reason_and_skips_a_daily_item():
    app = sample()
    tasks.call = app
    tasks._last_roll = 0
    run(tasks.day_view())
    run(tasks.act({"task_id": 1, "action": "not_now", "reason": "blocked", "tomorrow": True}))
    tomorrow = (datetime.now(TZ) + timedelta(days=1)).date()
    assert tasks.parse_due(app.items[1]["due"]).date() == tomorrow and "T19:45" in app.items[1]["due"]
    walk = app.items[3]["due"]
    run(tasks.act({"task_id": 3, "action": "not_now", "reason": "no_time", "tomorrow": True}))
    assert app.items[3]["due"] == walk
    today = datetime.now(TZ).date().isoformat()
    assert any(r["task_id"] == 3 and r["day"] == today and r["state"] == "skipped" for r in tasks.answers_view(1)["daily_items"])


def test_undo_puts_a_repeating_task_back_on_its_date_with_its_reminders():
    # 17 Dec: "Yousef: the week's shop" ticked by mistake moved 7 days on and could not be found to untick.
    app = FakeApp([{"id": 231, "title": "Yousef: the week's shop", "priority": 3, "due": at(-1, 17, 15),
                    "repeat_after_days": 7.0, "reminders": [at(-1, 17, 0)], "project_id": 1}])
    tasks.call = app
    before = app.items[231]["due"]
    run(tasks.act({"task_id": 231, "action": "done"}))
    assert app.items[231]["due"] != before
    out = run(tasks.act({"task_id": 231, "action": "undo"}))
    assert out["restored_due"] == before and app.items[231]["due"] == before
    assert app.items[231]["reminders"] == [at(-1, 17, 0)] and app.items[231]["done"] is False
    assert not [a for a in tasks.answers_view(1)["answers"] if a["task_id"] == 231]


def test_insist_ids_lists_the_tasks_marked_for_the_prompt():
    app = sample()
    tasks.call = app
    run(tasks.edit({"task_id": 4, "insist": True}))
    assert 4 in tasks.insist_ids()


if __name__ == "__main__":
    n = 0
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
            n += 1
            print("ok", name)
    print(f"{n} passed")
