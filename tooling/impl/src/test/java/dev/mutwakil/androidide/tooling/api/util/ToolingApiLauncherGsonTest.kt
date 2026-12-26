package dev.mutwakil.androidide.tooling.api.util

import com.google.common.truth.Truth.assertThat
import com.google.gson.GsonBuilder
import dev.mutwakil.androidide.tooling.events.ProgressEvent
import dev.mutwakil.androidide.tooling.events.internal.DefaultOperationDescriptor
import dev.mutwakil.androidide.tooling.events.transform.TransformCountEvent
import org.junit.Test

class ToolingApiLauncherGsonTest {
	private val gson = GsonBuilder().also { ToolingApiLauncher.configureGson(it) }.create()

	@Test
	fun `a transform count survives the round trip as itself`() {
		val sent: ProgressEvent =
			TransformCountEvent(412, "Library transforms", 1_000L, DefaultOperationDescriptor("transforms", "Library transforms"))

		val received = gson.fromJson(gson.toJson(sent, ProgressEvent::class.java), ProgressEvent::class.java)

		assertThat(received).isInstanceOf(TransformCountEvent::class.java)
		assertThat((received as TransformCountEvent).count).isEqualTo(412)
		assertThat(received.descriptor).isEqualTo(sent.descriptor)
	}
}
