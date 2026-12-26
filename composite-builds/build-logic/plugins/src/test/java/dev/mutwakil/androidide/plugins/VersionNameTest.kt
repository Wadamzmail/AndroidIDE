package dev.mutwakil.androidide.plugins

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.build.config.withCommitTime
import org.junit.Test

class VersionNameTest {
	private val internal = "v2.13.0-beta.internal.1+branch.dev.commit.7f66bde.timestamp."

	@Test
	fun `builds of one commit at different times have one version`() {
		val first = withCommitTime(internal + "20261226145917", 1_000_000_000)
		val second = withCommitTime(internal + "20261226150231", 1_000_000_000)

		assertThat(first).isEqualTo(second)
		assertThat(first).isEqualTo(internal + "20010909014640")
	}

	@Test
	fun `a release version is left alone`() {
		assertThat(withCommitTime("v2.13.0-beta", 1_000_000_000)).isEqualTo("v2.13.0-beta")
	}
}
