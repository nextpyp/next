package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyMcoreRefineNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyMcoreRefineData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyMcoreRefineData

	companion object : NodeClientInfo {

		override val config = TomographyMcoreRefineNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-layer-group")
		override val jobClass = TomographyMcoreRefineData::class
		override val urlFragment = "TomographyMcoreRefine"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyMcoreRefineNode(viewport, diagram, project, job as TomographyMcoreRefineData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyMcoreRefineNode?)?.job?.args
				?: JobArgs.fromNext(TomographyMcoreRefineArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyMcoreRefine.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyMcoreRefineNode(viewport, diagram, project, data))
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
			val args = TomographyMcoreRefineArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyMcoreRefine.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyMcoreRefineData =
			Services.tomographyMcoreRefine.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyMcoreRefine.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyMcoreRefineArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographyMcoreRefineArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyMcoreRefineArgs>().apply {

				add(TomographyMcoreRefineArgs::filter, HiddenString())
				add(TomographyMcoreRefineArgs::filterCombo,
					HiddenString()
				)

				add(TomographyMcoreRefineArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<TomographyMcoreRefineArgs>(
				toForm = { args ->
					var a = args
					if (a.filter == null) {
						a = a.copy(filter = NoneFilterOption)
					}
					if (a.filterCombo == null) {
						a = a.copy(filterCombo = NoneFilterOption)
					}
					a
				},
				fromForm = { args ->
					var a = args
					if (a.filter == NoneFilterOption) {
						a = a.copy(filter = null)
					}
					if (a.filterCombo == NoneFilterOption) {
						a = a.copy(filterCombo = null)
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
			nodeImageButton(this@TomographyMcoreRefineNode, className = "image-button reconstruction-node", onSingleClick = {
				IntegratedRefinementView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			if (job.jobInfoString.split(":").size > 1) {
				div {
					text(job.jobInfoString.split(":")[1])
				}
				div {
					text(job.jobInfoString.split(":")[0])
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyMcoreRefine::edit))
	}
}
