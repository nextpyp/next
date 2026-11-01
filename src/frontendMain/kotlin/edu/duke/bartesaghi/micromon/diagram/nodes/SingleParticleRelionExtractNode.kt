package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.displayCount
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionExtractNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleRelionExtractView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleRelionExtractNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleRelionExtractData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleRelionExtractData

	companion object : NodeClientInfo {

		override val config = SingleParticleRelionExtractNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cut")
		override val jobClass = SingleParticleRelionExtractData::class
		override val urlFragment = "singleParticleRelionExtract"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleRelionExtractNode(viewport, diagram, project, job as SingleParticleRelionExtractData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleRelionExtractNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleRelionExtractArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleRelionExtract.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleRelionExtractNode(viewport, diagram, project, data))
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
			val args = SingleParticleRelionExtractArgs(
				values = argValues
			)
			return Services.singleParticleRelionExtract.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleRelionExtractData =
			Services.singleParticleRelionExtract.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleRelionExtract.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleRelionExtractArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleRelionExtractArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleRelionExtractArgs>().apply {
				val filterSource = spaMicrographFilterSourceNode(upstreamNode)
				add(
					SingleParticleRelionExtractArgs::filterTable,
					if (filterSource != null) {
						idFilterSelect(filterSource, "Filter micrographs")
					} else {
						HiddenString()
					}
				)
				add(SingleParticleRelionExtractArgs::filterCombo, HiddenString())
				add(SingleParticleRelionExtractArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticleRelionExtractArgs>(
				toForm = { pending ->
					var out = pending
					if (out.filterTable == null) out = out.copy(filterTable = NoneFilterOption)
					if (out.filterCombo == null) out = out.copy(filterCombo = NoneFilterOption)
					out
				},
				fromForm = { pending ->
					var out = pending
					if (out.filterTable == NoneFilterOption) out = out.copy(filterTable = null)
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
			nodeImageButton(this@SingleParticleRelionExtractNode, className = "image-button reconstruction-node", onSingleClick = {
				SingleParticleRelionExtractView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			div(className = "count") {
				text("${job.numParticles.displayCount()} extracted particle(s)")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleRelionExtract::edit))
	}
}
