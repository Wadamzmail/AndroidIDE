package dev.mutwakil.androidide.handlers

import dev.mutwakil.androidide.eventbus.events.editor.ReportCaughtExceptionEvent
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory

const val EXIT_CODE_CRASH = 1

class CrashEventSubscriber {
	private val log = LoggerFactory.getLogger(CrashEventSubscriber::class.java)

	/** The sender has handled the exception and told the user, so the IDE goes on. */
	@Suppress("unused")
	@Subscribe(threadMode = ThreadMode.BACKGROUND)
	fun onReportCaughtException(ev: ReportCaughtExceptionEvent) {
		log.error("{} {}", ev.message, ev.extras, ev.throwable)
	}
}
