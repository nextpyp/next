package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyRelionClass3dNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.IntegratedRefinementView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.form.formPanel
import io.kvision.form.select.SelectRemote
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyRelionClass3dNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyRelionClass3dData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyRelionClass3dData

	companion object : NodeClientInfo {

		override val config = TomographyRelionClass3dNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cubes")
		override val jobClass = TomographyRelionClass3dData::class
		override val urlFragment = "TomographyRelionClass3d"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyRelionClass3dNode(viewport, diagram, project, job as TomographyRelionClass3dData)

		override suspend fun showUseDataForm(viewport: Viewport, diagram: Diagram, project: ProjectData, outNode: Node, input: CommonJobData.DataId, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyRelionClass3dNode?)?.job?.args
				?: JobArgs.fromNext(TomographyRelionClass3dArgs(newArgValues(project, input), null))
			form(config.name, outNode, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->

				AppScope.launch {
					val data = Services.tomographyRelionClass3d.addNode(project.owner.id, project.projectId, input, args)

					callback(TomographyRelionClass3dNode(viewport, diagram, project, data))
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
			val args = TomographyRelionClass3dArgs(
				values = argValues,
				filter = null
			)
			return Services.tomographyRelionClass3d.addNode(project.owner.id, project.projectId, input, args)
		}

		override suspend fun getJob(jobId: String): TomographyRelionClass3dData =
			Services.tomographyRelionClass3d.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyRelionClass3d.getArgs())
		}

		private fun form(caption: String, upstreamNode: Node, args: JobArgs<TomographyRelionClass3dArgs>?, enabled: Boolean, saveAndRun: Boolean = false, currentJobDir: String? = null, onDone: suspend (TomographyRelionClass3dArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographyRelionClass3dArgs>().apply {

				val upstreamIsPreprocessing =
					upstreamNode is TomographyPreprocessingNode
					|| upstreamNode is TomographyImportDataNode
					|| upstreamNode is TomographySessionDataNode
					|| upstreamNode is TomographyPurePreprocessingNode
					|| upstreamNode is TomographyDenoisingEvalNode
					|| upstreamNode.savedPickingTiltSeriesFilters()
				add(TomographyRelionClass3dArgs::filter,
					if (upstreamIsPreprocessing) {
						SelectRemote(
							serviceManager = BlocksServiceManager,
							function = IBlocksService::filterOptions,
							stateFunction = { "${upstreamNode.jobId},ALL" },
							label = "Filter tilt-series",
							preload = true
						).openMenuOnBody()
					} else {
						HiddenString()
					}
				)
				add(TomographyRelionClass3dArgs::filterCombo, HiddenString())

				add(TomographyRelionClass3dArgs::values, RelionReference.install(
					ArgsForm(pypArgs, listOf(upstreamNode), enabled, config.configId, currentJobDir = currentJobDir),
					pypArgs,
					upstreamNode
				))
			}

			val mapper = ArgsMapper<TomographyRelionClass3dArgs>(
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
			nodeImageButton(this@TomographyRelionClass3dNode, className = "image-button reconstruction-node", onSingleClick = {
				IntegratedRefinementView.go(viewport, project, job)
			}) {
				img(job.imageURL, className = dynamicImageClassName)
			}
			if (job.jobInfoString.split(":").size > 1) {
				div {
					text(job.jobInfoString.split(":")[1].replace("projections", "particles").trim())
				}
				div {
					text(job.jobInfoString.split(":")[0].trim())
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
		form(job.numberedName, getUpstreamNodeOrThrow(), job.args, enabled, saveAndRun = true, currentJobDir = jobDir, onDone = makeEditOnDone(job.args, Services.tomographyRelionClass3d::edit))
	}
}
