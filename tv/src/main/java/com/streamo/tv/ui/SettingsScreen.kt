package com.streamo.tv.ui

import android.view.KeyEvent
import android.view.View
import android.widget.ScrollView
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.Settings
import com.streamo.app.data.SponsorBlock
import com.streamo.tv.BuildConfig

class SettingsScreen(host: Host) : Screen(host) {
    private val list = context.column()
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(list) }
    private val refreshers = mutableListOf<() -> Unit>()

    init {
        root.addView(heading("Settings"), context.box(MATCH, WRAP, left = 8, bottom = 16))
        root.addView(scroll, context.box(MATCH, 0, weight = 1f))

        section("Playback")
        choice("Video quality", "Higher needs faster internet", QUALITIES, { it.maxHeight }) { s, v -> s.copy(maxHeight = v) }
        toggle("Resume where you left off", null, { it.resumePlayback }) { s, on -> s.copy(resumePlayback = on) }
        choice("Caption size", null, listOf("small" to "Small", "normal" to "Normal", "large" to "Large"), { it.captionSize }) { s, v -> s.copy(captionSize = v) }

        section("SponsorBlock")
        toggle("Use SponsorBlock", "Parts of videos marked by the community, like sponsors and reminders, can be skipped", { it.sponsorBlock }) { s, on -> s.copy(sponsorBlock = on) }
        SponsorBlock.CATEGORIES.forEach { category ->
            val options = if (category == "poi_highlight") listOf("ask" to "Show button", "off" to "Off") else listOf("skip" to "Skip", "ask" to "Ask", "off" to "Off")
            choice(SponsorBlock.NAMES[category] ?: category, null, options, { SponsorBlock.action(it.sponsorActions, category) }) { s, v ->
                s.copy(sponsorActions = s.sponsorActions + (category to v))
            }
        }

        section("Recommendations")
        choice("New channels and topics", null, listOf(0 to "None", 1 to "Some", 2 to "Lots"), { it.discovery }) { s, v -> s.copy(discovery = v) }
        action("Reset recommendations", "Forgets hidden videos and channels. History and likes stay") {
            confirm("Reset recommendations?", "Reset") { LibraryStore.resetRecommendations(); host.notice("Recommendations reset") }
        }

        section("History and privacy")
        toggle("Pause watch history", "Videos you watch aren't saved or used for recommendations", { it.historyPaused }) { s, on -> s.copy(historyPaused = on) }
        toggle("Pause search history", null, { it.searchHistoryPaused }) { s, on -> s.copy(searchHistoryPaused = on) }
        action("Clear watch history", "Also forgets where you left off") {
            confirm("Clear watch history?", "Clear") { LibraryStore.clearHistory(); host.notice("Watch history cleared") }
        }
        action("Clear search history", null) {
            confirm("Clear search history?", "Clear") { LibraryStore.clearSearches(); host.notice("Search history cleared") }
        }

        list.addView(
            context.label("Streamo for TV ${BuildConfig.VERSION_NAME}\nNo ads, no account, nothing tracked. Everything is saved on this TV", Look.SMALL, Look.SOFT, lines = 3)
                .apply { setLineSpacing(0f, 1.3f) },
            context.box(MATCH, WRAP, left = 16, top = 24, bottom = 32),
        )

        // The first section's name is above the first line, so show it again when coming back up.
        lines().firstOrNull()?.setOnFocusChangeListener { _, on -> if (on) scroll.post { scroll.smoothScrollTo(0, 0) } }

        zones += Zone(scroll, { (lines().firstOrNull { it === last } ?: lines().firstOrNull())?.requestFocus() == true }) { key ->
            last = list.focusedChild
            when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> list.focusedChild === lines().firstOrNull()
                KeyEvent.KEYCODE_DPAD_DOWN -> list.focusedChild === lines().lastOrNull()
                else -> true
            }
        }
    }

    private var last: View? = null
    private fun lines() = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.isFocusable }

    override fun shown() = refreshers.forEach { it() }

    private fun section(name: String) {
        list.addView(context.label(name, Look.SMALL, Look.SOFT, medium = true), context.box(MATCH, WRAP, left = 16, top = if (list.childCount == 0) 0 else 24, bottom = 8))
    }

    private fun add(line: LineButton) = list.addView(line, context.box(MATCH, WRAP, bottom = 4))

    private fun action(title: String, detail: String?, run: () -> Unit) = add(LineButton(context, title, detail, idle = Look.PANEL, action = run))

    private fun toggle(title: String, detail: String?, get: (Settings) -> Boolean, set: (Settings, Boolean) -> Settings) {
        lateinit var line: LineButton
        val show = { line.value = if (get(LibraryStore.settings.value)) "On" else "Off" }
        line = LineButton(context, title, detail, idle = Look.PANEL) {
            LibraryStore.updateSettings { set(it, !get(it)) }
            show()
        }
        show()
        refreshers += show
        add(line)
    }

    private fun <T> choice(title: String, detail: String?, options: List<Pair<T, String>>, get: (Settings) -> T, set: (Settings, T) -> Settings) {
        lateinit var line: LineButton
        val show = { line.value = options.firstOrNull { it.first == get(LibraryStore.settings.value) }?.second.orEmpty() }
        line = LineButton(context, title, detail, idle = Look.PANEL) {
            val now = get(LibraryStore.settings.value)
            host.showMenu(title, options.map { (value, label) ->
                MenuItem(label, checked = value == now) { LibraryStore.updateSettings { set(it, value) }; show() }
            })
        }
        show()
        refreshers += show
        add(line)
    }

    private fun confirm(question: String, yes: String, run: () -> Unit) =
        host.showMenu(question, listOf(MenuItem("Cancel") {}, MenuItem(yes, action = run)))

    private companion object {
        val QUALITIES = listOf(1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p")
    }
}
