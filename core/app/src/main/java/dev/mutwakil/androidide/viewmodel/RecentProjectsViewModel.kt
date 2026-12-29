package dev.mutwakil.androidide.viewmodel

import android.app.Application
import android.database.SQLException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import dev.mutwakil.androidide.adapters.RecentProjectsAdapter
import dev.mutwakil.androidide.models.ProjectFile
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.roomData.recentproject.RecentProject
import dev.mutwakil.androidide.roomData.recentproject.RecentProjectDao
import dev.mutwakil.androidide.roomData.recentproject.RecentProjectRoomDatabase
import dev.mutwakil.androidide.templates.Language
import dev.mutwakil.androidide.utils.FileUtils
import dev.mutwakil.androidide.utils.canonicalProjectLocation
import dev.mutwakil.androidide.utils.getCreatedTime
import dev.mutwakil.androidide.utils.getLastModifiedTime
import dev.mutwakil.androidide.utils.isDeletedProjectDirectory
import dev.mutwakil.androidide.utils.isReplacedByLink
import dev.mutwakil.androidide.utils.isSameDirectory
import dev.mutwakil.androidide.utils.readProjectLanguage
import dev.mutwakil.androidide.utils.reconcileRecentProjectLocations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class SortCriteria {
	NAME,
	DATE_CREATED,
	DATE_MODIFIED,
}

data class FilterState(
	val query: String = "",
	val sort: SortCriteria? = null,
	val ascending: Boolean = true,
) {
	val hasAny: Boolean get() = sort != null || query.isNotEmpty()
}

class RecentProjectsViewModel(
	application: Application,
) : AndroidViewModel(application) {
	companion object {
		private val logger = LoggerFactory.getLogger(RecentProjectsViewModel::class.java)
	}

	private val _projects = MutableLiveData<List<ProjectFile>>()
	private val loading = Mutex()
	private val filtering = Mutex()
	private var allProjects: List<ProjectFile> = emptyList()

	// Where each path led when it was listed. It may lead elsewhere by the time the user acts on it.
	private val listedDirectories = ConcurrentHashMap<String, String>()
	val projects: LiveData<List<ProjectFile>> = _projects
	private val _filterEvents = MutableSharedFlow<Unit>()
	val filterEvents = _filterEvents
	var didBootstrap = false
	private var currentQuery: String = ""
	private var currentSort: SortCriteria? = null
	private var isAscending: Boolean = true

	private val _filterState = MutableStateFlow(FilterState())
	val filterState: StateFlow<FilterState> = _filterState.asStateFlow()

	val currentSortCriteria: SortCriteria? get() = currentSort
	val currentSortAscending: Boolean get() = isAscending
	val hasActiveFilters: Boolean
		get() = _filterState.value.hasAny

	private val _deletionStatus = MutableSharedFlow<Boolean>(replay = 1)
	val deletionStatus = _deletionStatus.asSharedFlow()

	private val _renameStatus = MutableSharedFlow<Boolean>()
	val renameStatus = _renameStatus.asSharedFlow()

	// Get the database and DAO instance
	private val recentProjectDatabase: RecentProjectRoomDatabase =
		RecentProjectRoomDatabase.getDatabase(application, viewModelScope)
	private val recentProjectDao: RecentProjectDao = recentProjectDatabase.recentProjectDao()

	fun loadProjects(): Job =
		viewModelScope.launch(Dispatchers.IO) {
			// One at a time, so that a list read earlier never replaces a newer one.
			loading.withLock { readAndPublish() }
		}

	private suspend fun readAndPublish() {
		val projectsFromDb =
			try {
				loadProjectsFromDatabase()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				logger.error("Failed to load recent projects", e)
				try {
					recentProjectDao.dumpAll() ?: emptyList()
				} catch (fallbackError: CancellationException) {
					throw fallbackError
				} catch (fallbackError: Exception) {
					logger.error("Failed to load recent projects after reconciliation error", fallbackError)
					emptyList()
				}
			}
		val listed =
			withoutDeletedProjects(projectsFromDb).map { ProjectFile(it.location, it.createdAt, it.lastModified) }
		listed.forEach { listedDirectories[it.path] = File(it.path).canonicalProjectLocation() }
		allProjects = listed
		applyFilters()
	}

	private suspend fun withoutDeletedProjects(projects: List<RecentProject>): List<RecentProject> {
		val (deleted, present) = projects.partition { File(it.location).isDeletedProjectDirectory() }
		if (deleted.isNotEmpty()) {
			try {
				recentProjectDao.deleteByIds(deleted.map { it.id })
			} catch (e: SQLException) {
				logger.error("Failed to remove deleted projects from Recents", e)
			}
		}
		return present
	}

	/** SQLite cannot tell that two paths lead to the same directory, so this is where such rows are merged. */
	private suspend fun loadProjectsFromDatabase(): List<RecentProject> =
		recentProjectDatabase.withTransaction {
			reconcileCanonicalProjectLocations()
			recentProjectDao.dumpAll() ?: emptyList()
		}

	private suspend fun reconcileCanonicalProjectLocations() {
		// A link in the place of a project keeps its path, by which it is recognised when it is to be deleted.
		val projects = recentProjectDao.dumpAll().orEmpty().filterNot { File(it.location).isReplacedByLink() }
		val reconciled = reconcileRecentProjectLocations(projects)
		val retainedIds = reconciled.mapTo(mutableSetOf()) { it.id }
		val duplicateIds = projects.filterNot { it.id in retainedIds }.map { it.id }
		if (duplicateIds.isNotEmpty()) {
			recentProjectDao.deleteByIds(duplicateIds)
		}
		val originalById = projects.associateBy { it.id }
		reconciled.forEach { project ->
			if (originalById[project.id] != project) {
				recentProjectDao.update(project)
			}
		}
	}

	fun notifyFiltersSaved() {
		viewModelScope.launch {
			_filterEvents.emit(Unit)
		}
	}

	private suspend fun applyFilters() {
		_filterState.value = FilterState(currentQuery, currentSort, isAscending)
		withContext(Dispatchers.Default) {
			// From the read to the published list, so that the last pass to publish has read the newest projects.
			filtering.withLock { filterAndPublish() }
		}
	}

	private fun filterAndPublish() {
		var result = allProjects

		if (currentQuery.isNotEmpty()) {
			result = result.filter { it.name.contains(currentQuery, ignoreCase = true) }
		}

		val criteria = currentSort
		if (criteria != null) {
			result =
				when (criteria) {
					SortCriteria.NAME -> result.sortedBy { it.name.lowercase() }
					SortCriteria.DATE_CREATED -> result.sortedBy { it.createdAt }
					SortCriteria.DATE_MODIFIED -> result.sortedBy { it.lastModified }
				}
			if (!isAscending) {
				result = result.reversed()
			}
		}
		_projects.postValue(result)
	}

	suspend fun onSearchQuery(query: String) {
		currentQuery = query.trim()
		applyFilters()
	}

	suspend fun onSortSelected(criteria: SortCriteria?) {
		currentSort = criteria
		applyFilters()
	}

	suspend fun onSortDirectionChanged(ascending: Boolean) {
		isAscending = ascending
		applyFilters()
	}

	suspend fun clearFilters() {
		currentSort = null
		isAscending = true
		currentQuery = ""
		applyFilters()
	}

	suspend fun clearSort() {
		currentSort = null
		isAscending = true
		applyFilters()
	}

	suspend fun getProjectByLocation(location: String): RecentProject? =
		withContext(Dispatchers.IO) {
			recentProjectDao.getProjectByLocation(File(location).canonicalProjectLocation())
		}

	fun renameTargetExists(
		project: ProjectFile,
		newName: String,
	): Boolean {
		if (newName.equals(project.name, ignoreCase = true)) return false
		val projectDirectory = File(project.path).parentFile ?: return false
		val targetPath = File(projectDirectory, newName).absolutePath
		return allProjects.any { it.path == targetPath }
	}

	fun insertProjectFromFolder(
		name: String,
		location: String,
	) = viewModelScope.launch(Dispatchers.IO) { insertIfAbsent(name, location) }

	private suspend fun insertIfAbsent(
		name: String,
		location: String,
		modifiedAt: String? = null,
	) {
		val projectLocation = File(location).canonicalProjectLocation()
		// Check by location so different projects may share a name without blocking import.
		val existingProject = recentProjectDao.getProjectByLocation(projectLocation)
		if (existingProject == null) {
			val createdAt = getCreatedTime(projectLocation)
			val unknown = Language.Unknown.lang
			val detectedLanguage = readProjectLanguage(File(projectLocation))
			val languageToStore = if (detectedLanguage != unknown) detectedLanguage else unknown
			recentProjectDao.insert(
				RecentProject(
					location = projectLocation,
					name = name,
					createdAt = createdAt.toString(),
					lastModified = modifiedAt ?: getLastModifiedTime(projectLocation).toString(),
					templateName = unknown,
					language = languageToStore,
				),
			)
		}
	}

	/** Whether a link in [location] now leads to a directory other than the one the user was shown. */
	private fun leadsElsewhere(location: String): Boolean {
		val file = File(location)
		val listed = listedDirectories[location]
		return file.isReplacedByLink() || (listed != null && listed != file.canonicalProjectLocation())
	}

	fun deleteProject(project: ProjectFile) = deleteProjectByLocation(project.path)

	suspend fun removeProjectFromRecents(location: String) =
		withContext(Dispatchers.IO) {
			try {
				val file = File(location)
				recentProjectDao.deleteByLocation(if (file.isReplacedByLink()) location else file.canonicalProjectLocation())
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				logger.error("Failed to remove missing project from Recents", e)
			}
		}

	fun deleteProjectByLocation(location: String) =
		viewModelScope.launch {
			try {
				val success =
					withContext(Dispatchers.IO) {
						if (leadsElsewhere(location)) {
							logger.warn("Not deleted, since it leads to another directory now: {}", location)
							return@withContext null
						}
						val projectLocation = File(location).canonicalProjectLocation()
						val projectToDelete =
							recentProjectDao.getProjectByLocation(projectLocation)
								?: return@withContext null
						val isDeleted = FileUtils.delete(projectToDelete.location)

						if (isDeleted) {
							recentProjectDao.deleteByLocation(projectToDelete.location)
						}
						projectToDelete.takeIf { isDeleted }
					}

				if (success != null) {
					// Update LiveData
					val currentList = _projects.value ?: emptyList()
					allProjects = allProjects.filter { it.path != success.location }
					_projects.value = currentList.filter { it.path != success.location }
					// A load under way may have read the row before it was deleted.
					loadProjects()
					_deletionStatus.emit(true)
				} else {
					// Emit failure if files couldn't be deleted
					_deletionStatus.emit(false)
				}
			} catch (e: IOException) {
				logger.error("An I/O error occurred during project deletion", e)
				_deletionStatus.emit(false)
			} catch (e: SQLException) {
				logger.error("A database error occurred during project deletion", e)
				_deletionStatus.emit(false)
			} catch (e: SecurityException) {
				logger.error("Security error during project deletion", e)
				_deletionStatus.emit(false)
			}
			vacuumDatabase()
		}

	fun updateProject(renamedFile: RecentProjectsAdapter.RenamedFile) =
		updateProject(
			renamedFile.oldName,
			renamedFile.newName,
			renamedFile.oldPath,
			renamedFile.newPath,
		)

	fun updateProject(
		oldName: String,
		newName: String,
		oldLocation: String,
		newLocation: String,
	) = viewModelScope.launch(Dispatchers.IO) {
		try {
			val modifiedAt = System.currentTimeMillis().toString()
			val newProjectLocation = File(newLocation).canonicalProjectLocation()
			// All or nothing, as a failure also undoes the rename on disk.
			val isUpdated =
				recentProjectDatabase.withTransaction {
					// Loading can have merged the project into a row with another path to it since the user saw it.
					setOfNotNull(
						oldLocation,
						listedDirectories[oldLocation] ?: File(oldLocation).canonicalProjectLocation(),
						findRenamed(oldLocation),
					)
						.any { recentProjectDao.updateNameAndLocation(it, newName, newProjectLocation) > 0 }
						.also { if (it) recentProjectDao.updateLastModified(newProjectLocation, modifiedAt) }
				}
			if (!isUpdated) {
				logger.warn("No recent project at {}, adding {}", oldLocation, newProjectLocation)
				insertIfAbsent(newName, newProjectLocation, modifiedAt)
			}
			loadProjects()
			_renameStatus.emit(true)
		} catch (e: SQLException) {
			logger.error("Failed to update project after rename ($oldName -> $newName)", e)
			val rolledBack = File(newLocation).renameTo(File(oldLocation))
			if (rolledBack) {
				logger.info("Rolled back filesystem rename: $newLocation -> $oldLocation")
			} else {
				logger.error("Rollback failed; filesystem and DB are out of sync (disk=$newLocation, db=$oldLocation)")
			}
			_renameStatus.emit(false)
		}
	}

	/**
	 * The path in Recents of the directory that was at [oldLocation] until it was renamed, when they are
	 * two different paths. The directory is gone from both, but the one it was in is still there to compare.
	 */
	private suspend fun findRenamed(oldLocation: String): String? {
		val old = File(oldLocation)
		return recentProjectDao
			.dumpAll()
			.orEmpty()
			.map { File(it.location) }
			.filter { it.name.equals(old.name, ignoreCase = true) && it.isDeletedProjectDirectory() }
			.singleOrNull { isSameDirectory(it.parent.orEmpty(), old.parent.orEmpty()) }
			?.path
	}

	fun updateProjectModifiedDate(location: String) =
		viewModelScope.launch(Dispatchers.IO) {
			val modifiedAt = System.currentTimeMillis()
			recentProjectDao.updateLastModified(
				location = File(location).canonicalProjectLocation(),
				lastModified = modifiedAt.toString(),
			)
			loadProjects()
		}

	fun deleteSelectedProjects(selectedLocations: List<String>) =
		viewModelScope.launch {
			if (selectedLocations.isEmpty()) {
				return@launch
			}

			var allDeletionsSucceeded = true

			try {
				withContext(Dispatchers.IO) {
					val (links, directories) = selectedLocations.partition(::leadsElsewhere)
					if (links.isNotEmpty()) {
						logger.warn("Not deleted, since they lead to other directories now: {}", links)
						allDeletionsSucceeded = false
					}
					val canonicalLocations = directories.map { File(it).canonicalProjectLocation() }
					val projectsToDelete = recentProjectDao.getProjectsByLocations(canonicalLocations)
					val successfullyDeletedLocations = mutableListOf<String>()

					val found = projectsToDelete.mapTo(HashSet()) { it.location }
					for (location in canonicalLocations) {
						if (location !in found && File(location).exists()) {
							logger.warn("Not deleted, since its path in Recents has changed: {}", location)
							allDeletionsSucceeded = false
						}
					}

					for (projectToDelete in projectsToDelete) {
						// Delete from storage
						val isDeletedFromStorage = FileUtils.delete(projectToDelete.location)

						if (isDeletedFromStorage) {
							successfullyDeletedLocations.add(projectToDelete.location)
						} else {
							logger.warn("Failed to delete project files from storage: ${projectToDelete.location}")
							allDeletionsSucceeded = false
						}
					}

					if (successfullyDeletedLocations.isNotEmpty()) {
						// Delete from database
						recentProjectDao.deleteByLocations(successfullyDeletedLocations)
					}
				}

				vacuumDatabase()
				loadProjects()

				_deletionStatus.emit(allDeletionsSucceeded)
			} catch (e: Exception) {
				logger.error("An exception occurred during project deletion", e)
				_deletionStatus.emit(false)
			}
		}

	private suspend fun vacuumDatabase() {
		withContext(Dispatchers.IO) {
			runCatching {
				recentProjectDatabase.vacuum()
			}
		}
	}
}