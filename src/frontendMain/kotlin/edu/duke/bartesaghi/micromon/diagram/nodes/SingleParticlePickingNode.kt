package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePickingNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticlePickingView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticlePickingNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticlePickingData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticlePickingData

	companion object : NodeClientInfo {

		override val config = SingleParticlePickingNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-crosshairs")
		override val jobClass = SingleParticlePickingData::class
		override val urlFragment = "singleParticlePicking"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticlePickingNode(viewport, diagram, project, job as SingleParticlePickingData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticlePickingNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticlePickingArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticlePicking.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticlePickingNode(viewport, diagram, project, data))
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
			val args = SingleParticlePickingArgs(
				values = argValues,
				filterTable = null,
				filterPrismpyp = null
			)
			return Services.singleParticlePicking.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticlePickingData =
			Services.singleParticlePicking.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticlePicking.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticlePickingArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticlePickingArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticlePickingArgs>().apply {
				add(SingleParticlePickingArgs::filterTable, tableMicrographFilterSelect(upstreamNode))
				add(SingleParticlePickingArgs::filterCombo, tableMicrographCombinationSelect(upstreamNode))
				add(SingleParticlePickingArgs::filterPrismpyp, prismPypMicrographFilterSelect(upstreamNode))
				add(SingleParticlePickingArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticlePickingArgs>(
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
			nodeImageButton(this@SingleParticlePickingNode, className = "image-button", onSingleClick = {
				SingleParticlePickingView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numParticles.formatWithDigitGroupsSeparator()} particle(s)")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticlePicking::edit))
	}
}
