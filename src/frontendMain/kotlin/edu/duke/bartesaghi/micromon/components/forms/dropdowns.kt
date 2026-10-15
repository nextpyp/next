package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.nodes.TomographyImportDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyImportDataPureNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeParticlesNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingClosedNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPurePreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographySessionDataNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyWarpPreprocessingNodeConfig
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleImportDataNode
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePickingNode
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePreprocessingNode
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePrismPypNode
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePurePreprocessingNode
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleSessionDataNode
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyPickingClosedNode
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyPickingNode
import edu.duke.bartesaghi.micromon.services.BlocksServiceManager
import edu.duke.bartesaghi.micromon.services.IBlocksService
import edu.duke.bartesaghi.micromon.services.NoneFilterOption
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import io.kvision.core.Container
import io.kvision.core.onEvent
import io.kvision.form.FormControl
import io.kvision.form.FormPanel
import io.kvision.form.StringFormControl
import io.kvision.form.select.SelectOption
import io.kvision.form.select.SelectRemote
import io.kvision.form.select.SelectRemoteInput
import io.kvision.html.Div
import io.kvision.remote.RemoteOption


/**
 * At creation time, no select options will have been loaded from the server yet,
 * so no value will be selected as the default.
 * As soon as options become loaded, pick the first one as the default selection.
 */
fun SelectRemoteInput<*>.setFirstAsDefault() {
	val sel = this
	onEvent {
		refreshedBsSelect = {
			// after the items are loaded from the server
			if (sel.value == null) {
				sel.value = sel.getChildren()
					.filterIsInstance<SelectOption>()
					.firstOrNull()
					?.value
			}
		}
	}
}


/**
 * Tragically, RemoteSelect(Input) doesn't correctly select the current value by default
 * I guess it doesn't have any options from the server yet? Whatever ...
 * This function tries to fix that.
 */
fun SelectRemote<*>.lookupDefault(looker: suspend (String) -> List<RemoteOption>) {

	val select = input
	select.onEvent {
		loadedBsSelect = e@{

			// if we have a value, make sure there's a selected option
			// because somehow the control dosen't do this already!! ARGHH!!!
			val value = select.value
				?: return@e

			// see if there's an option already
			val option = select.getChildren()
				.filterIsInstance<SelectOption>()
				.filter { it.value == value }
				.firstOrNull()
			if (option != null) {
				return@e
			}

			// nope, lookup the option
			AppScope.launch {

				looker(value)
					.firstOrNull()
					?.let {
						select.add(it.toSelectOption(true))
					}
			}
		}
	}
}


private fun RemoteOption.toSelectOption(selected: Boolean): SelectOption =
	SelectOption(
		value,
		text,
		subtext,
		icon,
		divider,
		disabled,
		selected,
		className?.let { setOf(it) } ?: setOf()
	)


fun tableMicrographFilterSelect(upstreamNode: Node): StringFormControl =
	if (upstreamNode is SingleParticlePurePreprocessingNode) {
		micrographFilterSelect(upstreamNode, PreprocessingFilterType.TABLE, "Filter micrographs (Table)")
	} else {
		HiddenString()
	}


fun prismPypMicrographFilterSelect(upstreamNode: Node): StringFormControl =
	if (upstreamNode is SingleParticlePrismPypNode) {
		micrographFilterSelect(upstreamNode, PreprocessingFilterType.PRISMPYP, "Filter micrographs (prismPYP)")
	} else {
		HiddenString()
	}


/** Job that owns saved Table filters: picking first, then preprocessing/import/session. */
fun spaMicrographFilterSourceNode(upstreamNode: Node): Node? {
	val chain = listOf(upstreamNode) + upstreamNode.getUpstreamNodesIteratively()
	return chain.firstOrNull { it is SingleParticlePickingNode }
		?: chain.firstOrNull {
			it is SingleParticlePreprocessingNode
				|| it is SingleParticleImportDataNode
				|| it is SingleParticleSessionDataNode
		}
}

/**
 * Particle-picking blocks that save a table filter of tilt series.
 * The next block downstream lists those names and writes the chosen subset at launch.
 */
fun Node.savedPickingTiltSeriesFilters(): Boolean =
	this is TomographyPickingNode || this is TomographyPickingClosedNode


private val tiltSeriesTableFilterOwnerIds = setOf(
	TomographyPickingNodeConfig.ID,
	TomographyPickingClosedNodeConfig.ID,
	TomographyPreprocessingNodeConfig.ID,
	TomographyPurePreprocessingNodeConfig.ID,
	TomographyImportDataNodeConfig.ID,
	TomographyImportDataPureNodeConfig.ID,
	TomographySessionDataNodeConfig.ID,
	TomographyRelionDataNodeConfig.ID,
	TomographyMergeDataNodeConfig.ID,
	TomographyMergeParticlesNodeConfig.ID,
	TomographyWarpPreprocessingNodeConfig.ID,
)

/** The block this one is wired to, when that block saved a table filter of tilt series. */
fun tiltSeriesFilterSourceNode(upstreamNode: Node): Node? =
	upstreamNode.takeIf { it.config.id in tiltSeriesTableFilterOwnerIds }

fun tiltSeriesFilterSelect(upstreamNode: Node, label: String = "Filter tilt-series"): StringFormControl {
	val source = tiltSeriesFilterSourceNode(upstreamNode) ?: return HiddenString()
	return SelectRemote(
		serviceManager = BlocksServiceManager,
		function = IBlocksService::filterOptions,
		stateFunction = { source.jobId },
		label = label,
		preload = true
	)
}

fun <T : Any> noneFilterMapper(
	getFilter: (T) -> String?,
	copyFilter: (T, String?) -> T,
): ArgsMapper<T> =
	ArgsMapper(
		toForm = { args ->
			if (getFilter(args) == null) copyFilter(args, NoneFilterOption) else args
		},
		fromForm = { args ->
			if (getFilter(args) == NoneFilterOption) copyFilter(args, null) else args
		}
	)


fun spaMicrographFilterControls(upstreamNode: Node): Pair<StringFormControl, StringFormControl> {
	val source = spaMicrographFilterSourceNode(upstreamNode)
		?: return HiddenString() to HiddenString()
	val table = micrographFilterSelect(source, PreprocessingFilterType.TABLE, "Filter micrographs (Table)")
	val prismpyp = if (source is SingleParticlePickingNode) {
		HiddenString()
	} else {
		micrographFilterSelect(source, PreprocessingFilterType.PRISMPYP, "Filter micrographs (prismPYP)")
	}
	return table to prismpyp
}

fun micrographFilterSelect(
	upstreamNode: Node,
	filterType: PreprocessingFilterType,
	label: String,
): SelectRemote<*> =
	SelectRemote(
		serviceManager = BlocksServiceManager,
		function = IBlocksService::filterOptions,
		stateFunction = { "${upstreamNode.jobId},${filterType.name}" },
		label = label,
		preload = true
	).apply {
		addCssClass("micrograph-filter-select")
	}


fun FormPanel<*>.layoutMicrographFiltersOnOneRow() {
	val filters = getChildren().filter { child ->
		child.hasCssClass("micrograph-filter-select") ||
			(child is Container && child.getChildren().any { it.hasCssClass("micrograph-filter-select") })
	}
	if (filters.size < 2) {
		return
	}
	val insertAt = getChildren().indexOf(filters.first()).coerceAtLeast(0)
	filters.forEach { remove(it) }
	val row = Div(classes = setOf("micrograph-filter-row"))
	add(insertAt, row)
	filters.forEach { row.add(it) }
}


fun <T : Any> prismPypFilterArgsMapper(
	getFilter: (T) -> String?,
	copyFilter: (T, String?) -> T,
): ArgsMapper<T> =
	ArgsMapper(
		toForm = { args ->
			if (getFilter(args) == null) {
				copyFilter(args, NoneFilterOption)
			} else {
				args
			}
		},
		fromForm = { args ->
			if (getFilter(args) == NoneFilterOption) {
				copyFilter(args, null)
			} else {
				args
			}
		}
	)
