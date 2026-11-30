package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.gainReference
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyMergeDataView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.html.*
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class TomographyMergeDataNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyMergeDataData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyMergeDataData

	companion object : NodeClientInfo {

		override val config = TomographyMergeDataNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "far fa-chart-bar")
		override val jobClass = TomographyMergeDataData::class
		override val urlFragment = "tomographyMergeData"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyMergeDataNode(viewport, diagram, project, job as TomographyMergeDataData)

		override suspend fun createImportBlock(
			viewport: Viewport,
			diagram: Diagram,
			project: ProjectData,
		): Node {
			val job = Services.tomographyMergeData.import(
				project.owner.id,
				project.projectId,
				TomographyMergeDataArgs(sources = emptyList(), values = "")
			)
			return makeNode(viewport, diagram, project, job)
		}

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			AppScope.launch {
				val copiedArgs = (copyFrom as? TomographyMergeDataNode)?.job?.args?.newest()?.args
				val node = if (copiedArgs != null) {
					val job = Services.tomographyMergeData.import(project.owner.id, project.projectId, copiedArgs)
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

		override suspend fun getJob(jobId: String): TomographyMergeDataData =
			Services.tomographyMergeData.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyMergeData.getArgs())
		}

		private fun form(
			caption: String,
			args: JobArgs<TomographyMergeDataArgs>?,
			enabled: Boolean,
			project: ProjectData,
			saveAndRun: Boolean = true, onDone: suspend (TomographyMergeDataArgs, Boolean) -> Unit
		) = AppScope.launch {

			val pypArgs = pypArgs.get()
			val gainReferenceArg = pypArgs.gainReference
			val projectState = "${project.owner.id},${project.projectId}"

			showBlockArgsForm(caption) { host ->

			val mergeSourcesInput = MergeSourcesInput(
				projectState = projectState,
				initial = args?.newest()?.args?.sources ?: emptyList(),
				fetchOptions = { search, initial, state, filters ->
					Services.tomographyMergeData.mergeSourceOptions(search, initial, state, filters)
				},
				encode = { it.encode() },
				decode = { TomographyMergeDataSource.decode(it) },
				primaryCountNoun = "tilt-series"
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

			val form = host.formPanel<TomographyMergeDataFormArgs>().apply {
				add(
					TomographyMergeDataFormArgs::values,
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
				JobArgs.fromNext(TomographyMergeDataFormArgs(it.values))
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
						onDone(TomographyMergeDataArgs(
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
			nodeImageButton(this@TomographyMergeDataNode, className = "image-button", onSingleClick = {
				TomographyMergeDataView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numTiltSeries.formatWithDigitGroupsSeparator()} tilt-series")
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
		form(job.numberedName, job.args, enabled, project, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyMergeData::edit))
	}
}
