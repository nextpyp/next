package edu.duke.bartesaghi.micromon.diagram.nodes

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.forms.*
import edu.duke.bartesaghi.micromon.diagram.Diagram
import edu.duke.bartesaghi.micromon.dynamicImageClassName
import edu.duke.bartesaghi.micromon.nodes.TomographySessionDataNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.revalidateDynamicImages
import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.views.TomographySessionDataView
import edu.duke.bartesaghi.micromon.views.Viewport
import js.micromondiagrams.MicromonDiagrams
import js.micromondiagrams.nodeType
import io.kvision.form.FormType
import io.kvision.form.select.SelectRemote


class TomographySessionDataNode(
	viewport: Viewport,
	diagram: Diagram,
	project: ProjectData,
	job: TomographySessionDataData
) : Node(viewport, diagram, type, config, project, job) {

	val job get() = baseJob as TomographySessionDataData

	companion object : NodeClientInfo {

		override val config = TomographySessionDataNodeConfig
		override val type = MicromonDiagrams.nodeType(config, "fas fa-cubes")
		override val jobClass = TomographySessionDataData::class
		override val urlFragment = "tomographySessionData"

		override fun makeNode(viewport: Viewport, diagram: Diagram, project: ProjectData, job: JobData) =
			TomographySessionDataNode(viewport, diagram, project, job as TomographySessionDataData)

		override fun showImportForm(viewport: Viewport, diagram: Diagram, project: ProjectData, copyFrom: Node?, callback: (Node) -> Unit) {
			AppScope.launch {
			showBlockArgsForm(config.name) { host ->

			val sessionSelect = SelectRemote(
				serviceManager = SessionsServiceManager,
				function = ISessionsService::sessionOptions,
				stateFunction = { TomographySessionData.ID },
				label = "Session"
			)

			// NOTE: add the fields before the buttons, the buttons listen to the fields that exist then
			val form = host.formPanel<TomographySessionDataArgs>(type = FormType.HORIZONTAL) {
				add(TomographySessionDataArgs::sessionId, sessionSelect)
				add(TomographySessionDataArgs::values, HiddenString(""))
			}

			host.addSaveResetButtons(
				form,
				null,
				saveAndRun = true,
				// NOTE: don't call form.getData() here: without a session, it throws MissingFieldException
				extraValid = { !sessionSelect.value.isNullOrBlank() },
			) { args, runAfterSave ->
				AppScope.launch {
					val job = Services.tomographySessionData.import(project.owner.id, project.projectId, args.sessionId)
					callback(TomographySessionDataNode(viewport, diagram, project, job))
					if (runAfterSave) {
						runProjectJob(project, job.jobId)
					}
				}
			}
			}
			}
		}

		override suspend fun makeJob(project: ProjectData, argValues: ArgValuesToml, input: CommonJobData.DataId?): JobData {
			throw Error("workflows unsupported for Session imports, need a mechanism to ask for the session id")
			//Services.tomographySessionData.import(project.owner.id, project.projectId, sessionId)
			// TODO: would also have to apply the given argValues, which means changing the service call too?
		}

		override suspend fun getJob(jobId: String): TomographySessionDataData =
			Services.tomographySessionData.get(jobId)

		override val pypArgs = ServerVal {
			Args.fromJson(Services.tomographySessionData.getArgs())
		}

		private fun form(caption: String, args: JobArgs<TomographySessionDataArgs>?, enabled: Boolean, saveAndRun: Boolean = false, onDone: suspend (TomographySessionDataArgs, Boolean) -> Unit) = AppScope.launch {

			val pypArgs = pypArgs.get()

			showBlockArgsForm(caption) { host ->

			val form = host.formPanel<TomographySessionDataArgs>(type = FormType.HORIZONTAL).apply {

				add(TomographySessionDataArgs::sessionId, SelectRemote(
					serviceManager = SessionsServiceManager,
					function = ISessionsService::sessionOptions,
					stateFunction = { TomographySessionData.ID },
					label = "Session"
				))

				val sessionId = args?.newest()?.args?.sessionId

				add(TomographySessionDataArgs::values, ArgsForm(pypArgs, emptyList(), enabled, config.configId))
			}

			form.init(args)
			if (enabled) {
				host.addSaveResetButtons(form, args, saveAndRun = saveAndRun, onDone = onDone)
			}
			}
		}
	}

	init {
		render()
	}

	override fun renderContent(refreshImages: Boolean) {

		content {
			nodeImageButton(this@TomographySessionDataNode, className = "image-button", onSingleClick = {
				TomographySessionDataView.go(viewport, project, job)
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
		form(job.numberedName, job.args, enabled, saveAndRun = true, makeEditOnDone(job.args, Services.tomographySessionData::edit))
	}
}
