package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.Tomography3DAVGNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.Viewport
import edu.duke.bartesaghi.micromon.views.Tomography3DAVGView
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class Tomography3DAVGNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: Tomography3DAVGData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as Tomography3DAVGData

	companion object : NodeClientInfo {

		override val config = Tomography3DAVGNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-globe") // TODO: pick an icon
		override val jobClass = Tomography3DAVGData::class
		override val urlFragment = "Tomography3DAVG"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			Tomography3DAVGNode(viewport, diagram, project, job as Tomography3DAVGData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as Tomography3DAVGNode?)?.job?.args
				?: JobArgs.fromNext(Tomography3DAVGArgs(newArgValues(project, input)))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.tomography3DAVG.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(Tomography3DAVGNode(viewport, diagram, project, data))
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
			val args = Tomography3DAVGArgs(
				values = argValues
			)
			return Services.tomography3DAVG.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): Tomography3DAVGData =
			Services.tomography3DAVG.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomography3DAVG.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<Tomography3DAVGArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (Tomography3DAVGArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<Tomography3DAVGArgs>().apply {
				add(Tomography3DAVGArgs::filter, tiltSeriesFilterSelect(upstreamNode))
				add(Tomography3DAVGArgs::filterCombo, tiltSeriesCombinationFilterSelect(upstreamNode))
				add(Tomography3DAVGArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

			val mapper = noneFilterPairMapper(
				getFilter = Tomography3DAVGArgs::filter,
				copyFilter = { pending, filter -> pending.copy(filter = filter) },
				getCombo = Tomography3DAVGArgs::filterCombo,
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
			nodeImageButton(this@Tomography3DAVGNode, className = "image-button", onSingleClick = {
				// TODO: make a view
				Tomography3DAVGView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName, width = 256)
			}
			if (job.jobInfoString.split(":").size > 1) {
				div {
					text(job.jobInfoString.split(":")[1])
				}
				div {
					text(job.jobInfoString.split(":")[0])
				}
			} else if (job.jobInfoString.isNotBlank()) {
				div {
					text(job.jobInfoString)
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomography3DAVG::edit))
	}
}
