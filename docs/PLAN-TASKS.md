# Lock Me In with tasks: plan to bring My Day in and leave Vikunja

**Decisions per feature (overlaps, keep or drop, conflicts): [MERGE-DECISIONS.md](MERGE-DECISIONS.md).** Where the two differ, that file wins.

Written 17 Dec 2026. Revised the same day after checking which version is live.

## 0. Which version this plan is based on

There are several copies of My Day on the server. Only one is live:

| Copy | What it is |
|---|---|
| `~/today-app`, main, commit `c1b282c` (28 Nov) | **Live.** `tasks.abdelouahab.xyz` serves this exact build (`index-CfKBS00c.js`), and it matches your screenshot of 17 Dec: NOW card, Next, Needs a decision, the day line. |
| `~/today-app-a`, `~/today-app-b` | Old helper copies from 10 Oct, when the first version was built in two parts. Not used. |
| GitHub `today-app` | Pushed 17 Dec (`9f28d27`): the live 28 Nov build and the 6 Dec spec now have a copy off the server. |
| `~/vikunja-mcp` | The live Claude connector (Task APP). |
| `docs/SPEC-FOR-DART-REBUILD.md` (6 Dec, not committed) | The Dart/Flutter idea. A proposal only; nothing was built. |

**Earlier plans, checked in the Self Discovery vault and in the other Claude sessions on the server:**
- **6 Dec, Money app session.** You asked for the structure of My Day and its link with Vikunja, "because I'm planning to build a Dart application for both iOS and Android" hosted on your own VPS. The answer was `docs/SPEC-FOR-DART-REBUILD.md`.
  - It ends with 6 decisions: drop Vikunja, keep the PWA, which new fields go first, one server for My Day and Money, the nightly job.
  - None were answered and nothing was built. The session moved on to the Money app's review and its Play upload.
  - The rest of that spec (its own server replacing Vikunja, SQLite, the same MCP tool names, partial updates, an import script, real fields for the notes) carries into this plan. Only the Flutter app is replaced by Lock Me In; iOS is out (see 0b).
- **The vault** has the 28 Nov redesign spec (`_system/Specs/My Day app redesign 2026-11-28.md`), the build brief and the decisions behind the rules. It has no plan to merge My Day into Lock Me In and no Dart plan.
  - The one Flutter mention is the Money app's Play handoff of 1 Dec, which says Money is "built with Flutter". That line is wrong: `~/money-app` is a web app inside a Capacitor Android shell.
- **The nightly suggester** (a scheduled Claude task at 00:45 that writes `_system/14 Suggester Log.md`) uses the task tools every night, so it is one more caller that must keep working through the switch.

## 0b. Settled on 17 Dec

**This is your app, for your phone. Android only, no iOS.** That settles the shape:
- **The tasks become part of Lock Me In:** native Kotlin and Compose, one APK, one icon, updated by Lock Me In's own updater as now. No Flutter, no second app, no store listing.
- **One user.** The server needs no accounts or sign-up, only:
  - the phone's existing token;
  - a sign-in for the laptop web;
  - Claude's secret MCP URL.
- **The laptop web stays** as the evening screen. It is the only other client.
- **Android-only tools are fair game:**
  - exact alarms and full-screen intents for rings;
  - the accessibility overlay for prompts;
  - a home-screen widget for NOW;
  - Quick Settings tiles;
  - notification actions (Done, Floor done, Later).
  None of these has to work anywhere else.

The first draft of this plan described My Day's October look (the gradient greeting card, "Today's three", coloured label chips). That was wrong. Everything below is based on the 28 Nov version and its spec, "redesign so it tells him what to do".

---

## 1. What My Day is now

**The screens (live).**
- **Header:** the date ("Thu 17 Dec"), with sync cloud, bell, search and settings icons.
- **NOW card:** the one filled card, blue to violet. It shows:
  - the single item for this minute: the next timed item within 90 minutes, else the last item that rang and is still open ("Still on it?"), else the anchor;
  - a short title (at most 6 words), time and place, and the floor;
  - buttons: Start or On it, Floor done, Drop, Done.
- **Next:** one line ("Next 19:30 Cook loubia in the kocotte · home").
- **Needs a decision:** anything overdue from any list, plus today's items that rang before the current one.
  - Red-edged cards with Done, New time and Drop.
  - New time offers today's free slots.
  - Drop asks one line why and marks the task done with that note; nothing is deleted.
  - 3 cards shown, then "N more".
- **The day line:** every timed item today, in time order, one line each: time, flag for the anchor, short title, place. "N done earlier" folds what is finished, with Undo. Swipe for done.
- **Anchor slot:** an anchor with no time, or "No anchor set" with an Ask Claude button.
- **Reset mode** (a setting, on by default since D-2026-11-21-1): no picks and no suggestions. In normal mode, Suggested (3 at most) and "More, if you have it in you" come back.
- **Evening mode (21:00 to 05:00):** only tonight's two items and tomorrow's first move.
- **Other tabs:**
  - Routines: streaks, freezes, floors, 30-day totals, French repair, Clean days;
  - Objectives: the week Sunday to Saturday, carried over, later, milestones;
  - Inbox: unsorted, waiting, next 7 days, later, other lists, completed.
- **Also:** search, the "What rang" bell, an offline outbox, and settings (theme, accent, corners, text size, background, plan mode).
- **Short, Place and Floor** are not real fields. They are read from lines in the task's notes (`Short: Money review`, `Place: home`, `Floor: enter the receipts`) or guessed from the title and labels.
- **Start and Floor done are stored only in the phone's browser.** The server has nowhere to keep them, so Claude and Lock Me In can't see them.

**Behind it.**
- **Vikunja 2.7** stores tasks, lists, labels, reminders and the login.
- **notify** (Python) does everything else:
  - Web Push every 30 s;
  - the nightly job (still log-only);
  - routines;
  - the day's suggestions and stretch, the night's plan notes, reasons, the rang list.
  It keeps all this in about 12 JSON files.
- **The connector** (Python, 23 tools) is what Claude, Self Discovery and the 00:45 planning task use.

**What the 28 Nov spec asked for and is still not built:**
1. **Week strip:** seven days with two dots each, bed (from the phone) and anchor floor, and W1 to W3 as one line each with a count. Objectives stop being tasks with a due time. It was waiting on Q3: does the app read the bed score from Lock Me In, or does Claude write it?
2. **Grey context rows in the day line:** work hours, gym, the five prayers, night start 21:30. Waiting on Q1, your work hours.
3. **Routines cleanup:**
   - "4 of last 7" and 7 dots instead of the 30-day wall of red;
   - after 14 days at zero, one question: "Pause, floor only, or keep?";
   - Break moves behind a long press.
4. **Bell cleanup:** the badge counts only what needs you, and "Rang today" moves into the bell. Your screenshot shows the bell at 10: it currently counts the decisions.
5. **Data:**
   - `short`, `place` and `floor` as real fields;
   - `day_plan` / `set_day_plan` so Claude sets the anchor and mode ahead;
   - `set_day_score`;
   - objectives as their own kind with a target and a count;
   - `context_blocks`;
   - overdue items flagged `needs_decision`.
   Vikunja has no place for any of these, which is why they live in notes today.
6. **Still open:** Q2 (French: pause, floor only, or keep) and Q4 (places other than home, parents, office, out).

---

## 2. What this shows

1. **Vikunja is now what blocks the redesign.** Every unbuilt item in section 1 needs a field Vikunja doesn't have:
   - short, place, floor;
   - Start and Floor done;
   - day plan, day score;
   - objectives with targets;
   - context blocks.
   The current workaround is to put "Key: value" lines in the notes and keep state in the browser. Owning the data store is what makes the remaining redesign possible, and what gives you "more freedom with the tasks".
2. **Lock Me In already holds half of the missing data:**
   - **Bed score (Q3):** Lock Me In knows when the phone went down for the night (`day_scores`).
   - **Prayer times for the grey rows:** Lock Me In computes fajr and the others for the task prompt and Salaat First.
   - **Floor done and Start:** the task prompt already records "Doing it now", "Done" and "Floor done", but in its own log, not in the task.
   In one app these answer each other directly, without a relay in between.
3. **Two apps now ask the same questions.**
   - My Day: NOW card (Start, Floor done, Done, Drop), Needs a decision, the "why" sheet on swipe.
   - Lock Me In: the task prompt (Doing it now, Done, Floor done, Later, Not now with a reason).
   That gives you two sets of buttons for one anchor, two logs, and two reminder systems (Web Push through Brave, which arrives late on Xiaomi, and Lock Me In's exact alarms).
4. **The notes still stand in for features** (from the 6 Dec count: 129 of 135 tasks have notes):
   - how a task ended;
   - links between tasks;
   - which W, T or decision it belongs to;
   - floor and steps;
   - "parked until payday";
   - who moved it;
   - miss counts.
5. **The laptop is the evening screen.** Your phone stays at the office in the evening, so the web version must keep working on the laptop.
6. **Claude is a third user.** Self Discovery, the night planning and the Protocol call the 23 tools by name. They must keep working, the same, through the switch.
7. **Dart/Flutter is not needed.** Flutter's reason was iOS plus Android, and iOS is out (0b). Lock Me In is native Kotlin with device-owner powers and an accessibility service, which a Flutter app can't host. One app means Kotlin/Compose, inside Lock Me In.
8. **The backend is already the right language.** notify, routines, the connector and the Lock Me In relay are all Python, with tests that can move across.

---

## 3. The shape I recommend

```
 Phone: Lock Me In (Kotlin)            Laptop: My Day web (kept, rewired)        Claude
   Today / Routines / Plan / Phone       the 28 Nov screens as now                tasks MCP (same 23 tools + new ones)
   local copy + outbox                   offline outbox as now                    Lock Me In MCP
   alarms, task prompt, overlays         Web Push for the laptop
        │                                       │                                     │
        └──────────── lockmein.abdelouahab.xyz (one Python server, SQLite) ───────────┘
           tasks, lists, labels, reminders, steps, relations, history, objectives,
           day plans and scores, context blocks, reasons, rings, routines, devices;
           nightly job and reminder loop in the same process
```

- **One server of our own** (the Lock Me In relay grows a task store; notify's rules move in). Vikunja, notify and the old connector are retired after a checked import and a 30-day read-only fallback. The tasks MCP keeps its secret URL and its 23 tool names, and gains the 28 Nov tools (`day_plan`, `set_day_plan`, `set_day_score`, ...).
- **Tasks inside Lock Me In.** Today, Routines and Plan screens in Compose, with a local offline copy and outbox.
  - Rings come from Lock Me In's exact alarms. The task prompt and the NOW card share one set of buttons and one log.
  - Bed score and prayer times are read on the phone itself.
- **The laptop keeps the web screens.** Its data calls change from Vikunja to the new server. It gets the new fields for free.

## 4. Data model (version 1)

| Table | Holds |
|---|---|
| `tasks` | title, **short** (30 chars), notes, list, **kind** (task, objective, milestone), **role** (anchor, pick, menu, standing, parked, fixed), due date plus optional time (no more 23:59), start, **place**, **floor**, minutes, **started_at**, **floor_done_at**, done_at, close_reason (done, dropped, parked, merged, replaced, duplicate) with outcome, snooze_until, snooze_on_task, objective_id, skip_count, miss_count, prompt (bool, replaces the label) and window_min |
| `task_steps`, `task_relations` | checklist; replaces, merged into, duplicate of, follows |
| `task_events` | every change, before and after, and by whom (phone, laptop, Claude, night job) |
| `objectives` | week, target, count, score (W1 to W3 leave the task list) |
| `day_plans` | date, mode (reset or normal), anchor, suggestions, stretch, locked/why/weight |
| `day_scores` | date, bed (from the phone), anchor floor, mood (from Lock Me In) |
| `context_blocks` | work hours, gym; prayers are computed |
| `labels`, `reminders`, `repeats`, `reasons`, `rings`, `routines`, `routine_days`, `devices` | as today |

Writes are partial updates. Creates carry an idempotency key, so a retried create from Claude can't make a duplicate.

## 5. Design: what to keep from each

**My Day today.** A dark blue to violet aurora backdrop and glass cards. A single gradient NOW card with a white Done pill. Short one-line rows with a time column. Red-edged decision cards. A floating bottom dock with a pill on the open tab. The Outfit-like rounded font. Your screenshot is this look.

**Lock Me In today.** "Quiet tonal": flat neutral surfaces, teal used only for meaning, no gradients, system font, a side drawer.

| Keep from My Day | Keep from Lock Me In | Drop or change |
|---|---|---|
| The NOW card as the one bright, filled surface, with the big white Done pill | Flat neutral surfaces for everything that is not NOW (calmer, cheaper to scroll, better at night) | The aurora backdrop and glass blur behind everything |
| Header = the date, with a few icons | Colour only for meaning, always with a word (Done, Overdue, Closed) | The blue-violet gradient becomes one accent: either keep the violet and retire Lock Me In's teal, or the reverse (choice 6 below) |
| "Next" as one line under NOW | Status badges and the protection state, moved to the Phone tab | Three equal pill buttons on each decision card: Done stays a pill, New time and Drop become text buttons, so 10 decisions don't make 30 pills |
| Needs a decision with a red edge, 3 shown then "N more" | | Bell badge counting decisions (the spec's bell cleanup) |
| The day line: time, flag, short title, place | | |
| Bottom dock with the pill tab | | |
| Swipes, Undo, light motion (off with reduced motion) | | |
| Evening mode | | |

**Tabs:** Today · Routines · Plan (objectives, inbox, next 7 days) · Phone (today's Home, health, use). The side drawer keeps settings, lists, the change window and emergency screens. The app opens on Today.

Before building screens I'll make two mockups, Today by day and in the evening, from your screenshot with this mix applied.

## 6. Steps, each released and usable on its own

| # | Step | Ends with | Size |
|---|---|---|---|
| 0 | **Push the live My Day to GitHub.** Done 17 Dec (`9f28d27`). | A backup of what you use today. | Done |
| 1 | **Server and import.** Schema, API, nightly job and reminder loop moved from notify. The 23 MCP tools on the new store. An import that turns the "Short / Place / Floor" lines and the notes ("Dropped...", "merged into #") into fields. Run side by side and compared daily. | A full checked copy; Vikunja untouched. | Large |
| 2 | **Switch-over.** The laptop web and the tasks MCP use the new server. Vikunja and notify are stopped and kept read-only for 30 days. **I ask you first** (it moves live data). | Same screens and tools, no Vikunja. | Medium |
| 3 | **Finish the 28 Nov redesign on the new data:** week strip with bed and anchor floor, objectives as their own kind, grey context rows, routines cleanup, bell cleanup, `set_day_plan`. Start and Floor done saved on the server. In the web app first. | The redesign done as specified. | Medium |
| 4 | **Today in Lock Me In:** NOW, Next, decisions, day line, evening mode, week strip. Exact-alarm rings with Done, Floor done and Later on the notification. A home-screen widget showing NOW. The task prompt and NOW share one store and one log. Offline copy and outbox. | Your day runs in Lock Me In on the phone. | Large |
| 5 | **The rest on the phone:** add, task sheet, Suggested and stretch (normal mode), Routines, Plan, search, What rang. | My Day fully inside Lock Me In. | Large |
| 6 | **From your notes:** close reason, relations, steps, snooze until, history, objective scoring on Saturday, miss count. | Notes are no longer used as fields. | Medium |
| 7 | **Lock Me In powers:** phone use per task window, optional focus for an anchor (always ends with "Not now" and a reason), bedtime joined with night mode. | The merged app. | Medium |

Your standing rules hold throughout: tests are never weakened, test builds never touch live data, nothing untested goes on your phone as device owner, and step 2 waits for your yes.

## 7. Risks

- **The move itself:** a dry-run import with a per-task diff; Vikunja's encrypted nightly backup continues; a 30-day read-only fallback.
- **Claude's tools:** every tool is run against old and new and the answers compared before the switch.
- **Rings during the switch:** the new loop runs in log-only mode next to notify, and the two "would ring" lists are compared.
- **Lock Me In grows:** tasks go in their own package and a pure-Kotlin rules module (tested like `TaskPrompts.kt`), sharing `menu-cases.json` and the `now.ts` cases with the server.

## 8. Your choices

1. ~~Kotlin or Dart/Flutter~~ Settled 17 Dec: Android only, inside Lock Me In (0b).
2. **Retire Vikunja** after the 30-day fallback? I recommend yes.
3. **Laptop:** keep the current web screens, rewired? I recommend yes.
4. **Nightly job:** keep it log-only after the move, or switch it to live?
5. **The four open questions from 28 Nov:**
   - Q1: your work hours, Monday to Friday;
   - Q2: French: pause it, floor only, or keep as is;
   - Q3: bed score: in one app this is simply read from Lock Me In (my recommendation);
   - Q4: places other than home, parents, office and out?
6. **Accent:** My Day's violet or Lock Me In's teal for the merged app?
7. **Mockups** of Today, day and evening, before step 4?
