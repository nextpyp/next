package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionRefinementNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleRelionRefinementNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleRelionRefinementData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleRelionRefinementData

	companion object : NodeClientInfo {

		override val config = SingleParticleRelionRefinementNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cube")
		override val jobClass = SingleParticleRelionRefinementData::class
		override val urlFragment = "SingleParticleRelionRefinement"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleRelionRefinementNode(viewport, diagram, project, job as SingleParticleRelionRefinementData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleRelionRefinementNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleRelionRefinementArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleRelionRefinement.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleRelionRefinementNode(viewport, diagram, project, data))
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
			val args = SingleParticleRelionRefinementArgs(
				values = argValues
			)
			return Services.singleParticleRelionRefinement.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleRelionRefinementData =
			Services.singleParticleRelionRefinement.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleRelionRefinement.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleRelionRefinementArgs>?, enabled: Boolean, saveAndRun: Boolean = false, currentJobDir: String? = null, onDone: suspend (SingleParticleRelionRefinementArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleRelionRefinementArgs>().apply {
				add(SingleParticleRelionRefinementArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId, currentJobDir = currentJobDir))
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
			nodeImageButton(this@SingleParticleRelionRefinementNode, className = "image-button reconstruction-node", onSingleClick = {
				IntegratedRefinementView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			if (job.jobInfoString.split(":").size > 1) {
				div {
					text(job.jobInfoString.split(":")[1].replace("projections", "particles").trim())
				}
				div {
					text(job.jobInfoString.split(":")[0].trim())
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, currentJobDir = jobDir, onDone = makeEditOnDone(job.args, Services.singleParticleRelionRefinement::edit))
	}
}
