package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleDenoisingEvalView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticleDenoisingEvalNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleDenoisingEvalData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleDenoisingEvalData

	companion object : NodeClientInfo {

		override val config = SingleParticleDenoisingEvalNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-hand-sparkles")
		override val jobClass = SingleParticleDenoisingEvalData::class
		override val urlFragment = "singleParticleDenoisingEval"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleDenoisingEvalNode(viewport, diagram, project, job as SingleParticleDenoisingEvalData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleDenoisingEvalNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleDenoisingEvalArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleDenoisingEval.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleDenoisingEvalNode(viewport, diagram, project, data))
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
			val args = SingleParticleDenoisingEvalArgs(
				values = argValues,
				filterTable = null,
				filterPrismpyp = null
			)
			return Services.singleParticleDenoisingEval.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleDenoisingEvalData =
			Services.singleParticleDenoisingEval.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleDenoisingEval.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleDenoisingEvalArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleDenoisingEvalArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleDenoisingEvalArgs>().apply {
				add(SingleParticleDenoisingEvalArgs::filterTable, tableMicrographFilterSelect(upstreamNode))
				add(SingleParticleDenoisingEvalArgs::filterCombo, tableMicrographCombinationSelect(upstreamNode))
				add(SingleParticleDenoisingEvalArgs::filterPrismpyp, prismPypMicrographFilterSelect(upstreamNode))
				add(SingleParticleDenoisingEvalArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticleDenoisingEvalArgs>(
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
			nodeImageButton(this@SingleParticleDenoisingEvalNode, className = "image-button", onSingleClick = {
				SingleParticleDenoisingEvalView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numMicrographs.formatWithDigitGroupsSeparator()} micrograph(s)")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleDenoisingEval::edit))
	}
}
