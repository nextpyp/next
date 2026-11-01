package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.displayCount
import edu.duke.bartesaghi.micromon.nodes.TomographySubvolExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographySubvolExtractView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographySubvolExtractNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographySubvolExtractData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographySubvolExtractData

	companion object : NodeClientInfo {

		override val config = TomographySubvolExtractNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cut")
		override val jobClass = TomographySubvolExtractData::class
		override val urlFragment = "tomographySubvolExtract"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographySubvolExtractNode(viewport, diagram, project, job as TomographySubvolExtractData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographySubvolExtractNode?)?.job?.args
				?: JobArgs.fromNext(TomographySubvolExtractArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographySubvolExtract.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographySubvolExtractNode(viewport, diagram, project, data))
					if (runAfterSave) {
						runProjectJob(project, data.jobId)
					}
				}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			@Suppress("NAME_SHADOWING")
			val input = input
				?: throw IllegalArgumentException("input required to make job for ${config.id}")
			val args = TomographySubvolExtractArgs(
				values = argValues
			)
			return Services.tomographySubvolExtract.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographySubvolExtractData =
			Services.tomographySubvolExtract.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographySubvolExtract.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographySubvolExtractArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographySubvolExtractArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographySubvolExtractArgs>().apply {
				add(TomographySubvolExtractArgs::filter, tiltSeriesFilterSelect(upstreamNode))
				add(TomographySubvolExtractArgs::filterCombo, tiltSeriesCombinationFilterSelect(upstreamNode))
				add(TomographySubvolExtractArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = noneFilterPairMapper(
				getFilter = TomographySubvolExtractArgs::filter,
				copyFilter = { pending, filter -> pending.copy(filter = filter) },
				getCombo = TomographySubvolExtractArgs::filterCombo,
				copyCombo = { pending, filter -> pending.copy(filterCombo = filter) },
			)
			form.init(args, mapper)
			if (enabled) {
				host.addSaveResetButtons(form, args, mapper, saveAndRun = saveAndRun, onDone = onDone)
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {

		content {
			nodeImageButton(this@TomographySubvolExtractNode, className = extractPreviewThumbClass(job.galleryImageURLs), onSingleClick = {
				TomographySubvolExtractView.go(viewport, project, job)
			}) {
				extractPreviewThumb(job.galleryImageURLs, job.imageURL)
			}
			div(className = "count") {
				div {
					text("${job.numSeries.displayCount()} tilt-series")
				}
				div {
					text("${job.numParticles.displayCount()} sub-volume(s)")
				}
			}
		}

		if (refreshImages) {
			getHTMLElement()?.revalidateDynamicImages()
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographySubvolExtract::edit))
	}
}
