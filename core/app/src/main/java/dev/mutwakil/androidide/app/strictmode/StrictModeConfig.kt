package dev.mutwakil.androidide.app.strictmode

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Configuration for strict mode.
 *
 * @property enabled Whether strict mode should be enabled or not.
 * @property isReprieveEnabled Whether to enable reprieve or not.
 * @property executorService The executor service on which the violation listener is invoked.
 * @author Akash Yadav
 */
data class StrictModeConfig(
	val enabled: Boolean,
	val isReprieveEnabled: Boolean = false,
	val executorService: ExecutorService = Executors.newSingleThreadExecutor(),
) {
	companion object {
		/**
		 * The default strict mode configuration.
		 */
		val DEFAULT = StrictModeConfig(enabled = true)
	}
}
