package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleDenoisingView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticleDenoisingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleDenoisingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleDenoisingData

	companion object : NodeClientInfo {

		override val config = SingleParticleDenoisingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "far fa-chart-bar") // TODO: pick an icon
		override val jobClass = SingleParticleDenoisingData::class
		override val urlFragment = "singleParticleDenoising"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleDenoisingNode(viewport, diagram, project, job as SingleParticleDenoisingData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleDenoisingNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleDenoisingArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleDenoising.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleDenoisingNode(viewport, diagram, project, data))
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
			val args = SingleParticleDenoisingArgs(
				values = argValues,
				filterTable = null,
				filterPrismpyp = null
			)
			return Services.singleParticleDenoising.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleDenoisingData =
			Services.singleParticleDenoising.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleDenoising.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleDenoisingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleDenoisingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleDenoisingArgs>().apply {
				add(SingleParticleDenoisingArgs::filterTable, tableMicrographFilterSelect(upstreamNode))
				add(SingleParticleDenoisingArgs::filterCombo, tableMicrographCombinationSelect(upstreamNode))
				add(SingleParticleDenoisingArgs::filterPrismpyp, prismPypMicrographFilterSelect(upstreamNode))
				add(SingleParticleDenoisingArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticleDenoisingArgs>(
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
			nodeImageButton(this@SingleParticleDenoisingNode, className = "image-button", onSingleClick = {
				SingleParticleDenoisingView.go(viewport, project, job)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleDenoising::edit))
	}
}
