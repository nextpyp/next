package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographyMergeParticlesNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyMergeParticlesView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.html.*
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class TomographyMergeParticlesNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyMergeParticlesData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyMergeParticlesData

	companion object : NodeClientInfo {

		override val config = TomographyMergeParticlesNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "far fa-chart-bar")
		override val jobClass = TomographyMergeParticlesData::class
		override val urlFragment = "tomographyMergeParticles"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyMergeParticlesNode(viewport, diagram, project, job as TomographyMergeParticlesData)

		override suspend fun createImportBlock(
			viewport: Viewport,
			diagram: Diagram,
			project: ProjectData,
		): Node {
			val job = Services.tomographyMergeParticles.import(
				project.owner.id,
				project.projectId,
				TomographyMergeParticlesArgs(sources = emptyList(), values = "")
			)
			return makeNode(viewport, diagram, project, job)
		}

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			AppScope.launch {
				val copiedArgs = (copyFrom as? TomographyMergeParticlesNode)?.job?.args?.newest()?.args
				val node = if (copiedArgs != null) {
					val job = Services.tomographyMergeParticles.import(project.owner.id, project.projectId, copiedArgs)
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

		override suspend fun getJob(jobId: String): TomographyMergeParticlesData =
			Services.tomographyMergeParticles.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyMergeParticles.getArgs())
		}

		private fun form(
			caption: String,
			args: JobArgs<TomographyMergeParticlesArgs>?,
			enabled: Boolean,
			project: ProjectData,
			saveAndRun: Boolean = true, onDone: suspend (TomographyMergeParticlesArgs, Boolean) -> Unit
		) = AppScope.launch {

			val pypArgs = pypArgs.get()
			val projectState = "${project.owner.id},${project.projectId}"

			showBlockArgsForm(caption) { host ->

			val mergeSourcesInput = MergeSourcesInput(
				projectState = projectState,
				initial = args?.newest()?.args?.sources ?: emptyList(),
				fetchOptions = { search, initial, state, filters ->
					Services.tomographyMergeParticles.mergeSourceOptions(search, initial, state, filters)
				},
				encode = { it.encode() },
				decode = { TomographyMergeParticlesSource.decode(it) },
				primaryCountNoun = "tilt-series",
				blockSearchNoun = "particle blocks",
				includeSessionsScope = false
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

			val form = host.formPanel<TomographyMergeParticlesFormArgs>().apply {
				add(
					TomographyMergeParticlesFormArgs::values,
					ArgsForm(
						pypArgs,
						emptyList(),
						enabled,
						config.configId,
						extraTabs = listOf(sourcesTab)
					)
				)
			}

			val formArgs = args?.newest()?.args?.let {
				JobArgs.fromNext(TomographyMergeParticlesFormArgs(it.values))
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
						Toast.error("Select at least one source to import.")
					} else {
						onDone(TomographyMergeParticlesArgs(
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
			nodeImageButton(this@TomographyMergeParticlesNode, className = "image-button", onSingleClick = {
				TomographyMergeParticlesView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
			}
			div(className = "count") {
				div {
					text("${job.numTiltSeries.formatWithDigitGroupsSeparator()} tilt-series")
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
		form(job.numberedName, job.args, enabled, project, saveAndRun = true, makeEditOnDone(job.args, Services.tomographyMergeParticles::edit))
	}
}
