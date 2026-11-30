package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.gainReference
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleMergeDataView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.html.*
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticleMergeDataNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleMergeDataData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleMergeDataData

	companion object : NodeClientInfo {

		override val config = SingleParticleMergeDataNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "far fa-chart-bar")
		override val jobClass = SingleParticleMergeDataData::class
		override val urlFragment = "singleParticleMergeData"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleMergeDataNode(viewport, diagram, project, job as SingleParticleMergeDataData)

		override suspend fun createImportBlock(
			viewport: Viewport,
			diagram: Diagram,
			project: ProjectData,
		): Node {
			val job = Services.singleParticleMergeData.import(
				project.owner.id,
				project.projectId,
				SingleParticleMergeDataArgs(sources = emptyList(), values = "")
			)
			return makeNode(viewport, diagram, project, job)
		}

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			AppScope.launch {
				val copiedArgs = (copyFrom as? SingleParticleMergeDataNode)?.job?.args?.newest()?.args
				val node = if (copiedArgs != null) {
					val job = Services.singleParticleMergeData.import(project.owner.id, project.projectId, copiedArgs)
					makeNode(viewport, diagram, project, job)
				} else {
					createImportBlock(viewport, diagram, project)
				}
				callback(node)
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			throw Error("workflows unsupported for merge imports, need a mechanism to ask for the sources")
		}

		override suspend fun getJob(jobId: String): SingleParticleMergeDataData =
			Services.singleParticleMergeData.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleMergeData.getArgs())
		}

		private fun form(
			caption: String,
			args: JobArgs<SingleParticleMergeDataArgs>?,
			enabled: Boolean,
			project: ProjectData,
			saveAndRun: Boolean = true, onDone: suspend (SingleParticleMergeDataArgs, Boolean) -> Unit
		) = AppScope.launch {

			val pypArgs = pypArgs.get()
			val gainReferenceArg = pypArgs.gainReference
			val projectState = "${project.owner.id},${project.projectId}"

			showBlockArgsForm(caption) { host ->

			val mergeSourcesInput = MergeSourcesInput(
				projectState = projectState,
				initial = args?.newest()?.args?.sources ?: emptyList(),
				fetchOptions = { search, initial, state, filters ->
					Services.singleParticleMergeData.mergeSourceOptions(search, initial, state, filters)
				},
				encode = { it.encode() },
				decode = { SingleParticleMergeDataSource.decode(it) }
			).apply {
				this.enabled = enabled
			}

			val sourcesTab = ArgsForm.ExtraTab(
				"Sources",
				ArgsForm.ExtraTab.Position.Before,
				classes = setOf("merge-sources-tab")
			) {
				add(mergeSourcesInput)
			}

			val form = host.formPanel<SingleParticleMergeDataFormArgs>().apply {
				add(
					SingleParticleMergeDataFormArgs::values,
					ArgsForm(
						pypArgs,
						emptyList(),
						enabled,
						config.configId,
						extraTabs = listOf(sourcesTab),
						excludeArgFullIds = buildSet {
							gainReferenceArg?.let { add(it.fullId) }
						}
					)
				)
			}

			val formArgs = args?.newest()?.args?.let {
				JobArgs.fromNext(SingleParticleMergeDataFormArgs(it.values))
			}

			form.init(formArgs)
			if (enabled) {
				host.addSaveResetButtons(
					form,
					formArgs,
					saveAndRun = saveAndRun,
					extraValid = { mergeSourcesInput.isValid },
					validityWatchers = listOf { update -> mergeSourcesInput.onChange = update }
				) { formValues, runAfterSave ->
					if (mergeSourcesInput.value.isEmpty()) {
						Toast.error("Select at least one source to merge.")
					} else {
						onDone(SingleParticleMergeDataArgs(
							sources = mergeSourcesInput.value,
							values = formValues.values
						), runAfterSave)
					}
				}
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {

		content {
			nodeImageButton(this@SingleParticleMergeDataNode, className = "image-button", onSingleClick = {
				SingleParticleMergeDataView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numMicrographs.formatWithDigitGroupsSeparator()} micrograph(s)")
				}
				div {
					// "From nextPYP" imports are particle-free by design, so a zero here is not a failure
					if (job.numParticles > 0) {
						text("${job.numParticles.formatWithDigitGroupsSeparator()} particle(s)")
					} else {
						text("particles not imported")
					}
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
		form(job.numberedName, job.args, enabled, project, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleMergeData::edit))
	}
}
