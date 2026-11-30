package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.nodes.TomographyRawDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.MicromonArgs
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.dataPath
import edu.duke.bartesaghi.micromon.pyp.dataPathMdoc
import edu.duke.bartesaghi.micromon.pyp.dedupeFlatTomlKeys
import edu.duke.bartesaghi.micromon.pyp.gainReference
import edu.duke.bartesaghi.micromon.pyp.movieMdocPrefix
import edu.duke.bartesaghi.micromon.pyp.movieMdocPrefixSep
import edu.duke.bartesaghi.micromon.pyp.movieNoFrames
import edu.duke.bartesaghi.micromon.pyp.moviePattern
import edu.duke.bartesaghi.micromon.pyp.movieSource
import edu.duke.bartesaghi.micromon.pyp.movieTiltScheme
import edu.duke.bartesaghi.micromon.pyp.scopeDoseRate
import edu.duke.bartesaghi.micromon.pyp.scopePixel
import edu.duke.bartesaghi.micromon.pyp.scopeTiltAxis
import edu.duke.bartesaghi.micromon.pyp.scopeVoltage
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographyRawDataView
import edu.duke.bartesaghi.micromon.views.Viewport
import io.kvision.toast.Toast
import js.getHTMLElement
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType


class TomographyRawDataNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographyRawDataData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographyRawDataData

	companion object : NodeClientInfo {

		override val config = TomographyRawDataNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cubes")
		override val jobClass = TomographyRawDataData::class
		override val urlFragment = "tomographyRawData"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographyRawDataNode(viewport, diagram, project, job as TomographyRawDataData)

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			val defaultArgs = (copyFrom as TomographyRawDataNode?)?.job?.args
			form(config.name, defaultArgs, true, saveAndRun = true) { args, runAfterSave ->
				AppScope.launch {

					// import the data
					val job = Services.tomographyRawData.import(project.owner.id, project.projectId, args)

					callback(TomographyRawDataNode(viewport, diagram, project, job))
					if (runAfterSave) {
						runProjectJob(project, job.jobId)
					}
				}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			val args = TomographyRawDataArgs(
				values = argValues
			)
			return Services.tomographyRawData.import(project.owner.id, project.projectId, args)
		}

		override suspend fun getJob(jobId: String): TomographyRawDataData =
			Services.tomographyRawData.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographyRawData.getArgs())
		}

		private fun form(
			caption: String,
			args: JobArgs<TomographyRawDataArgs>?,
			enabled: Boolean,
			saveAndRun: Boolean = false,
			downstreamNodes: List<Node> = emptyList(),
			onDone: suspend (TomographyRawDataArgs, Boolean) -> Unit,
		) = launchBlockParametersForm {

			val baseArgs = pypArgs.get()
			// Guard against older backends that appended movie grouping args twice.
			val pypArgs = Args(
				baseArgs.blocks,
				baseArgs.groups,
				baseArgs.args.distinctBy { it.fullId }
			)
			val gainReferenceArg = pypArgs.gainReference
			val dataPathMdocArg = pypArgs.dataPathMdoc
			val initialArgValues = args?.newest()?.args?.values
				?.dedupeFlatTomlKeys()
				?.toArgValues(pypArgs)

			// Legacy projects stored movie.no_frames on preprocess; seed Grouping from there
			// when import still has the default.
			val downstreamSeed = movieGroupingSeedFromDownstream(downstreamNodes, pypArgs)
			val seedFromDownstream = initialArgValues?.movieNoFrames != true && downstreamSeed != null
			val groupingSeed = if (seedFromDownstream) downstreamSeed else null

			showBlockArgsForm(caption) { host ->

			val dataPathsInput = DataPathsInput.fromDataPathAndGain(
				initialArgValues?.dataPath,
				initialArgValues?.gainReference,
				initialArgValues?.dataPathMdoc,
				fileTypeLabel = "tilt-series",
				showMdoc = dataPathMdocArg != null,
				gainRequired = gainReferenceArg?.required == true,
				mdocRequired = dataPathMdocArg?.required == true,
			).apply {
				this.enabled = enabled
			}

			val groupingInput = MovieGroupingInput(
				initialNoFrames = groupingSeed?.noFrames ?: (initialArgValues?.movieNoFrames == true),
				initialSource = groupingSeed?.source ?: initialArgValues?.movieSource ?: "pattern",
				initialPattern = groupingSeed?.pattern ?: initialArgValues?.moviePattern ?: "TILTSERIES_SCANORD_ANGLE.tif",
				initialScopePixel = initialArgValues?.scopePixel?.v,
				initialScopeVoltage = initialArgValues?.scopeVoltage,
				initialScopeTiltAxis = initialArgValues?.scopeTiltAxis,
				initialScopeDose = initialArgValues?.scopeDoseRate,
				initialMdocPrefix = groupingSeed?.mdocPrefix ?: (initialArgValues?.movieMdocPrefix == true),
				initialMdocPrefixSep = groupingSeed?.mdocPrefixSep ?: initialArgValues?.movieMdocPrefixSep ?: "_",
				initialTiltScheme = groupingSeed?.tiltScheme ?: initialArgValues?.movieTiltScheme ?: ""
			).apply {
				this.enabled = enabled
				dataPathsProvider = { dataPathsInput.value }
			}

			val scopeBanner = MdocScopeBanner(enabled = enabled).apply {
				setCurrentValues(
					initialArgValues?.scopePixel?.v,
					initialArgValues?.scopeVoltage,
					initialArgValues?.scopeTiltAxis,
					initialArgValues?.scopeDoseRate
				)
			}

			val sourcesTab = ArgsForm.ExtraTab(
				"Sources",
				ArgsForm.ExtraTab.Position.Before,
				classes = setOf("data-paths-tab")
			) {
				add(dataPathsInput)
			}

			val groupingTab = ArgsForm.ExtraTab(
				"Grouping",
				ArgsForm.ExtraTab.Position.Before,
				classes = setOf("movie-grouping-tab")
			) {
				add(groupingInput)
			}

			val scopeTabExtra = ArgsForm.GroupTabExtra(
				"scope",
				ArgsForm.GroupTabExtra.Position.Before,
				classes = setOf("mdoc-scope-banner-host")
			) {
				add(scopeBanner)
			}

			val form = host.formPanel<TomographyRawDataArgs> {
				add(
					TomographyRawDataArgs::values,
					ArgsForm(
						pypArgs,
						emptyList(),
						enabled,
						config.configId,
						extraTabs = listOf(sourcesTab, groupingTab),
						groupTabExtras = listOf(scopeTabExtra),
						excludeArgFullIds = buildSet {
							add(pypArgs.dataPath.fullId)
							gainReferenceArg?.let { add(it.fullId) }
							dataPathMdocArg?.let { add(it.fullId) }
							pypArgs.movieNoFrames?.let { add(it.fullId) }
							pypArgs.movieSource?.let { add(it.fullId) }
							pypArgs.moviePattern?.let { add(it.fullId) }
							MicromonArgs.movieGroupingArgs.forEach { add(it.fullId) }
						}
					)
				)
			}

			form.init(args)
			val argsForm = form.form.fields.values.filterIsInstance<ArgsForm>().single()

			if (seedFromDownstream) {
				// Persist the seeded grouping into the form values so Save/Run writes them on import.
				argsForm.updateExternalArgValues { values ->
					groupingInput.applyToArgValues(values, pypArgs)
				}
				Toast.info("Loaded \"No movie frames\" from the connected preprocess block. Save this import to keep it in sync.")
			}

			fun syncScopeBanner() {
				val state = groupingInput.mdocPreviewSnapshot()
				scopeBanner.setPreviewState(
					hasMdocPaths = state.hasMdocPaths,
					loading = state.loading,
					error = state.error,
					preview = state.preview,
				)
			}

			fun applyScope(apply: MdocScopeApply) {
				argsForm.updateExternalArgValues { values ->
					apply.pixel?.let { values[pypArgs.scopePixel] = it }
					apply.voltage?.let { values[pypArgs.scopeVoltage] = it }
					apply.tiltAxis?.let { axis -> pypArgs.scopeTiltAxis?.let { values[it] = axis } }
					apply.dose?.let { values[pypArgs.scopeDoseRate] = it }
				}
				argsForm.refreshControlValues()
				groupingInput.applyScopeFields(apply)
				scopeBanner.applyScopeFields(apply)
			}

			// Mirror the Sources tab paths into the (hidden) data-path args so that
			// adding/editing/removing a path is treated like any other parameter change:
			// the block is flagged modified, autosave triggers, and Run/Save enable.
			dataPathsInput.onChange = {
				argsForm.updateExternalArgValues { values ->
					dataPathsInput.value.applyToArgValues(values, pypArgs)
				}
				groupingInput.refreshFromSources()
			}

			groupingInput.onChange = {
				argsForm.updateExternalArgValues { values ->
					groupingInput.applyToArgValues(values, pypArgs)
				}
			}

			groupingInput.onApplyScope = { apply ->
				applyScope(apply)
			}
			scopeBanner.onApplyScope = { apply ->
				applyScope(apply)
			}
			groupingInput.onMdocPreviewStateChange = {
				syncScopeBanner()
			}

			// Run stays off while the sources would import no tilt-series (the Grouping tab turns red)
			groupingTab.hasMissingRequired = { groupingInput.groupingProblem() != null }
			// a Run problem, not an extraValid one, so autosave keeps saving a pattern being fixed
			argsForm.extraProblems = { listOfNotNull(groupingInput.groupingProblem()) }
			val groupingWatchers = ArrayList<() -> Unit>()
			groupingInput.onGroupingStateChange = {
				argsForm.refreshParameterTabValidationStyles()
				groupingWatchers.forEach { it() }
			}

			groupingInput.refreshFromSources()
			syncScopeBanner()

			if (enabled) {
				host.addSaveResetButtons(
					form,
					args,
					saveAndRun = saveAndRun,
					extraValid = { dataPathsInput.isValid },
					validityWatchers = listOf(
						{ update ->
							wireSourcesTabValidation(argsForm, sourcesTab, dataPathsInput, update)
						},
						{ update -> groupingWatchers.add(update) },
					),
				) { formValues, runAfterSave ->
					if (dataPathsInput.value.isEmpty()) {
						Toast.error("Add at least one path or wildcard pattern.")
					} else {
						val argValues = formValues.values.dedupeFlatTomlKeys().toArgValues(pypArgs)
						dataPathsInput.value.applyToArgValues(argValues, pypArgs)
						groupingInput.applyToArgValues(argValues, pypArgs)
						onDone(TomographyRawDataArgs(values = argValues.toToml()), runAfterSave)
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
					nodeImageButton(this@TomographyRawDataNode, className = "image-button", onSingleClick = {
						TomographyRawDataView.go(viewport, project, job)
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
							val series = display.numTiltSeries?.formatWithDigitGroupsSeparator() ?: "??"
							val files = display.numFiles?.formatWithDigitGroupsSeparator()
							text(
								if (files != null) {
									"$series tilt-series ($files files)"
								} else {
									"$series tilt-series"
								}
							)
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
		form(
			job.numberedName,
			job.args,
			enabled,
			saveAndRun = true,
			downstreamNodes = getDownstreamNodesIteratively(),
			onDone = makeEditOnDone(job.args, Services.tomographyRawData::edit),
		)
	}
}
