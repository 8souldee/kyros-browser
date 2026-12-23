package com.kyros.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class TabSnapshot(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New Tab",
    var url: String = HOME_URL,
    var scrollY: Int = 0,
    var isPrivate: Boolean = false,
    var blockedCount: Int = 0,
    var lastActiveMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val HOME_URL = "kyros://newtab"
    }

    val isHome: Boolean get() = url == HOME_URL || url.isBlank()
}

class TabManager(context: Context) {
    private val prefs = context.getSharedPreferences("kyros_tabs", Context.MODE_PRIVATE)
    val tabs: MutableList<TabSnapshot> = mutableListOf()
    var activeIndex: Int = 0
        private set

    val activeTab: TabSnapshot
        get() {
            if (tabs.isEmpty()) {
                tabs.add(TabSnapshot())
                activeIndex = 0
            }
            if (activeIndex !in tabs.indices) {
                activeIndex = 0
            }
            return tabs[activeIndex]
        }

    init {
        load()
    }

    fun newTab(url: String = TabSnapshot.HOME_URL, isPrivate: Boolean = false): TabSnapshot {
        if (tabs.size >= MAX_TABS) {
            tabs.removeAt(0)
        }
        val tab = TabSnapshot(
            title = if (url == TabSnapshot.HOME_URL) "New Tab" else url,
            url = url,
            isPrivate = isPrivate,
            lastActiveMs = System.currentTimeMillis()
        )
        tabs.add(tab)
        activeIndex = tabs.lastIndex
        save()
        return tab
    }

    fun switchTo(index: Int): TabSnapshot {
        if (index in tabs.indices) {
            activeIndex = index
            tabs[index].lastActiveMs = System.currentTimeMillis()
            save()
        }
        return activeTab
    }

    fun closeTab(index: Int): TabSnapshot {
        if (index in tabs.indices) {
            tabs.removeAt(index)
            if (tabs.isEmpty()) {
                tabs.add(TabSnapshot())
                activeIndex = 0
            } else if (activeIndex >= tabs.size) {
                activeIndex = tabs.lastIndex
            } else if (index < activeIndex) {
                activeIndex--
            }
            save()
        }
        return activeTab
    }

    fun updateActive(url: String? = null, title: String? = null, scrollY: Int? = null, blockedCount: Int? = null) {
        val t = activeTab
        if (url != null) t.url = url
        if (title != null && title.isNotBlank()) t.title = title
        if (scrollY != null) t.scrollY = scrollY
        if (blockedCount != null) t.blockedCount = blockedCount
        t.lastActiveMs = System.currentTimeMillis()
        save()
    }

    fun save() {
        val arr = JSONArray()
        tabs.filter { !it.isPrivate }.forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("title", t.title)
                    .put("url", t.url)
                    .put("scrollY", t.scrollY)
            )
        }
        prefs.edit()
            .putString("tabs_json", arr.toString())
            .putInt("active_idx", activeIndex)
            .apply()
    }

    private fun load() {
        tabs.clear()
        val raw = prefs.getString("tabs_json", null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    tabs.add(
                        TabSnapshot(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            title = obj.optString("title", "New Tab"),
                            url = obj.optString("url", TabSnapshot.HOME_URL),
                            scrollY = obj.optInt("scrollY", 0)
                        )
                    )
                }
            } catch (_: Exception) {
                tabs.clear()
            }
        }
        if (tabs.isEmpty()) {
            tabs.add(TabSnapshot())
            activeIndex = 0
        } else {
            activeIndex = prefs.getInt("active_idx", 0).coerceIn(0, tabs.lastIndex)
        }
    }

    companion object {
        const val MAX_TABS = 12
    }
}
