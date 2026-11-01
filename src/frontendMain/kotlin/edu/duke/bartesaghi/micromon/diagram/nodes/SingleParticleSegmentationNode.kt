package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.nodes.SingleParticleSegmentationNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleSegmentationView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticleSegmentationNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleSegmentationData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleSegmentationData

	companion object : NodeClientInfo {

		override val config = SingleParticleSegmentationNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-draw-polygon")
		override val jobClass = SingleParticleSegmentationData::class
		override val urlFragment = "singleParticleSegmentation"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleSegmentationNode(viewport, diagram, project, job as SingleParticleSegmentationData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleSegmentationNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleSegmentationArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleSegmentation.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleSegmentationNode(viewport, diagram, project, data))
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
			val args = SingleParticleSegmentationArgs(
				values = argValues,
				filterTable = null,
				filterPrismpyp = null
			)
			return Services.singleParticleSegmentation.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleSegmentationData =
			Services.singleParticleSegmentation.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleSegmentation.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleSegmentationArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleSegmentationArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleSegmentationArgs>().apply {
				add(SingleParticleSegmentationArgs::filterTable, tableMicrographFilterSelect(upstreamNode))
				add(SingleParticleSegmentationArgs::filterCombo, tableMicrographCombinationSelect(upstreamNode))
				add(SingleParticleSegmentationArgs::filterPrismpyp, prismPypMicrographFilterSelect(upstreamNode))
				add(SingleParticleSegmentationArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticleSegmentationArgs>(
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
			nodeImageButton(this@SingleParticleSegmentationNode, className = "image-button", onSingleClick = {
				SingleParticleSegmentationView.go(viewport, project, job)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleSegmentation::edit))
	}
}
