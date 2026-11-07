package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixToolboxNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleHelixToolboxNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleHelixToolboxData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleHelixToolboxData

	companion object : NodeClientInfo {

		override val config = SingleParticleHelixToolboxNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-sync")
		override val jobClass = SingleParticleHelixToolboxData::class
		override val urlFragment = "helixToolbox"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleHelixToolboxNode(viewport, diagram, project, job as SingleParticleHelixToolboxData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleHelixToolboxNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleHelixToolboxArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleHelixToolbox.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleHelixToolboxNode(viewport, diagram, project, data))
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
			val args = SingleParticleHelixToolboxArgs(
				values = argValues
			)
			return Services.singleParticleHelixToolbox.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleHelixToolboxData =
			Services.singleParticleHelixToolbox.get(jobId)


		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleHelixToolbox.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleHelixToolboxArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleHelixToolboxArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleHelixToolboxArgs> {
				add(SingleParticleHelixToolboxArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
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
			nodeImageButton(this@SingleParticleHelixToolboxNode, className = "image-button reconstruction-node", onSingleClick = {
				IntegratedRefinementView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			if (job.mapSize.isNotBlank()) {
				div { text(job.mapSize) }
			}
			if (job.helicalSymmetry.isNotBlank()) {
				div { text(job.helicalSymmetry) }
			}
			if (job.mapSize.isBlank() && job.helicalSymmetry.isBlank()) {
				div { text("Map") }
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleHelixToolbox::edit))
	}
}
