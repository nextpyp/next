package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.BlockPaths
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticlePrismPypNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticlePrismPypNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticlePrismPypData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticlePrismPypData

	companion object : NodeClientInfo {

		override val config = SingleParticlePrismPypNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-gem")
		override val jobClass = SingleParticlePrismPypData::class
		override val urlFragment = "singleParticlePrismPyp"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticlePrismPypNode(viewport, diagram, project, job as SingleParticlePrismPypData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticlePrismPypNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticlePrismPypArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticlePrismPyp.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticlePrismPypNode(viewport, diagram, project, data))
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
			val args = SingleParticlePrismPypArgs(
				values = argValues,
				filterTable = null
			)
			return Services.singleParticlePrismPyp.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticlePrismPypData =
			Services.singleParticlePrismPyp.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticlePrismPyp.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticlePrismPypArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticlePrismPypArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticlePrismPypArgs>().apply {
				add(SingleParticlePrismPypArgs::filterTable, tableMicrographFilterSelect(upstreamNode))
				add(SingleParticlePrismPypArgs::filterCombo, tableMicrographCombinationSelect(upstreamNode))
				add(SingleParticlePrismPypArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = noneFilterPairMapper(
				getFilter = SingleParticlePrismPypArgs::filterTable,
				copyFilter = { args, filter -> args.copy(filterTable = filter) },
				getCombo = SingleParticlePrismPypArgs::filterCombo,
				copyCombo = { args, filter -> args.copy(filterCombo = filter) },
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
			nodeImageButton(this@SingleParticlePrismPypNode, className = "image-button", onSingleClick = {
				BlockPaths.go(project, job)
			}) {
				img(job.imageUrl, className = "$dynamicImageClassName thumbnail")
			}
			div(className = "count") {
				div {
					text("${displayMicrographCount().formatWithDigitGroupsSeparator()} micrograph(s)")
				}
			}
		}

		if (refreshImages) {
			getHTMLElement()?.revalidateDynamicImages()
		}
	}

	private fun displayMicrographCount(): Long {
		if (job.numMicrographs > 0L) {
			return job.numMicrographs
		}
		return getUpstreamNodes().firstOrNull()?.let { upstream ->
			(upstream.baseJob.asDynamic().numMicrographs as? Number)?.toLong()
		} ?: 0L
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticlePrismPyp::edit))
	}
}
