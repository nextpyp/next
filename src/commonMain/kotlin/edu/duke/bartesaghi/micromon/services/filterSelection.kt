package edu.duke.bartesaghi.micromon.services

import io.kvision.remote.ServiceException


/** Separates a filter kind from its name in one downstream dropdown value. */
const val FilterChoiceSeparator = "\u001f"


/**
 * Value stored by the downstream Filter dropdown.
 * Table filters stay a plain name so older blocks still match.
 * Lasso and combination values carry their kind, because names can collide.
 */
fun encodeFilterChoice(type: PreprocessingFilterType, name: String): String =
	when (type) {
		PreprocessingFilterType.PLOT -> "PLOT$FilterChoiceSeparator$name"
		PreprocessingFilterType.COMBO -> "COMBO$FilterChoiceSeparator$name"
		else -> name
	}


data class FilterChoice(
	val name: String,
	val type: PreprocessingFilterType,
)


/** A blank or "(None)" value means no filter. A plain name is a table filter. */
fun parseFilterChoice(raw: String?): FilterChoice? {
	if (raw.isNullOrBlank() || raw == NoneFilterOption) return null
	val sep = raw.indexOf(FilterChoiceSeparator)
	if (sep <= 0) return FilterChoice(raw, PreprocessingFilterType.TABLE)
	val name = raw.substring(sep + FilterChoiceSeparator.length)
	if (name.isEmpty()) return null
	val type = when (raw.substring(0, sep)) {
		"PLOT" -> PreprocessingFilterType.PLOT
		"COMBO" -> PreprocessingFilterType.COMBO
		"TABLE" -> PreprocessingFilterType.TABLE
		else -> return FilterChoice(raw, PreprocessingFilterType.TABLE)
	}
	return FilterChoice(name, type)
}


/** Include/exclude gate for one saved table or lasso filter. */
class FilterIdGate(filter: PreprocessingFilter) {
	private val excluded = filter.excludedIds.toHashSet()
	private val included = filter.includedIds?.toHashSet()

	fun accepts(id: String, inRanges: Boolean): Boolean {
		if (!inRanges || id in excluded) return false
		val include = included ?: return true
		return id in include
	}
}


fun intersectIdLists(lists: List<Set<String>>): Set<String> {
	if (lists.isEmpty()) return emptySet()
	return lists.reduce { acc, ids -> acc intersect ids }
}


data class MissingFilterMember(
	val kind: String,
	val name: String
)


fun missingFilterMembers(
	tableNames: List<String>,
	plotNames: List<String>,
	availableTables: Set<String>,
	availablePlots: Set<String>,
): List<MissingFilterMember> {
	val missing = ArrayList<MissingFilterMember>()
	for (name in tableNames) {
		if (name !in availableTables) missing += MissingFilterMember("table", name)
	}
	for (name in plotNames) {
		if (name !in availablePlots) missing += MissingFilterMember("lasso", name)
	}
	return missing
}


fun missingFilterMessage(combinationName: String, missing: List<MissingFilterMember>): String {
	val parts = missing.joinToString(", ") { "${it.kind} filter \"${it.name}\"" }
	return "combination $combinationName references missing $parts"
}


/**
 * Intersect the current members of a combination.
 * [resolveTable] and [resolvePlot] return the ids that pass that saved filter.
 */
fun resolveCombinationIds(
	filter: PreprocessingFilter,
	availableTables: Set<String>,
	availablePlots: Set<String>,
	resolveTable: (String) -> List<String>,
	resolvePlot: (String) -> List<String>,
): List<String> {
	val tables = filter.tableFilterNames.orEmpty()
	val plots = filter.plotFilterNames.orEmpty()
	val missing = missingFilterMembers(tables, plots, availableTables, availablePlots)
	if (missing.isNotEmpty()) {
		throw ServiceException(missingFilterMessage(filter.name, missing))
	}
	if (tables.isEmpty() && plots.isEmpty()) {
		throw ServiceException("combination ${filter.name} has no members")
	}
	val lists = tables.map { resolveTable(it).toSet() } + plots.map { resolvePlot(it).toSet() }
	return intersectIdLists(lists).toList()
}
