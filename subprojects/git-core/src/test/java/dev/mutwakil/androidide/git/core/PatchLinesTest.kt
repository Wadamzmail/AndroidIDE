package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.PatchLines.Kind.ADDED
import dev.mutwakil.androidide.git.core.PatchLines.Kind.DELETED
import dev.mutwakil.androidide.git.core.PatchLines.Kind.FILE
import dev.mutwakil.androidide.git.core.PatchLines.Kind.HUNK
import dev.mutwakil.androidide.git.core.PatchLines.Kind.OTHER
import org.junit.Test

class PatchLinesTest {
	@Test
	fun `each line has its kind`() {
		val patch = "diff --git a/a b/a\nindex 1..2 100644\n--- a/a\n+++ b/a\n@@ -1,3 +1,3 @@ fun a()\n a\n-b\n+c\n\n\\ No newline at end of file"
		assertThat(PatchLines.kindsOf(patch.lines()))
			.containsExactly(FILE, FILE, FILE, FILE, HUNK, OTHER, DELETED, ADDED, OTHER, OTHER)
			.inOrder()
	}

	@Test
	fun `a changed line that looks like the name of a file is a changed line`() {
		val patch = "@@ -1 +1 @@\n--- a comment of SQL\n+++ i\n--- a/b\n+++ b/b"
		assertThat(PatchLines.kindsOf(patch.lines())).containsExactly(HUNK, DELETED, ADDED, FILE, FILE).inOrder()
	}

	@Test
	fun `what is not in a hunk is no change`() {
		val patch = "- a list in the message\n+ more\n@@ -1,9 +1,9 @@\n-a\ndiff --git a/b b/b\n-c"
		assertThat(PatchLines.kindsOf(patch.lines())).containsExactly(OTHER, OTHER, HUNK, DELETED, FILE, OTHER).inOrder()
	}
}
