package dev.mutwakil.androidide.activities.editor

import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.FrameLayout
import androidx.core.content.res.ResourcesCompat
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.plugins.manager.ui.PluginDrawableResolver
import dev.mutwakil.androidide.plugins.manager.ui.PluginEditorTabManager
import org.slf4j.LoggerFactory

/**
 * The editor tabs contributed by plugins.
 *
 * They always sit **after** the file tabs, both in the tab strip and in the editor container, so a
 * file tab's position stays equal to its file index and the file code needs no translation. A plugin
 * tab's position is therefore `openedFileCount + its index here`.
 */
internal class PluginEditorTabs(
	private val activity: EditorHandlerActivity,
) {
	private class Entry(
		val tabId: String,
		val container: View,
	)

	private val entries = mutableListOf<Entry>()

	val isEmpty: Boolean
		get() = entries.isEmpty()

	val openTabIds: List<String>
		get() = entries.map { it.tabId }

	private val fileCount: Int
		get() = activity.editorViewModel.getOpenedFileCount()

	/** The plugin tab at tab [position], or `null` when that position is a file tab. */
	fun idAt(position: Int): String? = entries.getOrNull(position - fileCount)?.tabId

	fun positionOf(tabId: String): Int {
		val index = entries.indexOfFirst { it.tabId == tabId }
		return if (index < 0) -1 else fileCount + index
	}

	/** Focuses the tab [tabId], opening it first if needed. */
	fun select(tabId: String): Boolean {
		val existing = positionOf(tabId)
		if (existing >= 0) {
			val tab = activity.content.tabs.getTabAt(existing) ?: return false
			if (!tab.isSelected) tab.select()
			return true
		}
		return open(tabId)
	}

	private fun open(tabId: String): Boolean {
		val pluginManager = IDEApplication.getPluginManager() ?: return false
		return try {
			val tabManager = PluginEditorTabManager.getInstance()
			tabManager.loadPluginTabs(pluginManager)
			val pluginTab = tabManager.getAllPluginTabs().find { it.id == tabId } ?: return false
			val fragment = tabManager.getOrCreateTabFragment(tabId) ?: return false

			val content = activity.content
			val tab = content.tabs.newTab()
			tab.text = pluginTab.title
			pluginTab.icon?.let { iconRes ->
				tab.icon =
					PluginDrawableResolver.resolve(iconRes, tabManager.getPluginIdForTab(tabId), activity)
						?: ResourcesCompat.getDrawable(activity.resources, android.R.drawable.ic_menu_info_details, activity.theme)
			}

			val container =
				FrameLayout(activity).apply {
					id = View.generateViewId()
					layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
				}
			content.editorContainer.addView(container)
			activity.supportFragmentManager
				.beginTransaction()
				.add(container.id, fragment, FRAGMENT_TAG_PREFIX + tabId)
				.commitNowAllowingStateLoss()

			entries.add(Entry(tabId, container))
			content.tabs.addTab(tab)
			activity.updateEditorVisibility()
			if (!tab.isSelected) tab.select()
			// The first tab of the strip is selected by addTab itself, without a selection callback.
			activity.onPluginTabSelected(tab.position)
			true
		} catch (e: Exception) {
			log.error("Failed to open plugin tab {}", tabId, e)
			false
		}
	}

	/** Closes the plugin tab at tab [position]; `false` if that is not a plugin tab. */
	fun close(position: Int): Boolean {
		val tabId = idAt(position) ?: return false
		val entry = entries[position - fileCount]
		removeFragment(tabId)
		entries.remove(entry)
		activity.content.apply {
			editorContainer.removeView(entry.container)
			tabs.removeTabAt(position)
		}
		activity.updateEditorVisibility()
		return true
	}

	/** Releases every plugin tab. The caller removes the tabs and views. */
	fun releaseAll() {
		openTabIds.forEach(::removeFragment)
		entries.clear()
	}

	private fun removeFragment(tabId: String) {
		runCatching {
			val manager = activity.supportFragmentManager
			manager.findFragmentByTag(FRAGMENT_TAG_PREFIX + tabId)?.let {
				manager.beginTransaction().remove(it).commitNowAllowingStateLoss()
			}
			PluginEditorTabManager.getInstance().closeTab(tabId)
		}.onFailure { log.error("Failed to clean up plugin tab {}", tabId, it) }
	}

	/**
	 * Drops fragments the fragment manager restored from saved state: their containers are created at
	 * runtime and no longer exist. [restore] opens the tabs again.
	 */
	fun removeStaleFragments() {
		val manager = activity.supportFragmentManager
		val stale = manager.fragments.filter { it.tag?.startsWith(FRAGMENT_TAG_PREFIX) == true }
		if (stale.isEmpty()) return
		val transaction = manager.beginTransaction()
		stale.forEach(transaction::remove)
		transaction.commitNowAllowingStateLoss()
	}

	fun save() {
		val json = openTabIds.takeIf { it.isNotEmpty() }?.let { Gson().toJson(it) }
		prefs().putString(KEY_OPEN_PLUGIN_TABS, json)
	}

	fun restore() {
		val json = prefs().getString(KEY_OPEN_PLUGIN_TABS, null) ?: return
		val tabIds =
			try {
				Gson().fromJson(json, Array<String>::class.java).orEmpty()
			} catch (e: JsonSyntaxException) {
				log.error("Failed to restore plugin tabs", e)
				return
			}
		tabIds.forEach { if (positionOf(it) < 0) select(it) }
	}

	private fun prefs() = (activity.application as BaseApplication).prefManager

	private companion object {
		private val log = LoggerFactory.getLogger(PluginEditorTabs::class.java)
		private const val KEY_OPEN_PLUGIN_TABS = "open_plugin_tabs_v1"
		private const val FRAGMENT_TAG_PREFIX = "plugin_tab_"
	}
}
