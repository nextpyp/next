package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographySvaCenterNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographySvaCenterView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographySvaCenterNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographySvaCenterData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographySvaCenterData

	companion object : NodeClientInfo {

		override val config = TomographySvaCenterNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-circle")
		override val jobClass = TomographySvaCenterData::class
		override val urlFragment = "TomographySvaCenter"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographySvaCenterNode(viewport, diagram, project, job as TomographySvaCenterData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographySvaCenterNode?)?.job?.args
				?: JobArgs.fromNext(TomographySvaArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->
				AppScope.launch {
					val data = Services.tomographySvaCenter.addNode(project.owner.id, project.projectId, input, args)
					callback(TomographySvaCenterNode(viewport, diagram, project, data))
					if (runAfterSave) {
						runProjectJob(project, data.jobId)
					}
				}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			val inputId = input ?: throw IllegalArgumentException("input required to make job for ${config.id}")
			return Services.tomographySvaCenter.addNode(project.owner.id, project.projectId, inputId, TomographySvaArgs(argValues))
		}

		override suspend fun getJob(jobId: String): TomographySvaCenterData =
			Services.tomographySvaCenter.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographySvaCenter.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographySvaArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographySvaArgs, Boolean) -> Unit) = AppScope.launch {
			val pypArgs = pypArgs.get()
			showBlockArgsForm(caption) { host ->
				val form = host.formPanel<TomographySvaArgs>().apply {
					add(TomographySvaArgs::filter, tiltSeriesFilterSelect(upstreamNode))
				add(TomographySvaArgs::filterCombo, tiltSeriesCombinationFilterSelect(upstreamNode))
					add(TomographySvaArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
				}
				val mapper = noneFilterPairMapper(
				getFilter = TomographySvaArgs::filter,
				copyFilter = { pending, filter -> pending.copy(filter = filter) },
				getCombo = TomographySvaArgs::filterCombo,
				copyCombo = { pending, filter -> pending.copy(filterCombo = filter) },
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
			nodeImageButton(this@TomographySvaCenterNode, className = "image-button", onSingleClick = {
				TomographySvaCenterView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName, width = 256)
			}
			renderSvaJobInfo(job.jobInfoString)
		}
		if (refreshImages) {
			getHTMLElement()?.revalidateDynamicImages()
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographySvaCenter::edit))
	}
}
