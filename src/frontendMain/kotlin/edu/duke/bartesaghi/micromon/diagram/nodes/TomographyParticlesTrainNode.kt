package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyParticlesTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyParticlesTrainView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyParticlesTrainNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyParticlesTrainData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyParticlesTrainData

	companion object : NodeClientInfo {

		override val config = TomographyParticlesTrainNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-crosshairs")
		override val jobClass = TomographyParticlesTrainData::class
		override val urlFragment = "tomographyParticlesTrain"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyParticlesTrainNode(viewport, diagram, project, job as TomographyParticlesTrainData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyParticlesTrainNode?)?.job?.args
				?: JobArgs.fromNext(TomographyParticlesTrainArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.tomographyParticlesTrain.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(TomographyParticlesTrainNode(viewport, diagram, project, data))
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
			val args = TomographyParticlesTrainArgs(
				values = argValues,
				particlesName = null
			)
			return Services.tomographyParticlesTrain.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyParticlesTrainData =
			Services.tomographyParticlesTrain.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyParticlesTrain.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyParticlesTrainArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyParticlesTrainArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyParticlesTrainArgs>().apply {

				val upstreamIsCombinedPreprocessing =
					upstreamNode is TomographyPreprocessingNode
					|| upstreamNode is TomographyImportDataNode
					|| upstreamNode is TomographySessionDataNode
					|| upstreamNode is TomographyRelionDataNode
				add(TomographyParticlesTrainArgs::particlesName,
					if (upstreamIsCombinedPreprocessing) {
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

				add(TomographyParticlesTrainArgs::values, ArgsForm(
					pypArgs,
					listOf(upstreamNode),
					enabled,
					config.configId,
					excludeArgFullIds = buildSet {
						if (upstreamNode is TomographyMiloEvalNode) {
							pypArgs.arg("detect_nn3d", "milo_classes")?.fullId?.let { add(it) }
						}
					}
				))
			}

			// use the none filter option for the particles name in the form,
			// since the control can't handle nulls
			val mapper = ArgsMapper<TomographyParticlesTrainArgs>(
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
			nodeImageButton(this@TomographyParticlesTrainNode, className = "image-button", onSingleClick = {
				// TODO: view
				TomographyParticlesTrainView.go(viewport, project, job)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyParticlesTrain::edit))
	}
}
