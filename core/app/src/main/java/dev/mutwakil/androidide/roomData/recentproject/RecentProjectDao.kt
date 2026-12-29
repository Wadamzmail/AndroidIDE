package dev.mutwakil.androidide.roomData.recentproject

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.mutwakil.androidide.templates.Language

@Dao
interface RecentProjectDao {
	@Insert(onConflict = OnConflictStrategy.IGNORE)
	suspend fun insert(project: RecentProject)

	/**
	 * Adds [project], or refreshes the language and the template of the one at its location. A value that
	 * is not known never replaces a stored one.
	 */
	@Transaction
	suspend fun save(project: RecentProject) {
		insert(project)
		val unknown = Language.Unknown.lang
		if (!project.language.equals(unknown, ignoreCase = true)) updateLanguage(project.location, project.language)
		if (!project.templateName.equals(unknown, ignoreCase = true)) updateTemplateName(project.location, project.templateName)
	}

	@Update
	suspend fun update(project: RecentProject)

	@Query("DELETE FROM recent_project_table WHERE id IN (:ids)")
	suspend fun deleteByIds(ids: List<Int>)

	@Query("DELETE FROM recent_project_table WHERE location = :location")
	suspend fun deleteByLocation(location: String)

	@Query("SELECT * FROM recent_project_table order by last_modified DESC, create_at DESC")
	suspend fun dumpAll(): List<RecentProject>?

	@Query("SELECT * FROM recent_project_table WHERE location = :location LIMIT 1")
	suspend fun getProjectByLocation(location: String): RecentProject?

	@Query("SELECT * FROM recent_project_table WHERE location IN (:locations)")
	suspend fun getProjectsByLocations(locations: List<String>): List<RecentProject>

	@Query("DELETE FROM recent_project_table")
	suspend fun deleteAll()

	@Query("DELETE FROM recent_project_table WHERE location IN (:locations)")
	suspend fun deleteByLocations(locations: List<String>)

	/** Returns the number of projects at [oldLocation]. */
	@Query("UPDATE recent_project_table SET name = :newName, location = :newLocation WHERE location = :oldLocation")
	suspend fun updateNameAndLocation(
		oldLocation: String,
		newName: String,
		newLocation: String,
	): Int

	@Query("UPDATE recent_project_table SET last_modified = :lastModified WHERE location = :location")
	suspend fun updateLastModified(
		location: String,
		lastModified: String,
	)

	@Query("UPDATE recent_project_table SET language = :language WHERE location = :location")
	suspend fun updateLanguage(
		location: String,
		language: String,
	)

	@Query("UPDATE recent_project_table SET template_name = :templateName WHERE location = :location")
	suspend fun updateTemplateName(
		location: String,
		templateName: String,
	)

	@Query("SELECT COUNT(*) FROM recent_project_table")
	suspend fun getCount(): Int
}