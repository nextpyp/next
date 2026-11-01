package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.displayCount
import edu.duke.bartesaghi.micromon.nodes.TomographyStackExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyStackExtractView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyStackExtractNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyStackExtractData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyStackExtractData

	companion object : NodeClientInfo {

		override val config = TomographyStackExtractNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cut")
		override val jobClass = TomographyStackExtractData::class
		override val urlFragment = "tomographyStackExtract"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyStackExtractNode(viewport, diagram, project, job as TomographyStackExtractData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyStackExtractNode?)?.job?.args
				?: JobArgs.fromNext(TomographyStackExtractArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyStackExtract.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyStackExtractNode(viewport, diagram, project, data))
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
			val args = TomographyStackExtractArgs(
				values = argValues
			)
			return Services.tomographyStackExtract.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyStackExtractData =
			Services.tomographyStackExtract.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyStackExtract.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyStackExtractArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyStackExtractArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyStackExtractArgs>().apply {
				add(TomographyStackExtractArgs::filter, tiltSeriesFilterSelect(upstreamNode))
				add(TomographyStackExtractArgs::filterCombo, tiltSeriesCombinationFilterSelect(upstreamNode))
				add(TomographyStackExtractArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = noneFilterPairMapper(
				getFilter = TomographyStackExtractArgs::filter,
				copyFilter = { pending, filter -> pending.copy(filter = filter) },
				getCombo = TomographyStackExtractArgs::filterCombo,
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
			nodeImageButton(this@TomographyStackExtractNode, className = extractPreviewThumbClass(job.galleryImageURLs), onSingleClick = {
				TomographyStackExtractView.go(viewport, project, job)
			}) {
				extractPreviewThumb(job.galleryImageURLs, job.imageURL)
			}
			div(className = "count") {
				div {
					text("${job.numSeries.displayCount()} tilt-series")
				}
				div {
					text("${job.numParticles.displayCount()} particle(s)")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyStackExtract::edit))
	}
}
