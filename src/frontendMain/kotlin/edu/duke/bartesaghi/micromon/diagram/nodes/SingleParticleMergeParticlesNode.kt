package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.SingleParticleMergeParticlesNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleMergeParticlesView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.html.*
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.formPanel


class SingleParticleMergeParticlesNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleMergeParticlesData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleMergeParticlesData

	companion object : NodeClientInfo {

		override val config = SingleParticleMergeParticlesNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "far fa-chart-bar")
		override val jobClass = SingleParticleMergeParticlesData::class
		override val urlFragment = "singleParticleMergeParticles"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleMergeParticlesNode(viewport, diagram, project, job as SingleParticleMergeParticlesData)

		override suspend fun createImportBlock(
			viewport: Viewport,
			diagram: Diagram,
			project: ProjectData,
		): Node {
			val job = Services.singleParticleMergeParticles.import(
				project.owner.id,
				project.projectId,
				SingleParticleMergeParticlesArgs(sources = emptyList(), values = "")
			)
			return makeNode(viewport, diagram, project, job)
		}

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			AppScope.launch {
				val copiedArgs = (copyFrom as? SingleParticleMergeParticlesNode)?.job?.args?.newest()?.args
				val node = if (copiedArgs != null) {
					val job = Services.singleParticleMergeParticles.import(project.owner.id, project.projectId, copiedArgs)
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

		override suspend fun getJob(jobId: String): SingleParticleMergeParticlesData =
			Services.singleParticleMergeParticles.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleMergeParticles.getArgs())
		}

		private fun form(
			caption: String,
			args: JobArgs<SingleParticleMergeParticlesArgs>?,
			enabled: Boolean,
			project: ProjectData,
			saveAndRun: Boolean = true, onDone: suspend (SingleParticleMergeParticlesArgs, Boolean) -> Unit
		) = AppScope.launch {

			val pypArgs = pypArgs.get()
			val projectState = "${project.owner.id},${project.projectId}"

			showBlockArgsForm(caption) { host ->

			val mergeSourcesInput = MergeSourcesInput(
				projectState = projectState,
				initial = args?.newest()?.args?.sources ?: emptyList(),
				fetchOptions = { search, initial, state, filters ->
					Services.singleParticleMergeParticles.mergeSourceOptions(search, initial, state, filters)
				},
				encode = { it.encode() },
				decode = { SingleParticleMergeParticlesSource.decode(it) },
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

			val form = host.formPanel<SingleParticleMergeParticlesFormArgs>().apply {
				add(
					SingleParticleMergeParticlesFormArgs::values,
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
				JobArgs.fromNext(SingleParticleMergeParticlesFormArgs(it.values))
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
						onDone(SingleParticleMergeParticlesArgs(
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
			nodeImageButton(this@SingleParticleMergeParticlesNode, className = "image-button", onSingleClick = {
				SingleParticleMergeParticlesView.go(viewport, project, job)
			}) {
				img(job.imageUrl, className = dynamicImageClassName)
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
		form(job.numberedName, job.args, enabled, project, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleMergeParticles::edit))
	}
}
