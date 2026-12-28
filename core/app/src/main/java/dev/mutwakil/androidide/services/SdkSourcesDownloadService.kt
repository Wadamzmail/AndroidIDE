package dev.mutwakil.androidide.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.text.format.Formatter
import androidx.core.content.ContextCompat
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.sdk.SdkSourcePackage
import dev.mutwakil.androidide.sdk.SdkSources
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException

/** Downloads the sources of an Android platform while the user goes on, with a notification to follow and stop it. */
class SdkSourcesDownloadService : Service() {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val notifications by lazy { getSystemService(NOTIFICATION_SERVICE) as NotificationManager }

	/** Null while nothing is downloaded. */
	private var current: SdkSourcePackage? = null

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(
		intent: Intent?,
		flags: Int,
		startId: Int,
	): Int {
		if (intent?.action == ACTION_CANCEL) {
			stopSelf()
			return START_NOT_STICKY
		}
		// Android wants the notification for each start in the foreground, also for one that does nothing else.
		val requested = intent?.let(::packageOf)
		val shown = current ?: requested
		if (shown == null) {
			stopSelf()
			return START_NOT_STICKY
		}
		startForeground(NOTIFICATION_ID, notificationOf(shown, 0))
		if (current == null) {
			current = shown
			scope.launch { download(shown) }
		} else if (requested != null) {
			flashError(getString(R.string.msg_sdk_sources_busy, shown.platform))
		}
		return START_NOT_STICKY
	}

	override fun onDestroy() {
		scope.cancel()
		super.onDestroy()
	}

	private suspend fun download(source: SdkSourcePackage) {
		var shownPercent = 0
		val isDone =
			try {
				SdkSources.ofDevice().download(source) { done ->
					scope.ensureActive()
					val percent = (done * 100 / source.size).toInt()
					if (percent != shownPercent) {
						shownPercent = percent
						notifications.notify(NOTIFICATION_ID, notificationOf(source, percent))
					}
				}
				true
			} catch (e: IOException) {
				log.error("Cannot download the sources of {}", source.platform, e)
				false
			}
		withContext(Dispatchers.Main) {
			val message = getString(if (isDone) R.string.msg_sdk_sources_downloaded else R.string.msg_sdk_sources_failed, source.platform)
			if (isDone) flashSuccess(message) else flashError(message)
			// The user can be in another app by now.
			notifications.notify(RESULT_ID, resultOf(message))
			stopSelf()
		}
	}

	private fun resultOf(message: String): Notification =
		Notification
			.Builder(this, CHANNEL_ID)
			.setSmallIcon(android.R.drawable.stat_sys_download_done)
			.setContentTitle(getString(R.string.title_download_sdk_sources))
			.setContentText(message)
			.setStyle(Notification.BigTextStyle().bigText(message))
			.setAutoCancel(true)
			.build()

	private fun notificationOf(
		source: SdkSourcePackage,
		percent: Int,
	): Notification {
		notifications.createNotificationChannel(
			NotificationChannel(CHANNEL_ID, getString(R.string.title_download_sdk_sources), NotificationManager.IMPORTANCE_LOW),
		)
		val cancel =
			PendingIntent.getService(
				this,
				0,
				Intent(this, SdkSourcesDownloadService::class.java).setAction(ACTION_CANCEL),
				PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
			)
		return Notification
			.Builder(this, CHANNEL_ID)
			.setSmallIcon(android.R.drawable.stat_sys_download)
			.setContentTitle(getString(R.string.title_download_sdk_sources))
			.setContentText("${source.platform} (${Formatter.formatShortFileSize(this, source.size)})")
			.setProgress(100, percent, false)
			.setOngoing(true)
			.setOnlyAlertOnce(true)
			.addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
			.build()
	}

	companion object {
		private val log = LoggerFactory.getLogger(SdkSourcesDownloadService::class.java)
		private const val CHANNEL_ID = "sdk_sources"
		private const val ACTION_CANCEL = "dev.mutwakil.androidide.action.CANCEL_SDK_SOURCES"
		private const val EXTRA_PLATFORM = "platform"
		private const val EXTRA_FILE = "file"
		private const val EXTRA_SIZE = "size"
		private const val EXTRA_SHA1 = "sha1"
		private val NOTIFICATION_ID = R.string.title_download_sdk_sources
		private val RESULT_ID = R.string.msg_sdk_sources_downloaded

		fun start(
			context: Context,
			source: SdkSourcePackage,
		) {
			val intent =
				Intent(context, SdkSourcesDownloadService::class.java)
					.putExtra(EXTRA_PLATFORM, source.platform)
					.putExtra(EXTRA_FILE, source.fileName)
					.putExtra(EXTRA_SIZE, source.size)
					.putExtra(EXTRA_SHA1, source.sha1)
			ContextCompat.startForegroundService(context, intent)
		}

		private fun packageOf(intent: Intent): SdkSourcePackage? =
			SdkSourcePackage(
				intent.getStringExtra(EXTRA_PLATFORM) ?: return null,
				intent.getStringExtra(EXTRA_FILE) ?: return null,
				intent.getLongExtra(EXTRA_SIZE, 0).takeIf { it > 0 } ?: return null,
				intent.getStringExtra(EXTRA_SHA1) ?: return null,
			)
	}
}
