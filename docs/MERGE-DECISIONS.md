# My Day + Lock Me In: cross-check and decisions

17 Dec 2026. These are recommendations for you to accept, change or reject. Each one rests on the code of both apps and on live data read today:
- My Day: 37 open tasks, `day_overview`, routines;
- Lock Me In: `task_prompt_summary` for 8 to 17 Dec and `day_scores` for 16 Dec.

Plan and steps: [PLAN-TASKS.md](PLAN-TASKS.md). This file decides what the merged app does.

---

## 1. What the live data shows

| # | Finding | Evidence |
|---|---|---|
| E1 | **Daily habits are stored as repeating tasks, and they flood "Needs a decision".** A repeating task that isn't ticked stays overdue, so every skipped habit comes back as a decision the next day. | All 10 overdue items today are yesterday's daily items: Bedtime, Good night, Brush teeth, Write tomorrow's list, Morning check-in, Fatima chat, Walk, Hizb, Shop, Cook. Your screenshot shows them as 3 cards plus "7 more" and a bell at 10. |
| E2 | **Lock Me In already knows some of them were done.** | 16 Dec: phone in bed by 22:00 (0 minutes of screen after 22:00), yet task #149 "Bedtime" is open and asks for a decision today. |
| E3 | **The full-screen anchor prompt rarely ends in Done.** | 9 days: done 2, doing 2, not now 4 (reasons: "other" 4, "blocked" 1), never answered 2. "Not now" ends the prompt but doesn't move the anchor, so the task stays where it was. |
| E4 | **The nightly job has never run for real.** | `job_mode: log` since October. Claude's 00:45 suggester and the morning session do the planning instead. |
| E5 | **Weekly objectives are still tasks with a due time.** | W1, W2, W3 are tasks #220 to #222, due Sat 08:00, priority 4. |
| E6 | **The notes still carry the structure.** | Of 37 open tasks: 37 have notes, 17 a thread (T..), 15 a floor, 7 a "parked", 5 a W link. 0 use the Short or Place lines, so the app guesses. |
| E7 | **Mood and routines keep separate logs of the same event.** | 16 Dec 19:18: mood 1, "broke the clean days" (Lock Me In). The Clean days break itself is logged in My Day. |
| E8 | **Two kinds of reminder for the same day.** | 17:45 Gym rang through Web Push from My Day; the anchor prompt is drawn by Lock Me In. |
| E9 | **The plan mode is stored on each device.** | `mode: reset` is a browser setting, so the laptop and the phone can show different days. The reset ended on 5 Dec, and Claude's suggestions show anyway. |

---

## 2. Where both apps do the same thing: one way each

| # | Both do it | My Day | Lock Me In | **Decision** |
|---|---|---|---|---|
| O1 | Ask about the item due now | NOW card: Start, Floor done, Drop, Done | Full-screen prompt: Doing it now, Done, Floor done, Later 5/15, Not now + reason | **One set of answers, one log:** Start, Floor done, Done, Later, Not now. The NOW card and the prompt are two views of it, and an answer in either shows in both. **"Not now" asks for a new time today or "not today"** (fixes E3), so the anchor always ends up with a real time. |
| O2 | Reasons | Swipe "why": not today, no time, blocked, don't want, other + note | Not today, no time, blocked, don't want, other (typed or spoken) | **One list of five**, the same everywhere, with typed or spoken words. Stored once, in the task's history. |
| O3 | Reminders | Web Push every 30 s, late in deep sleep on Xiaomi, no buttons | Exact alarms, prompt over any app, held back during calls, Maps, bank apps, the camera and prayers | **Phone: Lock Me In only.** An exact alarm and a notification with Done, Floor done and Later. Full screen only for items marked "insist" (the anchor by default, bedtime). **Laptop: Web Push**, as now. The "What rang" list records both. |
| O4 | Bedtime | Task #149, repeats daily, ticked by hand | Bedtime prompt, `in_bed_by_22` from the screen | **Bedtime becomes a routine scored by the phone:** in bed by 22:00 is done, with no tick and never a decision (fixes E2). The 21:30 prompt stays. |
| O5 | Evening and night | Evening 21:00 to 05:00 (fixed) | Night 22:00 to fajr, nothing but bedtime after 21:30 | **One clock from Lock Me In:** evening mode from 21:30 (your "Good night" time) to fajr, computed. My Day's fixed 05:00 goes. |
| O6 | Prayer times | Not built (grey rows in the 28 Nov spec) | Computed (fajr 19°, isha 17°...) for prompts and holds | **Lock Me In's times feed the day line** as grey rows. |
| O7 | Morning check-in | "Yesterday's undone items" on first open; task #193 "Morning check-in" | 07:45 mood card | **One morning card** at the first unlock after 07:45: mood (1 to 5, words for 1 to 4), then yesterday's undone one-off tasks, one tap each. Daily items are not asked about (D1). #193 stays a task for the Claude session. |
| O8 | Day scores | Week strip planned: bed and anchor floor | `day_scores` | **The week strip reads the phone's day scores directly** (the 28 Nov Q3, answered by the merge). |
| O9 | Clean days / No watching | Self-reported break routines | Knows video-app minutes, filter blocks, moods | **Still self-reported, with evidence shown.** On a day the phone saw watching or a mood note names it, the routine asks "Was this a break?" He confirms; the phone never logs a break on its own. A record kept on trust stays honest (E7). |
| O10 | Weekly view | Objectives tab, Saturday scoring by Claude | `weekly_report` | **One weekly page:** objectives with counts next to the phone's 7 rows (bed, screen after 21:30, tries). Both MCP reports return it. |
| O11 | Offline | Browser copy and outbox | Local-first | **A local Room store on the phone,** with the outbox replayed in order. The laptop keeps its browser copy. |
| O12 | Look and settings | Accent, corners, text size, backgrounds | Quiet tonal, system dark mode | **One theme.** Drop the corner, background and text-size pickers (Android's font size covers text). Light and dark follow the system. |
| O13 | Plan mode | Browser setting | n/a | **A field on the day plan on the server,** set by Claude or by you. The same on every device (fixes E9). |
| O14 | Claude's access | Tasks MCP (23 tools) | Lock Me In MCP | **Two endpoints kept on one server,** so no tool name changes. The tasks tools gain phone facts (bed, mood, phone use in the task's window); the phone tools gain task answers. |

---

## 3. What only My Day has: keep, change or drop

| # | Feature | **Decision** | Why |
|---|---|---|---|
| D1 | Daily items as repeating tasks | **Change.** They become *daily items*: a routine with a time. They show in the day line and ring. A missed one closes itself at the end of the day as missed (counted in its score) and **never** appears in Needs a decision. | E1: they are 10 of 10 decisions today. |
| D2 | NOW, Next, Needs a decision, day line, anchor slot, evening | **Keep**, as the Today screen. Needs a decision holds one-off tasks only. | The 28 Nov redesign, which you use and like. |
| D3 | Priority doing four jobs | **Change** to real fields: `role` (anchor, pick, menu, standing, parked, fixed), `skip_count`, `miss_count`. | Free to customise; no more guessing. |
| D4 | Short, Place, Floor read from notes | **Change** to fields. The import fills Floor from the notes (15 tasks); Claude writes Short. | E6. |
| D5 | Nightly aging and anchor promotion | **Drop the automatic changes; keep the counts.** Each night the server records skips, misses and passes as data. Claude's suggester decides what moves. | E4: log-only for 2 months; the planning already happens through Claude. |
| D6 | Suggested (5) and stretch (3) | **Keep, Claude-set first.** The rule-based fallback stays. At most 3 shown, valid today or within 2 days (28 Nov spec). | Claude set today's list. |
| D7 | Locked picks with why and weight | **Keep** as day plan notes. | The suggester uses them. |
| D8 | Routines with streaks, freezes and French repair | **Simplify:** "4 of last 7" and 7 dots; floor kept; streaks behind a tap; **drop freezes and repair**; Break behind a long press. | 28 Nov rule "scores, not streaks"; French is parked (vault 15 Dec). |
| D9 | W1 to W3 as tasks | **Change** to objectives with a target and a count, shown in the week strip, linked to tasks and routines. | E5. |
| D10 | Milestones and the Inbox views | **Keep** in a Plan tab: Unsorted, Waiting, Next 7 days, Later, Parked, Done (7 days). | "Nothing vanishes" stays a test. |
| D11 | Labels | **Split:** place labels (home, out, office, parents) become the `place` field; quick, deep and outward stay as tags. | E6. |
| D12 | Search, swipes, 5-second Undo, task sheet, repeat, reminders, Ask Claude | **Keep.** | Small and used. |
| D13 | Bell | **Keep**, counting only what needs you. Rings move inside it. | 28 Nov spec P6. |
| D14 | Vikunja login | **Replace** with one sign-in for the laptop web; the phone uses its existing token. | One user. |

## 4. What only Lock Me In has, now applied to tasks

| # | Feature | **Decision** |
|---|---|---|
| L1 | Phone use per app | **Add per task window:** "During the anchor: Instagram 12 min". Shown in the task's history and in `day_scores`. |
| L2 | Prompt holds (call, Maps, bank, camera, prayer app) | **Apply to every ring,** not only to prompts. |
| L3 | Change gate | **Tasks, routines and plans are never gated:** they are yours to change at any time. Only loosening a protection (for example turning off focus for anchors, item L4) goes through the weekly window. |
| L4 | Closing apps | **Later, opt-in per task:** focus for an anchor closes chosen apps during its window. "Not now" with a reason always ends it. Off by default. |
| L5 | Location (`PhoneLocation`) | **Not in version 1.** "Walk, phone at home" could be checked one day; not worth it now. |
| L6 | Mood | **Kept** as now; mood notes link to a routine or task when they name one (E7). |

## 5. Conflicts and how each is settled

| Conflict | Settled by |
|---|---|
| Evening at 21:00 (My Day) vs prompts ending at 21:30 vs night at 22:00 | O5: evening from 21:30, night from 22:00, morning at fajr. |
| Which items prompt: priority 5, a "prompt" label or a "Bedtime" title | O3: every timed item rings; an `insist` field decides full screen (on for the anchor and bedtime). The label and the title rule go. |
| Done from the prompt goes through the relay; Start and Floor done stay in the browser | O1: one store; every answer is a task event. |
| Two reason lists | O2. |
| The anchor's "not now" leaves it in place | O1: a new time or "not today". |
| Repeating daily tasks overdue every morning | D1. |

## 6. Your open choices, with my recommendation

| Choice | **Recommendation** |
|---|---|
| Retire Vikunja | **Yes**, after a 30-day read-only fallback. |
| Laptop | **Keep the web app,** rewired to the new server. It will show the same Today (daily items, the new decisions rule) once step 3 is done. |
| Nightly job | **Counts only, no automatic changes** (D5). |
| First new fields | role, short, place, floor, insist, close_reason with outcome, objective link, daily items. Steps, relations and snooze come in a later step. |
| Q1 work hours | Need your answer. I'll assume **Mon to Fri 09:00 to 18:00** (the spec's default) until you correct it. |
| Q2 French | Already decided in the vault: **parked** (15 Dec). Archived as a routine; nothing to show. |
| Q3 bed score | **From the phone** (O4, O8). |
| Q4 places | **home, out, office, parents.** No others in your 37 tasks. |
| Accent | **My Day's blue-violet as the one accent** (the NOW card, the selected tab). Lock Me In's teal goes; green, amber and red stay for status. |
| Mockups | **Yes,** of Today by day and in the evening, before step 4. |

## 7. What this changes in the steps

1. **Step 3 starts with D1 (daily items) and O13 (plan mode on the server).** Together they remove the 10-card pile and the stale reset mode, on the laptop and on the phone, before any Lock Me In screen exists.
2. **Step 4 brings O1 to O8 together:** one set of answers, phone rings, bedtime scored by the phone, one morning card, the week strip.
3. **D5 shrinks step 1:** the nightly job moves over as counting only, which is less to port and less risk.
