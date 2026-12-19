package app.lockmein

import android.content.Context
import android.util.Base64
import app.lockmein.core.AppList
import app.lockmein.core.BlockLabel
import app.lockmein.core.EventKind
import app.lockmein.core.FilterJudge
import app.lockmein.core.ListOp
import app.lockmein.core.PhoneUse
import app.lockmein.core.RemoteSettings
import app.lockmein.core.Reports
import app.lockmein.core.ReviewWindow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

/**
 * The MCP's calls, run on the phone through the same code the app's screens call (ChangeManager, FeedbackStore), so the MCP can
 * do what the app allows and nothing more: tightening applies at once, opening anything up becomes a request for the Sunday
 * review, approving works only in the weekly window, review labels and screenshots only in the daily review window. No friend's
 * code or holder code, no removal, no setup reset. Every change is logged as made through the MCP.
 */
class RemoteCommands(private val context: Context) {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val hms = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
    private val BRIEF_MAX_CHARS = 8_000
    private val manager by lazy { ChangeManager(context) }
    private val inventory by lazy { DeviceInventory(context) }
    private val events by lazy { EventLog(context) }

    /** Answers (ok, data or error). Never throws. */
    fun run(tool: String, args: JsonObject): Result<JsonElement> = runCatching {
        fun s(name: String) = args[name]?.jsonPrimitive?.contentOrNull
        fun need(name: String) = requireNotNull(s(name)?.takeIf { it.isNotBlank() }) { "$name is missing" }
        val now = TrustedClock(context).now()
        when (tool) {
            "status" -> status(now)
            "phone_use" -> phoneUse(s("day")?.let(LocalDate::parse) ?: LocalDate.now(zone))
            "notifications" -> notifications(s("day")?.let(LocalDate::parse) ?: LocalDate.now(zone).minusDays(1), now)
            "morning_brief" -> morningBrief(s("day")?.let(LocalDate::parse) ?: LocalDate.now(zone).minusDays(1), now)
            "day_scores" -> dayScores(s("day")?.let(LocalDate::parse) ?: LocalDate.now(zone).minusDays(1), now)
            "task_prompts" -> taskPrompts(s("day")?.let(LocalDate::parse) ?: now.atZone(zone).toLocalDate())
            "task_prompt_summary" -> taskPromptSummary((s("days")?.toLongOrNull() ?: 7L).coerceIn(1, 90), now)
            "mood" -> {
                val end = s("end")?.let(LocalDate::parse) ?: LocalDate.now(zone)
                val start = s("start")?.let(LocalDate::parse) ?: end.minusDays(6)
                buildJsonArray {
                    MoodLog(context).read().filter { val d = it.at.atZone(zone).toLocalDate(); !d.isBefore(start) && !d.isAfter(end) }.forEach {
                        add(buildJsonObject { put("at", it.at.atZone(zone).toLocalDateTime().toString()); put("score", it.score); put("asked", it.asked); put("note", it.note) })
                    }
                }
            }
            "phone_use_events" -> phoneUseEvents(LocalDate.parse(need("start")), s("end")?.let(LocalDate::parse) ?: LocalDate.now(zone))
            "weekly_report" -> {
                val days = (s("days")?.toLongOrNull() ?: 7L).coerceIn(1, 90)
                val starts = PhoneUseLog(context).firstDay()?.let { "\nPhone-use log kept from $it (nothing was recorded before it)." }.orEmpty()
                // Spec N4: one row a day (at most 14), from the phone-use log's first day on.
                val today = now.atZone(zone).toLocalDate()
                val first = PhoneUseLog(context).firstDay()
                val rows = (minOf(days, 14L) downTo 1L).map { today.minusDays(it) }.filter { first == null || !it.isBefore(first) }
                val table = if (rows.isEmpty()) "" else "\n\n" + app.lockmein.core.WeeklyTable.text(rows.map { scoresFor(it, now) }, zone)
                // Spec F7: per app, blocks and the share called wrong over the same days.
                val rates = app.lockmein.core.Feedback.falseRates(FeedbackStore(context).records(), now.minus(Duration.ofDays(days)), now)
                val falseText = if (rates.isEmpty()) "" else "\n\nBlocks called wrong, per app: " +
                    rates.joinToString("; ") { "${inventory.label(it.pkg).ifBlank { it.pkg }} ${it.calledWrong} of ${it.blocks} (${Math.round(it.rate * 100)}%)" }
                // Spec of 2026-12-06: the task prompts, one line a day.
                val promptDays = (minOf(days, 14L) downTo 1L).map { today.minusDays(it) }
                val history = TaskPromptHistory.all(context)
                val prompts = "\n\n" + app.lockmein.core.TaskPromptDay.text(promptDays.map { app.lockmein.core.TaskPromptDay.of(it, history) })
                // Spec of 2026-12-19: one line per week for the Saturday night bank, once it is on or was used.
                val all = events.read()
                val bankDays = (days downTo 1L).map { today.minusDays(it) }.filter { app.lockmein.core.NightBank.DAYS[it.dayOfWeek.value - 1] in manager.config().nightBank.days }
                val bankUses = bankDays.map { it to app.lockmein.core.NightBank.summary(all, it, zone) }
                val bankText = if (!manager.config().nightBank.enabled && bankUses.all { it.second == null }) "" else "\n\nSaturday bank: " +
                    bankUses.joinToString("; ") { (d, b) -> if (b == null) "$d not used" else "$d used, ${b.usedMinutes} min, ${b.endReason ?: "running"}" }
                JsonPrimitive(Reports.week(all, now, Duration.ofDays(days)).toText(zone) + falseText + table + prompts + bankText + starts)
            }
            "events" -> {
                val kind = s("kind")?.let { EventKind.valueOf(it.uppercase()) }
                val limit = (s("limit")?.toIntOrNull() ?: 100).coerceIn(1, 1000)
                buildJsonArray {
                    events.read().map(Reports::legacy).asReversed().filter { kind == null || it.kind == kind }.take(limit).forEach {
                        add(buildJsonObject { put("at", it.at.atZone(zone).toString()); put("kind", it.kind.name); put("detail", it.detail) })
                    }
                }
            }
            "apps" -> apps()
            "requests" -> requests()
            "settings" -> Json.parseToJsonElement(app.lockmein.core.ConfigCodec.encode(manager.config()))
            "filter_blocks" -> {
                val limit = (s("limit")?.toIntOrNull() ?: 100).coerceIn(1, 500)
                Json.parseToJsonElement(app.lockmein.core.Feedback.encode(FeedbackStore(context).records().sortedByDescending { it.atMillis }.take(limit)))
            }
            "filter_screenshot" -> {
                require(ReviewWindow.isOpen(now, zone)) { "Screenshots open only in the review window, 19:30 to 20:00." }
                val store = FeedbackStore(context)
                val r = requireNotNull(store.records().firstOrNull { it.id == need("block_id") }) { "No such block." }
                val img = requireNotNull(store.image(r)) { "This block has no screenshot." }
                buildJsonObject { put("block_id", r.id); put("jpeg_base64", Base64.encodeToString(img, Base64.NO_WRAP)) }
            }

            "edit_list" -> {
                val list = AppList.valueOf(need("list").uppercase())
                val op = ListOp.valueOf(need("op").uppercase())
                outcome(manager.editList(list, op, installed(need("package")), now), "edit_list $op ${s("package")} on $list")
            }
            "release_app" -> outcome(manager.releaseApp(installed(need("package")), now), "release_app ${s("package")}")
            "request_browser" -> outcome(manager.approveBrowser(installed(need("package")), now), "request_browser ${s("package")}")
            "change_setting" -> {
                val updated = RemoteSettings.apply(manager.config(), need("field"), need("value"))
                outcome(manager.saveSettings(updated, now), "change_setting ${s("field")}=${s("value")}")
            }
            "set_app_strictness" -> {
                val config = manager.config()
                val pkg = need("package")
                require(pkg in config.watchedApps) { "$pkg is not on the watched list." }
                val offsets = (config.filterAppOffsets + (pkg to RemoteSettings.strictness(need("level")))).filterValues { it != 0f }
                outcome(manager.saveSettings(config.copy(filterAppOffsets = offsets), now), "set_app_strictness $pkg ${s("level")}")
            }
            "cancel_request" -> outcome(manager.cancelRequest(need("id"), now), "cancel_request ${s("id")}")
            "review_request" -> when (need("decision").uppercase()) {
                "APPROVE" -> outcome(manager.approveSundayRequest(need("id"), now, NetworkClock.now()), "approve ${s("id")}")
                "DISMISS" -> outcome(manager.dismissSundayRequest(need("id"), now), "dismiss ${s("id")}")
                else -> throw IllegalArgumentException("decision must be APPROVE or DISMISS")
            }
            "label_block" -> {
                require(ReviewWindow.isOpen(now, zone)) { "Labels open only in the review window, 19:30 to 20:00." }
                val label = when (need("label").uppercase()) { "WRONG" -> BlockLabel.WRONG; "CORRECT" -> BlockLabel.CORRECT; else -> throw IllegalArgumentException("label must be WRONG or CORRECT") }
                val store = FeedbackStore(context)
                require(store.records().any { it.id == need("block_id") && it.waiting }) { "No saved block with that id is waiting." }
                store.label(need("block_id"), label, now, s("reason"))
                logged("label_block ${s("block_id")} $label${s("reason")?.let { " ($it)" }.orEmpty()}")
                JsonPrimitive("Labelled ${label.name.lowercase()}.")
            }
            "install_judge" -> {
                val judge = Json { ignoreUnknownKeys = true }.decodeFromString(FilterJudge.serializer(), need("judge_json"))
                judge.problem()?.let { throw IllegalArgumentException(it) }
                outcome(manager.saveSettings(manager.config().copy(filterJudge = judge), now), "install_judge ${judge.version}")
            }
            "remove_judge" -> outcome(manager.saveSettings(manager.config().copy(filterJudge = null), now), "remove_judge")
            else -> throw IllegalArgumentException("Unknown tool $tool.")
        }
    }

    private fun installed(pkg: String): String {
        require(runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess) { "$pkg is not installed on the phone." }
        return pkg
    }

    private fun logged(what: String) = events.add(EventKind.REMOTE_CHANGE, what)

    /** The app's own answer, word for word; a refusal is an error for the MCP. */
    private fun outcome(o: Outcome, what: String): JsonElement {
        logged("$what: ${if (o is Outcome.Done) o.message else (o as Outcome.Refused).reason}")
        return when (o) {
            is Outcome.Done -> JsonPrimitive(o.message)
            is Outcome.Refused -> throw IllegalStateException(o.reason)
        }
    }

    private fun status(now: java.time.Instant): JsonElement {
        val store = ConfigStore(context)
        val config = store.load()
        return buildJsonObject {
            put("protection_on", store.protectionActive)
            put("app_version", BuildConfig.VERSION_NAME)
            if (config != null) {
                put("phase", Rules.schedule(config, zone).phaseAt(now).toString())
                put("exact_alarms", context.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms())
                LockState(context).nextPassAt.takeIf { it > 0 }?.let { put("next_pass", hms.format(java.time.Instant.ofEpochMilli(it).atZone(zone))) }
                put("closed_now", buildJsonArray {
                    ClosedReasons.all(context, config, now).filter { it.closedNow }.forEach {
                        add(buildJsonObject { put("package", it.packageName); put("app", inventory.label(it.packageName)); put("why", it.why) })
                    }
                })
            }
            put("screen_filter_working", FilterService.isWorking(context))
            put("training", buildJsonObject { TrainingUpload.state(context).forEach { (k, v) -> put(k, v) } })
            put("checks", buildJsonArray {
                runCatching { Health(context).check(now) }.getOrDefault(emptyList()).forEach {
                    add(buildJsonObject { put("check", it.title); put("ok", it.ok); put("detail", it.detail) })
                }
            })
        }
    }

    private fun ignored(): Set<String> {
        val home = context.packageManager.resolveActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
        return setOfNotNull(home, "com.android.systemui")
    }

    private fun phoneUse(day: LocalDate): JsonElement {
        val u = PhoneUse.summarize(PhoneUseLog(context).read(day), day, zone, java.time.Instant.now(), ignored())
        return buildJsonObject {
            put("day", day.toString())
            put("screen_minutes", u.screenMillis / 60_000)
            put("unlocks", u.unlocks)
            put("notifications", u.notifications)
            put("first_unlock", u.firstUnlock?.atZone(zone)?.toLocalTime()?.toString())
            put("last_screen_off", u.lastScreenOff?.atZone(zone)?.toLocalTime()?.toString())
            put("tries_on_closed_apps", u.blockedTries)
            put("apps", buildJsonArray {
                u.apps.forEach {
                    add(buildJsonObject {
                        put("package", it.pkg); put("app", inventory.label(it.pkg)); put("minutes", it.millis / 60_000.0)
                        put("opens", it.opens); put("notifications", it.notifications); put("tries_while_closed", it.tries)
                    })
                }
            })
        }
    }

    private fun scoresFor(day: LocalDate, now: java.time.Instant): app.lockmein.core.DayScores {
        val config = manager.config()
        val log = PhoneUseLog(context)
        val uses = log.read(day) + log.read(day.plusDays(1)).filter { it.at.atZone(zone).toLocalDate() == day.plusDays(1) }
        val blocks = FeedbackStore(context).records().map { java.time.Instant.ofEpochMilli(it.atMillis) to it.pkg }
        val fajr = app.lockmein.core.AstronomicalFajr(config.fajrConfig(), zone)
        return app.lockmein.core.Slides.day(day, zone, now, uses, events.read(), blocks, MoodLog(context).read(), fajr::fajr, ignored())
    }

    private fun taskPrompts(day: LocalDate): JsonElement {
        fun at(ms: Long) = if (ms <= 0) null else hms.format(java.time.Instant.ofEpochMilli(ms).atZone(zone))
        val pauses = events.read().filter { it.kind == EventKind.TASK_PROMPT_PAUSED && it.at.atZone(zone).toLocalDate() == day }
        return buildJsonObject {
            put("day", day.toString())
            put("prompts", buildJsonArray {
                TaskPromptHistory.on(context, day).forEach { r ->
                    add(buildJsonObject {
                        put("task_id", r.taskId); put("title", r.title); put("anchor", r.anchor); put("bedtime", r.bedtime)
                        put("window_start", at(r.startMs)); put("window_end", at(r.endMs))
                        put("prompts", r.prompts); put("laters", r.snoozes); put("not_now_hides", r.hides); put("answer", r.answer)
                        put("reason", r.reason); put("reason_words", r.reasonText); put("answered_at", at(r.answeredAtMs))
                        put("app_in_front", r.appInFront?.takeIf { it.isNotEmpty() }?.let { inventory.label(it).ifBlank { it } })
                    })
                }
            })
            put("pauses", buildJsonArray { pauses.forEach { add(buildJsonObject { put("at", hms.format(it.at.atZone(zone))); put("detail", it.detail) }) } })
        }
    }

    private fun taskPromptSummary(days: Long, now: java.time.Instant): JsonElement {
        val today = now.atZone(zone).toLocalDate()
        val history = TaskPromptHistory.all(context)
        val range = (days - 1 downTo 0L).map { today.minusDays(it) }
        val summaries = range.map { app.lockmein.core.TaskPromptDay.of(it, history) }
        val pauses = events.read().filter { it.kind == EventKind.TASK_PROMPT_PAUSED && !it.at.atZone(zone).toLocalDate().isBefore(range.first()) }
        return buildJsonObject {
            put("days", buildJsonArray {
                summaries.forEach { d ->
                    add(buildJsonObject {
                        put("day", d.day.toString()); put("windows", d.windows); put("prompts", d.prompts); put("laters", d.snoozes)
                        put("done", d.done); put("doing", d.doing); put("not_now", d.notNow); put("never_answered", d.neverAnswered)
                        put("anchor_answered", d.anchorAnswered); put("anchor_answer", d.anchorAnswer)
                    })
                }
            })
            put("reasons", buildJsonObject {
                summaries.flatMap { it.reasons.entries }.groupBy({ it.key }, { it.value }).forEach { (k, v) -> put(k, v.sum()) }
            })
            put("pauses", buildJsonArray { pauses.forEach { add(buildJsonObject { put("at", it.at.atZone(zone).toLocalDateTime().toString()); put("detail", it.detail) }) } })
        }
    }

    /** In bed by 22:00 on the night of [day] (O4), or null when it can't be told yet. */
    fun bedScore(day: LocalDate): Boolean? = scoresFor(day, TrustedClock(context).now()).inBedBy22

    private fun dayScores(day: LocalDate, now: java.time.Instant): JsonElement {
        val log = PhoneUseLog(context)
        val d = scoresFor(day, now)
        fun name(pkg: String?) = pkg?.takeIf { it.isNotEmpty() }?.let { inventory.label(it) }
        fun leads(list: List<app.lockmein.core.Lead>) = buildJsonArray {
            list.forEach { l ->
                add(buildJsonObject {
                    put("at", hms.format(l.at.atZone(zone))); put("app", name(l.app) ?: "not named")
                    put("previous_app", name(l.previousApp)); put("seconds_since_unlock", l.sinceUnlockSeconds)
                    put("started_by_notification_from", name(l.startedBy) ?: if (l.sessionKnown) "no notification" else null)
                    l.over?.let { put("dialog_over", name(it)) }
                    l.page?.let { put("settings_page", it) }
                })
            }
        }
        return buildJsonObject {
            put("day", day.toString())
            put("in_bed_by_22", d.inBedBy22)
            put("screen_minutes_22_to_04", d.screenMinutes22To04)
            put("apps_22_to_04", buildJsonArray { d.apps22To04.forEach { a -> add(buildJsonObject { put("app", name(a.pkg)); put("minutes", a.millis / 60_000.0) }) } })
            put("screen_minutes_after_22", d.screenMinutesAfter22)
            put("screen_minutes_2130_to_fajr", d.screenMinutesNight)
            put("screen_minutes_midnight_to_fajr", d.screenMinutesBeforeFajr)
            put("screen_minutes", d.screenMinutes)
            put("unlocks", d.unlocks)
            put("tries", leads(d.tries))
            put("filter_blocks", leads(d.blocks))
            put("requests_to_open_up", d.loosenAsked)
            put("tightenings", d.tightened)
            put("top_apps", buildJsonArray { d.topApps.forEach { a -> add(buildJsonObject { put("app", name(a.pkg)); put("minutes", a.millis / 60_000) }) } })
            put("moods", buildJsonArray { d.moods.forEach { m -> add(buildJsonObject { put("at", hms.format(m.at.atZone(zone))); put("score", m.score); put("asked", m.asked); put("note", m.note) }) } })
            put("center_prompts", buildJsonArray {
                PromptLog(context).read().filter { it.at.atZone(zone).toLocalDate() == day }.forEach { p ->
                    add(buildJsonObject {
                        put("slot", p.slot); put("at", hms.format(p.at.atZone(zone))); put("result", p.result); put("score", p.score)
                        put("laters", p.snoozes); put("app_before", p.appBefore.takeIf { it.isNotEmpty() }?.let { name(it) }); put("seconds_since_unlock", p.secondsSinceUnlock)
                    })
                }
            })
            // Spec of 2026-12-06: was the anchor's prompt answered, and how.
            val anchorDay = app.lockmein.core.TaskPromptDay.of(day, TaskPromptHistory.on(context, day))
            // Spec of 2026-12-19: the Saturday night bank started this evening, if it was used.
            val bank = app.lockmein.core.NightBank.summary(events.read(), day, zone)
            put("bank_used_minutes", bank?.usedMinutes)
            put("bank_started_at", bank?.startedAt?.let { hms.format(it.atZone(zone)) })
            put("bank_ended_at", bank?.endedAt?.let { hms.format(it.atZone(zone)) })
            put("bank_end_reason", bank?.endReason)
            put("anchor_prompt_answered", anchorDay.anchorAnswered)
            put("anchor_prompt_answer", anchorDay.anchorAnswer)
            put("usage_log_starts", log.firstDay()?.toString())
            put("notification_access", NotifyListener.enabled(context))
        }
    }

    /** Spec N1: notification counts per app and hour, the unlocks they started, the night's. Counts only, never names or text. */
    private fun notifications(day: LocalDate, now: java.time.Instant): JsonElement {
        val config = manager.config()
        val log = PhoneUseLog(context)
        val uses = log.read(day) + log.read(day.plusDays(1)).filter { it.at.atZone(zone).toLocalDate() == day.plusDays(1) }
        val fajr = app.lockmein.core.AstronomicalFajr(config.fajrConfig(), zone)
        val d = app.lockmein.core.NotificationStats.day(day, zone, now, uses, fajr::fajr, ignored())
        fun name(pkg: String) = inventory.label(pkg).ifBlank { pkg }
        return buildJsonObject {
            put("day", day.toString())
            put("notification_access", NotifyListener.enabled(context))
            put("posted", d.posted); put("opened", d.opened); put("unlocks", d.unlocks)
            put("unlocks_after_a_notification", d.unlocksAfterNotification)
            put("share_of_unlocks_after_a_notification", if (d.unlocks == 0) null else Math.round(100.0 * d.unlocksAfterNotification / d.unlocks).toInt())
            put("per_app_per_hour", buildJsonArray {
                d.hours.forEach { h ->
                    add(buildJsonObject { put("app", name(h.pkg)); put("hour", h.hour); put("posted", h.posted); put("opened", h.opened); put("led_to_unlock", h.ledToUnlock) })
                }
            })
            put("night_2130_to_fajr", buildJsonArray {
                d.night.forEach { n -> add(buildJsonObject { put("app", name(n.pkg)); put("posted", n.posted); put("screen_came_on_within_60s", n.screenCameOn) }) }
            })
        }
    }

    /**
     * Spec N5: everything the morning session reads, in one call, for [day] (default yesterday). Never more than 8 KB: lists
     * hold 20 items at most with a count of the rest, cut further if still too big. No notification text, no filter images, no
     * site names. Times in the phone's zone.
     */
    private fun morningBrief(day: LocalDate, now: java.time.Instant): JsonElement {
        var cap = 20
        while (true) {
            val out = morningBrief(day, now, cap)
            if (out.toString().length <= BRIEF_MAX_CHARS || cap == 0) return out
            cap = if (cap > 5) 5 else 0
        }
    }

    private fun morningBrief(day: LocalDate, now: java.time.Instant, cap: Int): JsonElement {
        val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        fun t(i: java.time.Instant?) = i?.let { hm.format(it.atZone(zone)) }
        fun name(pkg: String?) = pkg?.takeIf { it.isNotEmpty() }?.let { inventory.label(it).ifBlank { it } }
        fun <T> capped(o: kotlinx.serialization.json.JsonObjectBuilder, key: String, list: List<T>, item: (T) -> JsonElement) {
            o.put(key, buildJsonArray { list.take(cap).forEach { add(item(it)) } })
            if (list.size > cap) o.put("${key}_more", list.size - cap)
        }
        val config = manager.config()
        val log = PhoneUseLog(context)
        val next = day.plusDays(1)
        val uses = log.read(day) + log.read(next).filter { it.at.atZone(zone).toLocalDate() == next }
        val d = scoresFor(day, now)
        val ign = ignored()
        val dayStart = day.atStartOfDay(zone).toInstant()
        val dayEnd = next.atStartOfDay(zone).toInstant()
        val evs = events.read().map(Reports::legacy).filter { it.at >= dayStart && it.at < dayEnd }.sortedBy { it.at }
        val fajr = app.lockmein.core.AstronomicalFajr(config.fajrConfig(), zone)
        val notes = app.lockmein.core.NotificationStats.day(day, zone, now, uses, fajr::fajr, ign)
        val nightFrom = day.atTime(21, 0).atZone(zone).toInstant()
        val nightTo = next.atTime(4, 0).atZone(zone).toInstant()
        val night = app.lockmein.core.Night.of(PhoneUse.spans(uses, minOf(now, nightTo)), nightFrom, nightTo, ign)
        val today = PhoneUse.summarize(log.read(next), next, zone, now, ign)
        return buildJsonObject {
            put("day", day.toString())
            put("bed", buildJsonObject {
                put("in_bed", d.inBedBy22)
                put("screen_min_22_04", d.screenMinutes22To04)
                put("apps_22_04", buildJsonArray { d.apps22To04.take(5).forEach { a -> add(buildJsonObject { put("app", name(a.pkg)); put("min", Math.round(a.millis / 6_000.0) / 10.0) }) } })
                put("last_screen_off_before_04", t(night.lastScreenOff))
                // Spec of 2026-12-19: the bank night in one line, and the 22:00 to 04:00 minutes split into the bank's and the rest.
                app.lockmein.core.NightBank.summary(events.read(), day, zone)?.let { b ->
                    val bankApps = config.nightBank.apps.toSet()
                    val bankMin = Math.round(d.apps22To04.filter { it.pkg in bankApps }.sumOf { it.millis } / 60_000.0)
                    put("bank", "Saturday bank: ${b.usedMinutes} min used, from ${t(b.startedAt)}" +
                        (b.endedAt?.let { " to ${t(it)} (${b.endReason})" } ?: ", still running"))
                    put("screen_min_22_04_bank", bankMin)
                    put("screen_min_22_04_other", (d.screenMinutes22To04 - bankMin).coerceAtLeast(0))
                }
                put("first_unlock_after", t(night.firstUnlockAfter))
                capped(this, "night_wakes", night.wakes) { w ->
                    buildJsonObject { put("at", t(w.at)); put("min", Math.round(w.millis / 60_000.0)); put("apps", buildJsonArray { w.apps.take(5).forEach { add(JsonPrimitive(name(it))) } }) }
                }
            })
            put("today_so_far", buildJsonObject {
                put("first_unlock", t(today.firstUnlock)); put("screen_min", today.screenMillis / 60_000); put("unlocks", today.unlocks)
            })
            put("screen", buildJsonObject {
                put("minutes", d.screenMinutes); put("unlocks", d.unlocks); put("after_2130_min", d.screenMinutesNight)
                put("top3", buildJsonArray { d.topApps.take(3).forEach { a -> add(buildJsonObject { put("app", name(a.pkg)); put("min", a.millis / 60_000) }) } })
            })
            fun byApp(list: List<app.lockmein.core.Lead>) = buildJsonObject {
                list.groupingBy { name(it.app) ?: "not named" }.eachCount().entries.sortedByDescending { it.value }.take(cap.coerceAtLeast(3)).forEach { (k, v) -> put(k, v) }
            }
            put("tries", buildJsonObject {
                put("count", d.tries.size); put("by_app", byApp(d.tries))
                capped(this, "items", d.tries) { l ->
                    buildJsonObject {
                        put("at", t(l.at)); put("app", name(l.app) ?: "not named"); put("previous_app", name(l.previousApp))
                        put("started_by", name(l.startedBy) ?: if (l.sessionKnown) "no notification" else null)
                        l.over?.let { put("over", name(it)) }; l.page?.let { put("settings_page", it) }
                    }
                }
            })
            put("filter_blocks", buildJsonObject {
                put("count", d.blocks.size); put("by_app", byApp(d.blocks))
                put("by_hour", buildJsonObject { d.blocks.groupingBy { it.at.atZone(zone).hour }.eachCount().toSortedMap().forEach { (h, n) -> put("%02d".format(h), n) } })
            })
            put("filter_service", buildJsonObject {
                capped(this, "manual_off", Reports.filterOff(evs)) { f -> buildJsonObject { put("from", t(f.start)); put("to", t(f.end)); put("why", f.why) } }
                val starts = evs.filter { it.kind == EventKind.BANK_PAUSE_STARTED }
                val pauses = evs.filter { it.kind == EventKind.BANK_PAUSE_ENDED }.map { end ->
                    val app = end.detail.substringBefore(',')
                    val start = starts.lastOrNull { it.at <= end.at && it.detail.startsWith("$app:") }
                    Triple(app, start?.at, end)
                }
                capped(this, "bank_pauses", pauses) { (app, from, end) ->
                    buildJsonObject { put("app", app); put("from", t(from)); put("to", t(end.at)); put("how", end.detail.split(", ", limit = 3).getOrNull(2)) }
                }
            })
            capped(this, "released", evs.filter { it.kind == EventKind.APP_RELEASED }) { e ->
                buildJsonObject { put("at", t(e.at)); put("app", e.detail.substringBefore(' ')); put("how", e.detail.substringAfter(" with ", "").ifEmpty { "request" }) }
            }
            capped(this, "new_installs", evs.filter { it.kind == EventKind.APP_QUARANTINED }) { e ->
                buildJsonObject { put("at", t(e.at)); put("app", e.detail.substringAfterLast(": ")) }
            }
            put("rules", buildJsonObject {
                put("tightened", d.tightened); put("opened", evs.count { it.kind == EventKind.LOOSENED })
                put("requests_to_open_up", d.loosenAsked); put("requests_waiting", manager.requests().size)
                put("drift_14d", app.lockmein.core.Drift.of(events.read(), now, 14).net)
            })
            put("notifications", buildJsonObject {
                put("posted", notes.posted); put("led_to_unlock", notes.unlocksAfterNotification); put("night_2130_fajr", notes.night.sumOf { it.posted })
                put("top3", buildJsonArray {
                    notes.hours.groupBy { it.pkg }.mapValues { e -> e.value.sumOf { it.posted } }.entries.sortedByDescending { it.value }.take(3)
                        .forEach { (p, n) -> add(buildJsonObject { put("app", name(p)); put("n", n) }) }
                })
                put("notification_access", NotifyListener.enabled(context))
            })
            put("moods", buildJsonArray {
                d.moods.forEach { m -> add(buildJsonObject { put("slot", m.asked.removePrefix("prompt ")); put("at", t(m.at)); put("score", m.score); put("note", m.note?.take(200)) }) }
                PromptLog(context).read().filter { it.at.atZone(zone).toLocalDate() == day && it.score == null }.forEach { p ->
                    add(buildJsonObject { put("slot", p.slot); put("at", t(p.at)); put("result", p.result) })
                }
            })
            put("checks_not_ok", buildJsonArray {
                runCatching { Health(context).check(now) }.getOrDefault(emptyList()).filter { it.failing }.forEach { add(JsonPrimitive("${it.title}: ${it.detail}".take(160))) }
            })
            put("version", BuildConfig.VERSION_NAME)
        }
    }

    private fun phoneUseEvents(start: LocalDate, end: LocalDate): JsonElement {
        require(!end.isBefore(start) && Duration.between(start.atStartOfDay(), end.atStartOfDay()).toDays() <= 31) { "At most 31 days at a time." }
        val from = start.atStartOfDay(zone).toInstant()
        val to = end.plusDays(1).atStartOfDay(zone).toInstant()
        return buildJsonArray {
            PhoneUseLog(context).readAll().filter { it.at >= from && it.at < to }.forEach {
                add(buildJsonObject { put("at", it.at.atZone(zone).toLocalDateTime().toString()); put("event", it.kind.name.lowercase()); put("package", it.pkg) })
            }
        }
    }

    private fun apps(): JsonElement {
        val c = manager.config()
        val state = LockState(context)
        return buildJsonObject {
            put("approved_browser", c.allowedBrowser)
            put("apps", buildJsonArray {
                inventory.launchableApps().sortedBy { it.label.lowercase() }.forEach { a ->
                    add(buildJsonObject {
                        put("package", a.packageName); put("app", a.label)
                        put("lists", buildJsonArray {
                            if (a.packageName in c.nightClosed) add(JsonPrimitive("NIGHT_CLOSED"))
                            if (a.packageName in c.alwaysBlocked) add(JsonPrimitive("ALWAYS_BLOCKED"))
                            if (a.packageName in c.windowApps) add(JsonPrimitive("WINDOW_APPS"))
                            if (a.packageName in c.watchedApps) add(JsonPrimitive("WATCHED"))
                        })
                        put("held_back_new_app", a.packageName in state.quarantined)
                    })
                }
            })
        }
    }

    private fun requests(): JsonElement = buildJsonObject {
        put("waiting", buildJsonArray {
            manager.requests().forEach { r ->
                add(buildJsonObject {
                    put("id", r.id); put("kind", r.kind.name); put("target", r.target); put("app", r.target.takeIf { it.isNotEmpty() }?.let { inventory.label(it) })
                    put("asked_times", r.count); put("first_asked", r.requestedAt.atZone(zone).toString()); put("reason", r.reason)
                    r.settingsApplied(manager.config())?.let { asked ->
                        put("changes", buildJsonArray {
                            app.lockmein.core.SettingsDiff.changes(manager.config(), asked).forEach { c ->
                                add(buildJsonObject { put("field", c.field); put("now", c.before); put("asked", c.after) })
                            }
                        })
                    }
                })
            }
        })
        put("history", buildJsonArray {
            LockState(context).requestHistory.take(30).forEach { h ->
                add(buildJsonObject { put("kind", h.kind.name); put("target", h.target); put("resolution", h.resolution.name); put("asked_times", h.count); put("reason", h.reason) })
            }
        })
    }
}
