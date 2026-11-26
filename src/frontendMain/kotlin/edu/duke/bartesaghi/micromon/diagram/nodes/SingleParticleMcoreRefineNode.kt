package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMcoreRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleMcoreRefineNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleMcoreRefineData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleMcoreRefineData

	companion object : NodeClientInfo {

		override val config = SingleParticleMcoreRefineNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-layer-group")
		override val jobClass = SingleParticleMcoreRefineData::class
		override val urlFragment = "SingleParticleMcoreRefine"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleMcoreRefineNode(viewport, diagram, project, job as SingleParticleMcoreRefineData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleMcoreRefineNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleMcoreRefineArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.singleParticleMcoreRefine.addNode(project.owner.id, project.projectId, input, args)

					callback(SingleParticleMcoreRefineNode(viewport, diagram, project, data))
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
			val args = SingleParticleMcoreRefineArgs(
				values = argValues,
				filter = null
			)
			return Services.singleParticleMcoreRefine.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleMcoreRefineData =
			Services.singleParticleMcoreRefine.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleMcoreRefine.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleMcoreRefineArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleMcoreRefineArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleMcoreRefineArgs>().apply {

				add(SingleParticleMcoreRefineArgs::filter, HiddenString())
				add(SingleParticleMcoreRefineArgs::filterCombo,
					HiddenString()
				)

				add(SingleParticleMcoreRefineArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = ArgsMapper<SingleParticleMcoreRefineArgs>(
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
			nodeImageButton(this@SingleParticleMcoreRefineNode, className = "image-button reconstruction-node", onSingleClick = {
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleMcoreRefine::edit))
	}
}
