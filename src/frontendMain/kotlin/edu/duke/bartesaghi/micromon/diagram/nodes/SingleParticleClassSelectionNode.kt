package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleClassSelectionView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleClassSelectionNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleClassSelectionData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleClassSelectionData

	companion object : NodeClientInfo {

		override val config = SingleParticleClassSelectionNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-check-square")
		override val jobClass = SingleParticleClassSelectionData::class
		override val urlFragment = "singleParticleClassSelection"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleClassSelectionNode(viewport, diagram, project, job as SingleParticleClassSelectionData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleClassSelectionNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleClassSelectionArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleClassSelection.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleClassSelectionNode(viewport, diagram, project, data))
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
			val args = SingleParticleClassSelectionArgs(
				values = argValues
			)
			return Services.singleParticleClassSelection.addNode(project.owner.id, project.projectId, input, args)
		}

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleClassSelection.getArgs())
		}

		override suspend fun getJob(jobId: String): SingleParticleClassSelectionData =
			Services.singleParticleClassSelection.get(jobId)

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleClassSelectionArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleClassSelectionArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleClassSelectionArgs> {
				add(SingleParticleClassSelectionArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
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

		content {
			nodeImageButton(this@SingleParticleClassSelectionNode, className = "image-button reconstruction-node", onSingleClick = {
				SingleParticleClassSelectionView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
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

		if (refreshImages) {
			getHTMLElement()?.revalidateDynamicImages()
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleClassSelection::edit))
	}
}

private fun SingleParticleClassSelectionData.selectedClassLabel(): String {
	val selected = selectedClassNums
	return when {
		selected.isEmpty() -> "No classes selected"
		selected.size == 1 -> "Class ${selected.first()} selected"
		else -> "Classes ${selected.joinToString(", ")} selected"
	}
}
