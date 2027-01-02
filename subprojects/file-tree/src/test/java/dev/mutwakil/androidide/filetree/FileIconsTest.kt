package dev.mutwakil.androidide.filetree

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FileIconsTest {
	@Test
	fun `whole names win over extensions, without regard to case`() {
		assertThat(FileIcons.of("AndroidManifest.xml")).isEqualTo(R.drawable.file_tree_file_manifest)
		assertThat(FileIcons.of("strings.XML")).isEqualTo(R.drawable.file_tree_file_xml)
		assertThat(FileIcons.of(".gitignore")).isEqualTo(R.drawable.file_tree_file_gitignore)
	}

	@Test
	fun `build scripts in kotlin differ from other scripts`() {
		assertThat(FileIcons.of("build.gradle.kts")).isEqualTo(R.drawable.file_tree_file_kotlin_gradle)
		assertThat(FileIcons.of("tool.main.kts")).isEqualTo(R.drawable.file_tree_file_kotlin_script)
		assertThat(FileIcons.of("build.gradle")).isEqualTo(R.drawable.file_tree_file_gradle)
	}

	@Test
	fun `names without a known extension have the icon of any file`() {
		assertThat(FileIcons.of("LICENSE")).isEqualTo(R.drawable.file_tree_file_any)
		assertThat(FileIcons.of("java")).isEqualTo(R.drawable.file_tree_file_any)
	}

	@Test
	fun `numbers in names are ordered by their value`() {
		assertThat(listOf("b", "a10", "A2", "a02", "a").sortedWith(NameOrder)).containsExactly("a", "A2", "a02", "a10", "b").inOrder()
	}
}
