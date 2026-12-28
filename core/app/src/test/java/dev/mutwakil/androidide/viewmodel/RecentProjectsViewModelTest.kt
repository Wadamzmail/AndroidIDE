package dev.mutwakil.androidide.viewmodel

import android.app.Application
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.roomData.recentproject.RecentProject
import dev.mutwakil.androidide.roomData.recentproject.RecentProjectRoomDatabase
import dev.mutwakil.androidide.utils.reconcileRecentProjectLocations
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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

			MainViewModel(dao).saveProjectToRecents(created(File(alias, "App"))).join()
			RecentProjectsViewModel(app).insertProjectFromFolder("App", project.path).join()

			val saved = dao.dumpAll()!!.single()
			assertThat(saved.location).isEqualTo(project.path)
			assertThat(saved.templateName).isEqualTo("Compose")
		}

	@Test
	fun `a project that was imported before it is saved gets its template`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "App").apply { mkdirs() }
			RecentProjectsViewModel(app).insertProjectFromFolder("App", project.path).join()

			MainViewModel(dao).saveProjectToRecents(created(File(alias, "App"))).join()
			assertThat(dao.dumpAll()!!.single().templateName).isEqualTo("Compose")

			// Opening it again does not tell the template.
			MainViewModel(dao).saveProjectToRecents(created(project).copy(templateName = "unknown", language = "java")).join()
			assertThat(dao.dumpAll()!!.single().language).isEqualTo("java")
			assertThat(dao.dumpAll()!!.single().templateName).isEqualTo("Compose")
		}

	@Test
	fun `renaming finds a project whose path was merged into another`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "App").apply { mkdirs() }
			dao.insert(created(project))
			check(project.renameTo(File(projects, "New")))

			RecentProjectsViewModel(app).updateProject("App", "New", File(alias, "App").path, File(alias, "New").path).join()

			val saved = dao.dumpAll()!!.single()
			assertThat(saved.location).isEqualTo(File(projects, "New").path)
			assertThat(saved.templateName).isEqualTo("Compose")
		}

	@Test
	fun `renaming finds a project whose row has another path to it`() =
		runBlocking<Unit> {
			dao.deleteAll()
			dao.insert(created(File(alias, "App")))
			val renamed = File(projects, "New").apply { mkdirs() }

			RecentProjectsViewModel(app).updateProject("App", "New", File(projects, "App").path, renamed.path).join()

			val saved = dao.dumpAll()!!.single()
			assertThat(saved.location).isEqualTo(renamed.path)
			assertThat(saved.templateName).isEqualTo("Compose")
		}

	@Test
	fun `renaming does not take the row of a project of the same name elsewhere`() =
		runBlocking<Unit> {
			dao.deleteAll()
			dao.insert(created(File(temp.newFolder("elsewhere").canonicalFile, "App")))
			val renamed = File(projects, "New").apply { mkdirs() }

			RecentProjectsViewModel(app).updateProject("App", "New", File(projects, "App").path, renamed.path).join()

			assertThat(dao.getProjectByLocation(renamed.path)!!.templateName).isNotEqualTo("Compose")
		}

	@Test
	fun `a rename that is saved only in part is undone everywhere`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val old = File(projects, "App")
			val renamed = File(projects, "New").apply { mkdirs() }
			dao.insert(created(old))
			val database = RecentProjectRoomDatabase.getDatabase(app, MainScope()).openHelper.writableDatabase
			database.execSQL(
				"CREATE TRIGGER fail BEFORE UPDATE OF last_modified ON recent_project_table BEGIN SELECT RAISE(ABORT, 'full'); END",
			)
			try {
				RecentProjectsViewModel(app).updateProject("App", "New", old.path, renamed.path).join()
			} finally {
				database.execSQL("DROP TRIGGER fail")
			}

			assertThat(old.exists()).isTrue()
			assertThat(dao.dumpAll()!!.single().location).isEqualTo(old.path)
		}

	@Test
	fun `a rename that cannot be saved is undone`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "New").apply { mkdirs() }
			val database = RecentProjectRoomDatabase.getDatabase(app, MainScope()).openHelper.writableDatabase
			database.execSQL("CREATE TRIGGER fail BEFORE INSERT ON recent_project_table BEGIN SELECT RAISE(ABORT, 'full'); END")
			try {
				RecentProjectsViewModel(app).updateProject("App", "New", File(projects, "App").path, project.path).join()
			} finally {
				database.execSQL("DROP TRIGGER fail")
			}

			assertThat(File(projects, "App").exists()).isTrue()
			assertThat(project.exists()).isFalse()
		}

	@Test
	fun `merged projects keep the newest known template`() {
		val project = File(projects, "App").apply { mkdirs() }
		val rows =
			listOf(
				created(project).copy(id = 1, lastModified = "300", templateName = "unknown"),
				created(File(alias, "App")).copy(id = 2, lastModified = "100", templateName = "Bootstrap"),
				created(project).copy(id = 3, lastModified = "200", templateName = "Compose"),
			)

		assertThat(reconcileRecentProjectLocations(rows).single().templateName).isEqualTo("Compose")
	}

	@Test
	fun `renaming a project that is no longer listed adds it`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "New").apply { mkdirs() }

			RecentProjectsViewModel(app).updateProject("App", "New", File(projects, "App").path, project.path).join()

			assertThat(dao.dumpAll()!!.map { it.location }).containsExactly(project.path)
		}

	@Test
	fun `deleting says so when a selected project was not found`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val listed = File(projects, "Listed").apply { mkdirs() }
			val missed = File(projects, "Missed").apply { mkdirs() }
			dao.insert(created(listed))
			val viewModel = RecentProjectsViewModel(app)

			viewModel.deleteSelectedProjects(listOf(listed.path, missed.path))
			waitUntil {
				shadowOf(Looper.getMainLooper()).idle()
				viewModel.deletionStatus.replayCache.isNotEmpty()
			}

			assertThat(viewModel.deletionStatus.replayCache).containsExactly(false)
			assertThat(listed.exists()).isFalse()
			assertThat(missed.exists()).isTrue()
		}

	@Test
	fun `deleting does not follow a link that took the place of the project`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val other = temp.newFolder("other").canonicalFile
			val link = Files.createSymbolicLink(File(projects, "App").toPath(), other.toPath()).toFile()
			dao.insert(created(link))
			val viewModel = RecentProjectsViewModel(app)
			viewModel.loadProjects().join()

			viewModel.deleteSelectedProjects(listOf(link.path))
			waitUntil {
				shadowOf(Looper.getMainLooper()).idle()
				viewModel.deletionStatus.replayCache.isNotEmpty()
			}
			assertThat(viewModel.deletionStatus.replayCache).containsExactly(false)

			val deletion = viewModel.deleteProjectByLocation(link.path)
			waitUntil {
				shadowOf(Looper.getMainLooper()).idle()
				deletion.isCompleted
			}
			assertThat(other.exists()).isTrue()
		}

	@Test
	fun `a project is saved as a whole`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "App").apply { mkdirs() }
			val database = RecentProjectRoomDatabase.getDatabase(app, MainScope()).openHelper.writableDatabase
			database.execSQL(
				"CREATE TRIGGER fail BEFORE UPDATE OF template_name ON recent_project_table BEGIN SELECT RAISE(ABORT, 'full'); END",
			)
			try {
				MainViewModel(dao).saveProjectToRecents(created(project)).join()
			} finally {
				database.execSQL("DROP TRIGGER fail")
			}

			assertThat(dao.getCount()).isEqualTo(0)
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
			assumeFalse("The file system ignores case", Files.isSameFile(upper.toPath(), lower.toPath()))
			dao.insert(created(upper))
			dao.insert(created(lower))

			RecentProjectsViewModel(app).loadProjects().join()

			assertThat(dao.dumpAll()!!.map { it.location }).containsExactly(upper.path, lower.path)
		}

	private fun delete(
		viewModel: RecentProjectsViewModel,
		path: String,
	) {
		for (deletion in listOf(viewModel.deleteSelectedProjects(listOf(path)), viewModel.deleteProjectByLocation(path))) {
			waitUntil {
				shadowOf(Looper.getMainLooper()).idle()
				deletion.isCompleted
			}
		}
	}

	@Test
	fun `deleting does not follow a parent that was replaced since the project was listed`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val project = File(projects, "group/App").apply { mkdirs() }
			val other = File(projects, "other/App").apply { mkdirs() }
			dao.insert(created(project))
			dao.insert(created(other))
			val viewModel = RecentProjectsViewModel(app)
			viewModel.loadProjects().join()
			check(project.parentFile!!.renameTo(File(projects, "moved")))
			Files.createSymbolicLink(project.parentFile!!.toPath(), other.parentFile!!.toPath())

			delete(viewModel, project.path)

			assertThat(other.exists()).isTrue()
			assertThat(dao.dumpAll()!!.map { it.location }).contains(other.path)
		}

	@Test
	fun `a link that took the place of a project is still known after reloading`() =
		runBlocking<Unit> {
			dao.deleteAll()
			val other = temp.newFolder("other").canonicalFile
			val project = File(projects, "App").apply { mkdirs() }
			dao.insert(created(project))
			val viewModel = RecentProjectsViewModel(app)
			viewModel.loadProjects().join()
			check(project.delete())
			Files.createSymbolicLink(project.toPath(), other.toPath())
			viewModel.loadProjects().join()
			shadowOf(Looper.getMainLooper()).idle()

			delete(viewModel, viewModel.projects.value!!.single().path)

			assertThat(other.exists()).isTrue()
		}
}
