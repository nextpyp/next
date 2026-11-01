package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingTrainingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleDenoisingTrainingView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticleDenoisingTrainingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleDenoisingTrainingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleDenoisingTrainingData

	companion object : NodeClientInfo {

		override val config = SingleParticleDenoisingTrainingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-hand-sparkles")
		override val jobClass = SingleParticleDenoisingTrainingData::class
		override val urlFragment = "singleParticleDenoisingTraining"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleDenoisingTrainingNode(viewport, diagram, project, job as SingleParticleDenoisingTrainingData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleDenoisingTrainingNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleDenoisingTrainingArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleDenoisingTraining.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleDenoisingTrainingNode(viewport, diagram, project, data))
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
			val args = SingleParticleDenoisingTrainingArgs(
				values = argValues,
				filterTable = null,
				filterPrismpyp = null
			)
			return Services.singleParticleDenoisingTraining.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleDenoisingTrainingData =
			Services.singleParticleDenoisingTraining.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleDenoisingTraining.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleDenoisingTrainingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleDenoisingTrainingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleDenoisingTrainingArgs>().apply {
				add(SingleParticleDenoisingTrainingArgs::filterTable, tableMicrographFilterSelect(upstreamNode))
				add(SingleParticleDenoisingTrainingArgs::filterCombo, tableMicrographCombinationSelect(upstreamNode))
				add(SingleParticleDenoisingTrainingArgs::filterPrismpyp, prismPypMicrographFilterSelect(upstreamNode))
				add(SingleParticleDenoisingTrainingArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticleDenoisingTrainingArgs>(
				toForm = { args ->
					var out = args
					if (out.filterTable == null) out = out.copy(filterTable = NoneFilterOption)
					if (out.filterPrismpyp == null) out = out.copy(filterPrismpyp = NoneFilterOption)
					if (out.filterCombo == null) out = out.copy(filterCombo = NoneFilterOption)
					out
				},
				fromForm = { args ->
					var out = args
					if (out.filterTable == NoneFilterOption) out = out.copy(filterTable = null)
					if (out.filterPrismpyp == NoneFilterOption) out = out.copy(filterPrismpyp = null)
					if (out.filterCombo == NoneFilterOption) out = out.copy(filterCombo = null)
					out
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
			nodeImageButton(this@SingleParticleDenoisingTrainingNode, className = "image-button reconstruction-node", onSingleClick = {
				SingleParticleDenoisingTrainingView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleDenoisingTraining::edit))
	}
}
