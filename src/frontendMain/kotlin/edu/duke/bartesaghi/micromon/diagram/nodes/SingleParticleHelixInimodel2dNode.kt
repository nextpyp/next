package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleHelixInimodel2dNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleHelixInimodel2dNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleHelixInimodel2dData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleHelixInimodel2dData

	companion object : NodeClientInfo {

		override val config = SingleParticleHelixInimodel2dNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-dna")
		override val jobClass = SingleParticleHelixInimodel2dData::class
		override val urlFragment = "singleParticleHelixInimodel2d"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleHelixInimodel2dNode(viewport, diagram, project, job as SingleParticleHelixInimodel2dData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleHelixInimodel2dNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleHelixInimodel2dArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleHelixInimodel2d.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleHelixInimodel2dNode(viewport, diagram, project, data))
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
			val args = SingleParticleHelixInimodel2dArgs(
				values = argValues
			)
			return Services.singleParticleHelixInimodel2d.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleHelixInimodel2dData =
			Services.singleParticleHelixInimodel2d.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleHelixInimodel2d.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleHelixInimodel2dArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleHelixInimodel2dArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleHelixInimodel2dArgs>().apply {
				add(SingleParticleHelixInimodel2dArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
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
			nodeImageButton(this@SingleParticleHelixInimodel2dNode, className = "image-button reconstruction-node", onSingleClick = {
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleHelixInimodel2d::edit))
	}
}
