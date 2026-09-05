package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionCtfRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleRelionCtfRefineNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleRelionCtfRefineData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleRelionCtfRefineData

	companion object : NodeClientInfo {

		override val config = SingleParticleRelionCtfRefineNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-adjust")
		override val jobClass = SingleParticleRelionCtfRefineData::class
		override val urlFragment = "SingleParticleRelionCtfRefine"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleRelionCtfRefineNode(viewport, diagram, project, job as SingleParticleRelionCtfRefineData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleRelionCtfRefineNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleRelionCtfRefineArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleRelionCtfRefine.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleRelionCtfRefineNode(viewport, diagram, project, data))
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
			val args = SingleParticleRelionCtfRefineArgs(
				values = argValues
			)
			return Services.singleParticleRelionCtfRefine.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleRelionCtfRefineData =
			Services.singleParticleRelionCtfRefine.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleRelionCtfRefine.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleRelionCtfRefineArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleRelionCtfRefineArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleRelionCtfRefineArgs>().apply {
				add(SingleParticleRelionCtfRefineArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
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
			nodeImageButton(this@SingleParticleRelionCtfRefineNode, className = "image-button", onSingleClick = {
				BlockPaths.go(project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			if (job.jobInfoString.isNotBlank()) {
				div {
					text(job.jobInfoString)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleRelionCtfRefine::edit))
	}
}
