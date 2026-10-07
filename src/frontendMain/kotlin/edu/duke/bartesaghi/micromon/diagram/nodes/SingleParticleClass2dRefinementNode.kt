package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass2dRefinementNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleClass2dView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class SingleParticleClass2dRefinementNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleClass2dRefinementData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleClass2dRefinementData

	companion object : NodeClientInfo {

		override val config = SingleParticleClass2dRefinementNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-layer-group")
		override val jobClass = SingleParticleClass2dRefinementData::class
		override val urlFragment = "singleParticleClass2dRefinement"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleClass2dRefinementNode(viewport, diagram, project, job as SingleParticleClass2dRefinementData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleClass2dRefinementNode?)?.job?.args
				?: JobArgs.fromNext(SingleParticleClass2dRefinementArgs(newArgValues(project, input), null, null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleClass2dRefinement.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleClass2dRefinementNode(viewport, diagram, project, data))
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
			val args = SingleParticleClass2dRefinementArgs(
				values = argValues,
				filterTable = null,
				filterPrismpyp = null
			)
			return Services.singleParticleClass2dRefinement.addNode(project.owner.id, project.projectId, input, args)
		}

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleClass2dRefinement.getArgs())
		}

		override suspend fun getJob(jobId: String): SingleParticleClass2dRefinementData =
			Services.singleParticleClass2dRefinement.get(jobId)

		fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleClass2dRefinementArgs>?, enabled: Boolean, saveAndRun: Boolean = false, currentJobDir: String? = null, onDone: suspend (SingleParticleClass2dRefinementArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<SingleParticleClass2dRefinementArgs>().apply {

				val (tableFilter, prismpypFilter) = spaMicrographFilterControls(upstreamNode)
				add(SingleParticleClass2dRefinementArgs::filterTable, tableFilter)
				add(SingleParticleClass2dRefinementArgs::filterPrismpyp, prismpypFilter)

				add(SingleParticleClass2dRefinementArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId, currentJobDir = currentJobDir))
			}
			form.layoutMicrographFiltersOnOneRow()

			// use the none filter option for the dropdowns, since the control can't handle nulls
			val mapper = ArgsMapper<SingleParticleClass2dRefinementArgs>(
				toForm = { a ->
					var out = a
					if (a.filterTable == null) out = out.copy(filterTable = NoneFilterOption)
					if (a.filterPrismpyp == null) out = out.copy(filterPrismpyp = NoneFilterOption)
					out
				},
				fromForm = { a ->
					var out = a
					if (a.filterTable == NoneFilterOption) out = out.copy(filterTable = null)
					if (a.filterPrismpyp == NoneFilterOption) out = out.copy(filterPrismpyp = null)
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
			nodeImageButton(this@SingleParticleClass2dRefinementNode, className = "image-button reconstruction-node class2d-thumb", onSingleClick = {
				SingleParticleClass2dView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numClasses.formatWithDigitGroupsSeparator()} class(es)")
				}
				div {
					text("${job.numParticles.displayCount()} extracted particle(s)")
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, currentJobDir = jobDir, onDone = makeEditOnDone(job.args, Services.singleParticleClass2dRefinement::edit))
	}
}
