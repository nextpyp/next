package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.components.GainCheckPanels
import edu.duke.bartesaghi.micromon.components.GainTransform
import edu.duke.bartesaghi.micromon.components.ImportDataGainCorrectedImage
import edu.duke.bartesaghi.micromon.components.addJobMetaInfoLines
import edu.duke.bartesaghi.micromon.components.toGainTransform
import edu.duke.bartesaghi.micromon.diagram.nodes.*
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams


private data class ImportDataImageViewInfo(
	val path: String?,
	val fileCount: String?,
	/**
	 * Only the raw-data blocks run pyp_gainref, which is what produces the frame average and
	 * untransformed gain reference the orientation check compares. Relion imports never have them.
	 */
	val supportsGainCheck: Boolean = false,
	/** Whether the block has a gain reference whose orientation is worth checking. */
	val hasGainReference: Boolean = false,
	/** The block's current setting, so the check starts from what the user already has. */
	val gainTransform: GainTransform = GainTransform(),
	/**
	 * Whether the block has finished args, and so images on disk to show.
	 *
	 * Deleting a block's files and data returns its args to pending, which is the only signal
	 * here that says the previews are gone: the parameters survive the delete, so everything
	 * derived from them goes on describing images that no longer exist. Asking for one anyway
	 * gets a placeholder served with a 200, which nothing on this side can tell apart from a
	 * real preview, so the images have to be left unasked for rather than shown and cleared.
	 */
	val hasOutput: Boolean = true
)

private suspend fun mountImportDataImageContent(
	ctx: BlockContentContext,
	job: JobData,
	loadInfo: suspend () -> ImportDataImageViewInfo,
	applyGainTransform: (suspend (BlockContentContext, GainTransform) -> Boolean)? = null,
) {
	val bar = ctx.bar
	val content = ctx.content

	val info = try {
		loadInfo()
	} catch (t: Throwable) {
		content.errorMessage(t)
		return
	}

	val metaLines = mutableListOf<String>()
	info.path?.let { path ->
		metaLines.add(path)
	}
	info.fileCount?.let { count ->
		metaLines.add(count)
	}
	bar.addJobMetaInfoLines(metaLines)

	// Nothing has been produced, or it has just been deleted, so there is nothing to show. Saying
	// so beats the alternative of panels holding placeholders and plots of them.
	if (!info.hasOutput) {
		content.div(classes = setOf("import-data-image-content")) {
			div(
				"No images yet. Run the block to produce them.",
				classes = setOf("import-data-image-empty")
			)
		}
		return
	}

	if (!info.supportsGainCheck) {
		content.div(classes = setOf("import-data-image-content")) {
			add(ImportDataGainCorrectedImage(GainCheckPanels.jobImageBaseUrl(job.jobId)))
		}
		return
	}

	// Without a gain reference pyp applies no correction, so there is no orientation to check
	// and nothing was corrected, which makes the usual panel title a lie.
	if (!info.hasGainReference) {
		content.div(classes = setOf("import-data-image-content")) {
			add(ImportDataGainCorrectedImage(GainCheckPanels.jobImageBaseUrl(job.jobId), title = "Frame Average"))
		}
		return
	}

	val gainCheck = try {
		Services.jobs.getGainCheck(job.jobId).unwrap()
	} catch (t: Throwable) {
		// used for captions and the geometry check, so don't fail the view over it
		null
	}

	val onApply: (suspend (GainTransform) -> Boolean)? = applyGainTransform?.let { apply ->
		{ transform ->
			val saved = try {
				apply(ctx, transform)
			} catch (t: Throwable) {
				Toast.error(t.message ?: "(Unknown error)")
				t.reportError()
				false
			}
			if (saved) {
				Toast.success("Saved ${transform.describe()}. Run the block to apply it.")
			} else {
				Toast.info("The block parameters already have ${transform.describe()}.")
			}
			saved
		}
	}

	content.div(classes = setOf("import-data-image-content")) {
		add(GainCheckPanels(GainCheckPanels.jobImageBaseUrl(job.jobId), gainCheck, info.gainTransform, onApply))
	}
}

private class ImportDataImageView(
	val project: ProjectData,
	val job: JobData,
	override val routed: Routed,
	val nodeType: MicromonDiagrams.NodeType,
	val loadInfo: suspend () -> ImportDataImageViewInfo,
	val onGo: (Widget, Viewport, ProjectData, JobData) -> Unit,
	val applyGainTransform: (suspend (BlockContentContext, GainTransform) -> Boolean)? = null
) : View {

	override val elem = Div(classes = setOf("dock-page", "import-data-image"))

	override fun init(viewport: Viewport) {

		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = nodeType.iconClass) {
					onGo(this, viewport, project, job)
				}
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountImportDataImageContent(BlockContentContext(viewport, layout, project, job), job, loadInfo, applyGainTransform)
		}
	}
}


fun Widget.onGoToTomographyRawData(viewport: Viewport, project: ProjectData, job: TomographyRawDataData) {
	onShow(TomographyRawDataView.path(project, job)) {
		viewport.setView(TomographyRawDataView(project, job))
	}
}

private suspend fun tomographyRawDataInfo(job: TomographyRawDataData): ImportDataImageViewInfo {
	val (args, display) = job.newestArgsAndDisplay()
		?: throw IllegalStateException("Job has no data")
	val pypArgs = Args.fromJson(Services.tomographyRawData.getArgs())
	val values = args.values.toArgValues(pypArgs)
	return ImportDataImageViewInfo(
		path = values.dataPath,
		fileCount = "${display.numTiltSeries?.formatWithDigitGroupsSeparator() ?: "??"} tilt-series",
		supportsGainCheck = true,
		hasGainReference = values.hasGainReference,
		gainTransform = values.toGainTransform(),
		hasOutput = job.args.finished != null
	)
}

/**
 * Saves an orientation into a block's parameters the same way its parameters form would, so that
 * a real change leaves the block flagged as needing another run and values that already match
 * change nothing at all.
 *
 * @return whether anything was saved
 */
private suspend fun <T : Any> saveGainTransformArgs(
	ctx: BlockContentContext,
	currentArgs: JobArgs<T>,
	newArgs: T,
	edit: suspend (String, T?) -> JobData
): Boolean {

	val node = ctx.node
	val saved = if (node != null) {
		// going through the node keeps the diagram's status and buttons in step with the save
		node.saveArgEdit(currentArgs, newArgs, edit)
	} else {
		// There is no node in the standalone view to hold the saved state, and nothing here can
		// stand in for one: a block's display is derived from its args, so writing the pending args
		// locally without the matching display leaves the two disagreeing about whether a run is
		// pending. Callers read the block back from the server, where the two are derived together.
		val diff = currentArgs.diff(newArgs)
		if (diff.shouldSave) {
			edit(ctx.job.jobId, diff.newNextArgs(newArgs))
			true
		} else {
			false
		}
	}

	if (saved) {
		// The parameters form is built once and then kept between tab switches, so it has to be
		// told its values moved under it, or it goes on showing the ones it was built with.
		ctx.layout.blockPage?.invalidateParametersForm()
	}

	return saved
}

/** Writes the orientation the user settled on into the block's parameters, ready to run. */
private suspend fun applyTomographyRawDataGainTransform(
	ctx: BlockContentContext,
	transform: GainTransform
): Boolean {
	// The node carries the freshest copy once an earlier save has landed. Without one, the view's
	// own copy is left behind by the first save, so read the block back instead.
	val current = ctx.node?.baseJob as? TomographyRawDataData
		?: Services.tomographyRawData.get(ctx.job.jobId)
	val args = current.newestArgsAndDisplay()?.first
		?: throw IllegalStateException("Job has no data")
	val pypArgs = Args.fromJson(Services.tomographyRawData.getArgs())
	val values = args.values.toArgValues(pypArgs)
	values.gainFliph = transform.fliph
	values.gainFlipv = transform.flipv
	values.gainRotation = transform.rotation
	return saveGainTransformArgs(ctx, current.args, TomographyRawDataArgs(values = values.toToml())) { jobId, newArgs ->
		Services.tomographyRawData.edit(jobId, newArgs)
	}
}

class TomographyRawDataView(override val project: ProjectData, private val job: TomographyRawDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = TomographyRawDataView,
	nodeType = TomographyRawDataNode.type,
	loadInfo = { tomographyRawDataInfo(job) },
	onGo = { w, v, p, j -> w.onGoToTomographyRawData(v, p, j as TomographyRawDataData) },
	applyGainTransform = { ctx, transform -> applyTomographyRawDataGainTransform(ctx, transform) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyRawData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyRawData.get(jobId)
						viewport.setView(TomographyRawDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyRawDataData) =
			"/project/${project.owner.id}/${project.projectId}/tomographyRawData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyRawDataData) {
			routing.show(path(project, job))
			viewport.setView(TomographyRawDataView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyRawDataData) {
			mountImportDataImageContent(
				ctx,
				job,
				loadInfo = { tomographyRawDataInfo(job) },
				applyGainTransform = { ctx, transform -> applyTomographyRawDataGainTransform(ctx, transform) }
			)
		}
	}
}


fun Widget.onGoToSingleParticleRawData(viewport: Viewport, project: ProjectData, job: SingleParticleRawDataData) {
	onShow(SingleParticleRawDataView.path(project, job)) {
		viewport.setView(SingleParticleRawDataView(project, job))
	}
}

private suspend fun singleParticleRawDataInfo(job: SingleParticleRawDataData): ImportDataImageViewInfo {
	val (args, display) = job.newestArgsAndDisplay()
		?: throw IllegalStateException("Job has no data")
	val pypArgs = Args.fromJson(Services.singleParticleRawData.getArgs())
	val values = args.values.toArgValues(pypArgs)
	return ImportDataImageViewInfo(
		path = values.dataPath,
		fileCount = "${display.numMovies?.formatWithDigitGroupsSeparator() ?: "??"} file(s)",
		supportsGainCheck = true,
		hasGainReference = values.hasGainReference,
		gainTransform = values.toGainTransform(),
		hasOutput = job.args.finished != null
	)
}

/** Writes the orientation the user settled on into the block's parameters, ready to run. */
private suspend fun applySingleParticleRawDataGainTransform(
	ctx: BlockContentContext,
	transform: GainTransform
): Boolean {
	// The node carries the freshest copy once an earlier save has landed. Without one, the view's
	// own copy is left behind by the first save, so read the block back instead.
	val current = ctx.node?.baseJob as? SingleParticleRawDataData
		?: Services.singleParticleRawData.get(ctx.job.jobId)
	val args = current.newestArgsAndDisplay()?.first
		?: throw IllegalStateException("Job has no data")
	val pypArgs = Args.fromJson(Services.singleParticleRawData.getArgs())
	val values = args.values.toArgValues(pypArgs)
	values.gainFliph = transform.fliph
	values.gainFlipv = transform.flipv
	values.gainRotation = transform.rotation
	return saveGainTransformArgs(ctx, current.args, SingleParticleRawDataArgs(values = values.toToml())) { jobId, newArgs ->
		Services.singleParticleRawData.edit(jobId, newArgs)
	}
}

class SingleParticleRawDataView(override val project: ProjectData, private val job: SingleParticleRawDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = SingleParticleRawDataView,
	nodeType = SingleParticleRawDataNode.type,
	loadInfo = { singleParticleRawDataInfo(job) },
	onGo = { w, v, p, j -> w.onGoToSingleParticleRawData(v, p, j as SingleParticleRawDataData) },
	applyGainTransform = { ctx, transform -> applySingleParticleRawDataGainTransform(ctx, transform) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticleRawData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticleRawData.get(jobId)
						viewport.setView(SingleParticleRawDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleRawDataData) =
			"/project/${project.owner.id}/${project.projectId}/singleParticleRawData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleRawDataData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleRawDataView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleRawDataData) {
			mountImportDataImageContent(
				ctx,
				job,
				loadInfo = { singleParticleRawDataInfo(job) },
				applyGainTransform = { ctx, transform -> applySingleParticleRawDataGainTransform(ctx, transform) }
			)
		}
	}
}


fun Widget.onGoToTomographyRelionData(viewport: Viewport, project: ProjectData, job: TomographyRelionDataData) {
	onShow(TomographyRelionDataView.path(project, job)) {
		viewport.setView(TomographyRelionDataView(project, job))
	}
}

class TomographyRelionDataView(override val project: ProjectData, private val job: TomographyRelionDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = TomographyRelionDataView,
	nodeType = TomographyRelionDataNode.type,
	loadInfo = {
		val (args, display) = job.newestArgsAndDisplay()
			?: throw IllegalStateException("Job has no data")
		val pypArgs = Args.fromJson(Services.tomographyRelionData.getArgs())
		val values = args.values.toArgValues(pypArgs)
		ImportDataImageViewInfo(
			path = values.importRelionPath,
			fileCount = "${display.numTiltSeries?.formatWithDigitGroupsSeparator() ?: "??"} file(s)",
			hasOutput = job.args.finished != null
		)
	},
	onGo = { w, v, p, j -> w.onGoToTomographyRelionData(v, p, j as TomographyRelionDataData) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyRelionData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyRelionData.get(jobId)
						viewport.setView(TomographyRelionDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyRelionDataData) =
			"/project/${project.owner.id}/${project.projectId}/tomographyRelionData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyRelionDataData) {
			routing.show(path(project, job))
			viewport.setView(TomographyRelionDataView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyRelionDataData) {
			mountImportDataImageContent(ctx, job, loadInfo = {
				val (args, display) = job.newestArgsAndDisplay()
					?: throw IllegalStateException("Job has no data")
				val pypArgs = Args.fromJson(Services.tomographyRelionData.getArgs())
				val values = args.values.toArgValues(pypArgs)
				ImportDataImageViewInfo(
					path = values.importRelionPath,
					fileCount = "${display.numTiltSeries?.formatWithDigitGroupsSeparator() ?: "??"} file(s)",
					hasOutput = job.args.finished != null
				)
			})
		}
	}
}


fun Widget.onGoToSingleParticleRelionData(viewport: Viewport, project: ProjectData, job: SingleParticleRelionDataData) {
	onShow(SingleParticleRelionDataView.path(project, job)) {
		viewport.setView(SingleParticleRelionDataView(project, job))
	}
}

class SingleParticleRelionDataView(override val project: ProjectData, private val job: SingleParticleRelionDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = SingleParticleRelionDataView,
	nodeType = SingleParticleRelionDataNode.type,
	loadInfo = {
		val (args, display) = job.newestArgsAndDisplay()
			?: throw IllegalStateException("Job has no data")
		val pypArgs = Args.fromJson(Services.singleParticleRelionData.getArgs())
		val values = args.values.toArgValues(pypArgs)
		ImportDataImageViewInfo(
			path = values.importRelionPath,
			fileCount = "${display.numMovies?.formatWithDigitGroupsSeparator() ?: "??"} file(s)",
			hasOutput = job.args.finished != null
		)
	},
	onGo = { w, v, p, j -> w.onGoToSingleParticleRelionData(v, p, j as SingleParticleRelionDataData) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticleRelionData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticleRelionData.get(jobId)
						viewport.setView(SingleParticleRelionDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleRelionDataData) =
			"/project/${project.owner.id}/${project.projectId}/singleParticleRelionData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleRelionDataData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleRelionDataView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleRelionDataData) {
			mountImportDataImageContent(ctx, job, loadInfo = {
				val (args, display) = job.newestArgsAndDisplay()
					?: throw IllegalStateException("Job has no data")
				val pypArgs = Args.fromJson(Services.singleParticleRelionData.getArgs())
				val values = args.values.toArgValues(pypArgs)
				ImportDataImageViewInfo(
					path = values.importRelionPath,
					fileCount = "${display.numMovies?.formatWithDigitGroupsSeparator() ?: "??"} file(s)",
					hasOutput = job.args.finished != null
				)
			})
		}
	}
}
