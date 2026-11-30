package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRawDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.dataPath
import edu.duke.bartesaghi.micromon.pyp.dataPathMdoc
import edu.duke.bartesaghi.micromon.pyp.gainReference
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.SingleParticleRawDataView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.toast.Toast
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import js.getHTMLElement


class SingleParticleRawDataNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: SingleParticleRawDataData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as SingleParticleRawDataData

	companion object : NodeClientInfo {

		override val config = SingleParticleRawDataNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-layer-group")
		override val jobClass = SingleParticleRawDataData::class
		override val urlFragment = "singleParticleRawData"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			SingleParticleRawDataNode(viewport, diagram, project, job as SingleParticleRawDataData)

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as SingleParticleRawDataNode?)?.job?.args
			form(config.name, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->
				AppScope.launch {

					// import the data
					val job = Services.singleParticleRawData.import(project.owner.id, project.projectId, args)

					callback(SingleParticleRawDataNode(viewport, diagram, project, job))
					if (runAfterSave) {
						runProjectJob(project, job.jobId)
					}
				}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			val args = SingleParticleRawDataArgs(
				values = argValues
			)
			return Services.singleParticleRawData.import(project.owner.id, project.projectId, args)
		}

		override suspend fun getJob(jobId: String): SingleParticleRawDataData =
			Services.singleParticleRawData.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.singleParticleRawData.getArgs())
		}

		private fun form(caption: String, args: JobArgs<SingleParticleRawDataArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (SingleParticleRawDataArgs, Boolean) -> Unit) = launchBlockParametersForm {

			val pypArgs = pypArgs.get()
			val gainReferenceArg = pypArgs.gainReference
			val dataPathMdocArg = pypArgs.dataPathMdoc
			val initialArgValues = args?.newest()?.args?.values?.toArgValues(pypArgs)

			showBlockArgsForm(caption) { host ->

			val dataPathsInput = DataPathsInput.fromDataPathAndGain(
				initialArgValues?.dataPath,
				initialArgValues?.gainReference,
				initialArgValues?.dataPathMdoc,
				showMdoc = dataPathMdocArg != null,
				gainRequired = gainReferenceArg?.required == true,
				mdocRequired = dataPathMdocArg?.required == true,
			).apply {
				this.enabled = enabled
			}

			// the session form's "From mdoc files" panel, atop the Microscope tab
			val mdocScope = SessionMdocScope(pypArgs, enabled = enabled, tomography = false)

			val sourcesTab = ArgsForm.ExtraTab(
				"Sources",
				ArgsForm.ExtraTab.Position.Before,
				classes = setOf("data-paths-tab")
			) {
				add(dataPathsInput)
			}

			val form = host.formPanel<SingleParticleRawDataArgs> {
				add(
					SingleParticleRawDataArgs::values,
					ArgsForm(
						pypArgs,
						emptyList(),
						enabled,
						config.configId,
						extraTabs = listOf(sourcesTab),
						groupTabExtras = listOf(mdocScope.scopeTabExtra),
						excludeArgFullIds = buildSet {
							add(pypArgs.dataPath.fullId)
							gainReferenceArg?.let { add(it.fullId) }
							dataPathMdocArg?.let { add(it.fullId) }
						}
					)
				)
			}

			form.init(args)
			val argsForm = form.form.fields.values.filterIsInstance<ArgsForm>().single()
			mdocScope.attach(argsForm)

			// Mirror the Sources tab paths into the (hidden) data-path args so that
			// adding/editing/removing a path is treated like any other parameter change:
			// the block is flagged modified, autosave triggers, and Run/Save enable.
			dataPathsInput.onChange = {
				argsForm.updateExternalArgValues { values ->
					dataPathsInput.value.applyToArgValues(values, pypArgs)
				}
			}

			if (enabled) {
				host.addSaveResetButtons(
					form,
					args,
					saveAndRun = saveAndRun,
					extraValid = { dataPathsInput.isValid },
					validityWatchers = listOf { update ->
						wireSourcesTabValidation(argsForm, sourcesTab, dataPathsInput, update)
					},
				) { formValues, runAfterSave ->
					if (dataPathsInput.value.isEmpty()) {
						Toast.error("Add at least one path or wildcard pattern.")
					} else {
						val argValues = formValues.values.toArgValues(pypArgs)
						dataPathsInput.value.applyToArgValues(argValues, pypArgs)
						onDone(SingleParticleRawDataArgs(values = argValues.toToml()), runAfterSave)
					}
				}
			} else {
				wireSourcesTabValidation(argsForm, sourcesTab, dataPathsInput)
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {
		AppScope.launch {

			// get the job data, if any
			val (args, display) = job.newestArgsAndDisplay()
				?: return@launch content {
					errorMessage("Job has no data")
				}

			val pypArgs = pypArgs.get()
			val values = args.values.toArgValues(pypArgs)

			content {

				// show an image
				div {
					nodeImageButton(this@SingleParticleRawDataNode, className = "image-button", onSingleClick = {
						SingleParticleRawDataView.go(viewport, project, job)
					}) {
						img(job.imageUrl, className = dynamicImageClassName)
					}
				}

				// show some of the args in the UI
				div {
					val path = values.dataPath
					if (path != null) {
						div(className = "ellipsis") {
							text(path)
						}
						div(className = "count") {
							text("${display.numMovies?.formatWithDigitGroupsSeparator() ?: "??"} file(s)")
						}
					} else {
						span(className = "empty") {
							text("(no files chosen)")
						}
					}
				}
			}

			if (refreshImages) {
				getHTMLElement()?.revalidateDynamicImages()
			}
		}
	}

	override fun onRunInit() {
		job.args.run()
	}

	override fun onEdit(enabled: Boolean) {
		form(job.numberedName, job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.singleParticleRawData::edit))
	}
}
