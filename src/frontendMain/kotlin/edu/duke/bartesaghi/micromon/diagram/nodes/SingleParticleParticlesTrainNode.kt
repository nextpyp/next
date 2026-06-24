package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleParticlesTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleParticlesTrainView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleParticlesTrainNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleParticlesTrainData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleParticlesTrainData

	companion object : NodeClientInfo {

		override val config = SingleParticleParticlesTrainNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-crosshairs")
		override val jobClass = SingleParticleParticlesTrainData::class
		override val urlFragment = "singleParticleParticlesTrain"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleParticlesTrainNode(viewport, diagram, project, job as SingleParticleParticlesTrainData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleParticlesTrainNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleParticlesTrainArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleParticlesTrain.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleParticlesTrainNode(viewport, diagram, project, data))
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
			val args = SingleParticleParticlesTrainArgs(
				values = argValues,
				particlesName = null
			)
			return Services.singleParticleParticlesTrain.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleParticlesTrainData =
			Services.singleParticleParticlesTrain.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleParticlesTrain.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleParticlesTrainArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleParticlesTrainArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleParticlesTrainArgs>().apply {

				val upstreamHasParticleLists =
					upstreamNode is SingleParticlePickingNode
					|| upstreamNode is SingleParticlePreprocessingNode
				add(SingleParticleParticlesTrainArgs::particlesName,
					if (upstreamHasParticleLists) {
						SelectRemote(
							serviceManager = ParticlesServiceManager,
							function = IParticlesService::getListOptions,
							stateFunction = { "${OwnerType.Project.id}/${upstreamNode.jobId}" },
							label = "Select list of particles",
							preload = true
						)
					} else {
						HiddenString()
					}
				)

				add(SingleParticleParticlesTrainArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			// use the none filter option for the particles name in the form,
			// since the control can't handle nulls
			val mapper = ArgsMapper<SingleParticleParticlesTrainArgs>(
				toForm = { args ->
					var a = args
					if (a.particlesName == null) {
						a = a.copy(particlesName = NoneFilterOption)
					}
					a
				},
				fromForm = { args ->
					var a = args
					if (a.particlesName == NoneFilterOption) {
						a = a.copy(particlesName = null)
					}
					a
				}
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
			nodeImageButton(this@SingleParticleParticlesTrainNode, className = "image-button", onSingleClick = {
				SingleParticleParticlesTrainView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = "$dynamicImageClassName thumbnail")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleParticlesTrain::edit))
	}
}
