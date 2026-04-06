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
import edu.duke.bartesaghi.micromon.services.PreprocessingFilterType
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleClass2dView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import io.kvision.modal.Modal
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
			form(config.name, outNode, defaultArgs, true) { args ->

				// save the node to the server
				AppScope.launch {
					val data = Services.singleParticleClass2dRefinement.addNode(project.owner.id, project.projectId, input, args)

					// send the node back to the diagram
					callback(SingleParticleClass2dRefinementNode(viewport, diagram, project, data))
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

		fun form(caption: String, upstreamNode: Node, args: JobArgs<SingleParticleClass2dRefinementArgs>?, enabled: Boolean, onDone: (SingleParticleClass2dRefinementArgs) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			val win = Modal(
				caption = caption,
				escape = true,
				closeButton = true,
				classes = setOf("dashboard-popup", "args-form-popup", "max-height-dialog")
			)

			val form = win.formPanel<SingleParticleClass2dRefinementArgs>().apply {

				val upstreamIsPreprocessing =
					upstreamNode is SingleParticlePreprocessingNode
					|| upstreamNode is SingleParticleImportDataNode
					|| upstreamNode is SingleParticleSessionDataNode

				if (upstreamIsPreprocessing) {
					add(SingleParticleClass2dRefinementArgs::filterTable,
						SelectRemote(
							serviceManager = BlocksServiceManager,
							function = IBlocksService::filterOptions,
							stateFunction = { "${upstreamNode.jobId},${PreprocessingFilterType.TABLE.name}" },
							label = "Filter micrographs (Table)",
							preload = true
						)
					)
					add(SingleParticleClass2dRefinementArgs::filterPrismpyp,
						SelectRemote(
							serviceManager = BlocksServiceManager,
							function = IBlocksService::filterOptions,
							stateFunction = { "${upstreamNode.jobId},${PreprocessingFilterType.PRISMPYP.name}" },
							label = "Filter micrographs (prismPYP)",
							preload = true
						)
					)
				} else {
					add(SingleParticleClass2dRefinementArgs::filterTable, HiddenString())
					add(SingleParticleClass2dRefinementArgs::filterPrismpyp, HiddenString())
				}

				add(SingleParticleClass2dRefinementArgs::values, ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId))
			}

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
				win.addSaveResetButtons(form, args, mapper, onDone)
			}
			win.show()
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {

		content {
			button(className = "image-button reconstruction-node", onClick = {
				SingleParticleClass2dView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numMicrographs.formatWithDigitGroupsSeparator()} micrograph(s)")
				}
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled) { newArgs ->

			// save the edits if needed
			val diff = job.args.diff(newArgs)
			if (diff.shouldSave) {
				AppScope.launch {
					baseJob = Services.singleParticleClass2dRefinement.edit(baseJob.jobId, diff.newNextArgs(newArgs))
					edited()
				}
			}
		}
	}
}
