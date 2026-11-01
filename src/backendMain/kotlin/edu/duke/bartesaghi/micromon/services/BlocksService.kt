package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.jobs.AuthInfo
import edu.duke.bartesaghi.micromon.jobs.Job
import edu.duke.bartesaghi.micromon.jobs.authJob
import io.ktor.application.*
import io.ktor.features.*
import io.kvision.remote.RemoteOption
import io.kvision.remote.ServiceException


/**
 * Temporary tool to show unified refinement results from all refinement jobs
 */
actual class BlocksService : IBlocksService, Service {

	@Inject
	override lateinit var call: ApplicationCall

	private fun String.authJob(permission: ProjectPermission): AuthInfo<Job> =
		authJob(this, permission)

	override suspend fun listFilters(jobId: String, filterType: PreprocessingFilterType): List<String> = sanitizeExceptions {

		jobId.authJob(ProjectPermission.Read)

		return PreprocessingFilters.ofJob(jobId, filterType).getAll()
			.map { it.name }
	}

	override suspend fun getFilter(jobId: String, name: String, filterType: PreprocessingFilterType): PreprocessingFilter = sanitizeExceptions {

		jobId.authJob(ProjectPermission.Read)

		return PreprocessingFilters.ofJob(jobId, filterType)[name]
			?: throw ServiceException("no filter named $name")
	}

	override suspend fun saveFilter(jobId: String, filter: PreprocessingFilter, filterType: PreprocessingFilterType) = sanitizeExceptions {

		jobId.authJob(ProjectPermission.Write)

		PreprocessingFilters.ofJob(jobId, filterType).save(filter)
	}

	override suspend fun deleteFilter(jobId: String, name: String, filterType: PreprocessingFilterType) = sanitizeExceptions {

		jobId.authJob(ProjectPermission.Write)

		PreprocessingFilters.ofJob(jobId, filterType).delete(name)
	}

	override suspend fun filterOptions(search: String?, initial: String?, state: String?): List<RemoteOption> = sanitizeExceptions {

		val (jobId, filterType) = parseFilterOptionsState(state)

		jobId.authJob(ProjectPermission.Read)

		val header = listOf(
			RemoteOption(NoneFilterOption, "(None)"),
			RemoteOption(divider = true)
		)

		val types = filterType?.let { listOf(it) } ?: listOf(
			PreprocessingFilterType.TABLE,
			PreprocessingFilterType.PLOT,
			PreprocessingFilterType.COMBO,
		)
		val options = types.flatMap { type -> filterOptionsFor(jobId, type) }

		return header + options
	}

	private fun filterOptionsFor(jobId: String, filterType: PreprocessingFilterType): List<RemoteOption> {
		val typeLabel = when (filterType) {
			PreprocessingFilterType.TABLE -> "Table"
			PreprocessingFilterType.PRISMPYP -> "prismpyp"
			PreprocessingFilterType.PLOT -> "Lasso"
			PreprocessingFilterType.COMBO -> "Combination"
		}
		return PreprocessingFilters.ofJob(jobId, filterType).getAll()
			.sortedBy { it.name }
			.map { filter ->
				RemoteOption(encodeFilterChoice(filterType, filter.name), "${filter.name} ($typeLabel)")
			}
	}

	/** Null filter type means table, lasso, and combination together. */
	private fun parseFilterOptionsState(state: String?): Pair<String, PreprocessingFilterType?> {
		val raw = state?.trim() ?: throw BadRequestException("no state given")
		val comma = raw.indexOf(',')
		// Legacy: nodes passed only the preprocessing job id (table filters); default to TABLE.
		if (comma < 0) {
			return raw to PreprocessingFilterType.TABLE
		}
		val jobId = raw.substring(0, comma).trim()
		val type = when (val kind = raw.substring(comma + 1).trim().uppercase()) {
			"TABLE" -> PreprocessingFilterType.TABLE
			"PRISMPYP" -> PreprocessingFilterType.PRISMPYP
			"PLOT" -> PreprocessingFilterType.PLOT
			"COMBO" -> PreprocessingFilterType.COMBO
			"ALL" -> null
			else -> throw BadRequestException("filterType must be TABLE, PRISMPYP, PLOT, COMBO, or ALL, not $kind")
		}
		return jobId to type
	}
}
