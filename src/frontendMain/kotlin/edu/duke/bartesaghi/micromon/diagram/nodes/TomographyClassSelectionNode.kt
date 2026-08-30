package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.TomographyClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyClassSelectionView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyClassSelectionNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyClassSelectionData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyClassSelectionData

	companion object : NodeClientInfo {

		override val config = TomographyClassSelectionNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-check-square")
		override val jobClass = TomographyClassSelectionData::class
		override val urlFragment = "tomographyClassSelection"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyClassSelectionNode(viewport, diagram, project, job as TomographyClassSelectionData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyClassSelectionNode?)?.job?.args
				?: JobArgs.fromNext(TomographyClassSelectionArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyClassSelection.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyClassSelectionNode(viewport, diagram, project, data))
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
			val args = TomographyClassSelectionArgs(
				values = argValues
			)
			return Services.tomographyClassSelection.addNode(project.owner.id, project.projectId, input, args)
		}

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyClassSelection.getArgs())
		}

		override suspend fun getJob(jobId: String): TomographyClassSelectionData =
			Services.tomographyClassSelection.get(jobId)

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyClassSelectionArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyClassSelectionArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyClassSelectionArgs> {
				add(TomographyClassSelectionArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			form.init(args)
			if (enabled) {
				host.addSaveResetButtons(form, args, saveAndRun = saveAndRun, onDone = onDone)
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {
		// Intentionally skip revalidateDynamicImages(). The thumbs share 3DAVG class
		// URLs with the gallery; cache-busting them blanks those four tiles.

		content {
			nodeImageButton(this@TomographyClassSelectionNode, className = "image-button reconstruction-node class-selection-thumb", onSingleClick = {
				TomographyClassSelectionView.go(viewport, project, job)
			}) {
				div(className = "class-selection-thumb-grid") {
					val urls = job.galleryImageURLs.ifEmpty {
						listOf(job.imageURL)
					}
					for (url in urls.take(4)) {
						img(url, className = dynamicImageClassName)
					}
				}
			}
			div(className = "count") {
				div {
					text(job.selectedClassLabel())
				}
				div {
					text("${job.numParticles.formatWithDigitGroupsSeparator()} particle(s) selected")
				}
			}
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyClassSelection::edit))
	}
}

private fun TomographyClassSelectionData.selectedClassLabel(): String {
	val n = selectedClassNums.size
	return when (n) {
		0 -> "No classes selected"
		1 -> "1 class selected"
		else -> "$n classes selected"
	}
}
