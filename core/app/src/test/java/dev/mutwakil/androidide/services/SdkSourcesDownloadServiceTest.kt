package dev.mutwakil.androidide.services

import android.app.Application
import android.app.Notification
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.sdk.SdkSourcePackage
import dev.mutwakil.androidide.sdk.SdkSources
import dev.mutwakil.androidide.utils.flashError
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SdkSourcesDownloadServiceTest {
	private val app get() = RuntimeEnvironment.getApplication()
	private val source = SdkSourcePackage("android-37.0", "source.zip", 1000, "ab")
	private val isStarted = CountDownLatch(1)
	private val isStopped = CountDownLatch(1)

	/** Downloads for ever, until it is told to stop. */
	@Before
	fun setUp() {
		mockkObject(SdkSources.Companion)
		every { SdkSources.ofDevice() } returns
			mockk {
				every { download(any(), any()) } answers {
					isStarted.countDown()
					try {
						while (true) {
							secondArg<(Long) -> Unit>()(500)
							Thread.sleep(5)
						}
					} finally {
						isStopped.countDown()
					}
				}
			}
	}

	@After
	fun tearDown() = unmockkAll()

	@Test
	fun `shows a notification whose action stops the download`() {
		SdkSourcesDownloadService.start(app, source)
		val intent = shadowOf(app).nextStartedService
		val controller = Robolectric.buildService(SdkSourcesDownloadService::class.java, intent).create().startCommand(0, 1)
		try {
			val service = shadowOf(controller.get())
			val notification = service.lastForegroundNotification

			assertThat(notification.extras.getString(Notification.EXTRA_TEXT)).startsWith("android-37.0")
			assertThat(service.isStoppedBySelf).isFalse()

			// Else the download could be cancelled before it began.
			assertThat(isStarted.await(5, TimeUnit.SECONDS)).isTrue()
			val cancel = shadowOf(notification.actions.single().actionIntent).savedIntent
			controller.withIntent(cancel).startCommand(0, 2)
			assertThat(service.isStoppedBySelf).isTrue()
		} finally {
			controller.destroy()
		}
		assertThat(isStopped.await(5, TimeUnit.SECONDS)).isTrue()
	}

	@Test
	fun `says so when another download is asked for meanwhile`() {
		mockkStatic("dev.mutwakil.androidide.utils.FlashbarUtilsKt")
		every { flashError(any<String>()) } just Runs
		SdkSourcesDownloadService.start(app, source)
		val controller =
			Robolectric.buildService(SdkSourcesDownloadService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
		try {
			verify(exactly = 0) { flashError(any<String>()) }

			SdkSourcesDownloadService.start(app, source.copy(platform = "android-36"))
			controller.withIntent(shadowOf(app).nextStartedService).startCommand(0, 2)

			verify(exactly = 1) { flashError(match<String> { "android-37.0" in it }) }
		} finally {
			controller.destroy()
		}
	}
}
