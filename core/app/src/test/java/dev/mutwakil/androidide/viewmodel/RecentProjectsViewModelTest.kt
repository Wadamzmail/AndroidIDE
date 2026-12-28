package dev.mutwakil.androidide.viewmodel

import android.app.Application
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.roomData.recentproject.RecentProject
import dev.mutwakil.androidide.roomData.recentproject.RecentProjectRoomDatabase
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RecentProjectsViewModelTest {
	@get:Rule
	val temp = TemporaryFolder()

	private val app get() = RuntimeEnvironment.getApplication()
	private val dao by lazy { RecentProjectRoomDatabase.getDatabase(app, MainScope()).recentProjectDao() }
	private val projects by lazy { temp.newFolder("projects").canonicalFile }

	/** Another path to [projects], as `/sdcard` is to the shared storage. */
	private val alias by lazy { Files.createSymbolicLink(File(temp.root, "alias").toPath(), projects.toPath()).toFile() }

	private fun created(location: File) =
		RecentProject(name = location.name, createdAt = "5", location = location.path, lastModified = "5", templateName = "Compose", language = "kotlin")

	private fun waitUntil(condition: suspend () -> Boolean) =
		runBlocking<Unit> {
			val end = System.nanoTime() + 20_000_000_000
			while (!condition()) {
				check(System.nanoTime() < end) { "Timed out" }
				Thread.sleep(10)
			}
		}

	@Test
	fun `a new project is listed once, whatever path it was created with`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "App").apply { mkdirs() }

			MainViewModel(dao).saveProjectToRecents(created(File(alias, "App")))
			waitUntil { dao.getCount() > 0 }
			RecentProjectsViewModel(app).insertProjectFromFolder("App", project.path).join()

			val saved = dao.dumpAll()!!.single()
			assertThat(saved.location).isEqualTo(project.path)
			assertThat(saved.templateName).isEqualTo("Compose")
		}

	@Test
	fun `projects that are already listed twice are merged each time the list is loaded`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "App").apply { mkdirs() }
			val viewModel = RecentProjectsViewModel(app)

			repeat(2) {
				dao.insert(created(File(alias, "App")))
				dao.insert(created(project).copy(templateName = "unknown"))
				viewModel.loadProjects().join()

				val saved = dao.dumpAll()!!.single()
				assertThat(saved.location).isEqualTo(project.path)
				assertThat(saved.templateName).isEqualTo("Compose")
			}
		}

	@Test
	fun `directories whose names differ in case are different projects unless they are the same directory`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val upper = File(projects, "App").apply { mkdirs() }
			val lower = File(projects, "app").apply { mkdirs() }
			dao.insert(created(upper))
			dao.insert(created(lower))

			RecentProjectsViewModel(app).loadProjects().join()

			assertThat(dao.dumpAll()!!.map { it.location }).containsExactly(upper.path, lower.path)
		}
}
