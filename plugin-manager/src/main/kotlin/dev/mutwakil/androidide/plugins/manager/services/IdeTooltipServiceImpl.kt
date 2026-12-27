package dev.mutwakil.androidide.plugins.manager.services

import android.view.View
import dev.mutwakil.androidide.plugins.services.IdeTooltipService
import org.slf4j.LoggerFactory

/**
 * AndroidIDE has no in-IDE tooltip database, so the service only logs. It stays registered so
 * that plugins which request it keep working.
 */
class IdeTooltipServiceImpl(
	private val pluginId: String,
) : IdeTooltipService {
	override fun showTooltip(
		anchorView: View,
		category: String,
		tag: String,
	) {
		log.debug("Tooltips are not available; ignoring {}.{} from {}", category, tag, pluginId)
	}

	override fun showTooltip(
		anchorView: View,
		tag: String,
	) {
		log.debug("Tooltips are not available; ignoring {} from {}", tag, pluginId)
	}

	private companion object {
		val log = LoggerFactory.getLogger(IdeTooltipServiceImpl::class.java)
	}
}
