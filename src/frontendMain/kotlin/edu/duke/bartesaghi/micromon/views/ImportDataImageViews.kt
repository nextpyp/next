package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.diagram.nodes.*
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import js.getHTMLElement
import js.micromondiagrams.MicromonDiagrams


private data class ImportDataImageViewInfo(
	val path: String?,
	val fileCount: String?
)

private class ImportDataImageView(
	val project: ProjectData,
	val job: JobData,
	override val routed: Routed,
	val nodeType: MicromonDiagrams.NodeType,
	val loadInfo: suspend () -> ImportDataImageViewInfo,
	val onGo: (Widget, Viewport, ProjectData, JobData) -> Unit
) : View {

	override val elem = Div(classes = setOf("dock-page", "import-data-image"))

	override fun init(viewport: Viewport) {

		viewport.navbarElem.apply {
			navex {
				navLink("Dashboard", icon = "fas fa-tachometer-alt")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = nodeType.iconClass) {
					onGo(this, viewport, project, job)
				}
			}
		}

		val layout = viewport.requireProjectJobsLayout()
		val bar = layout.bar
		val content = layout.content.apply { addCssClass("import-data-image-content") }

		AppScope.launch {
			val info = try {
				loadInfo()
			} catch (t: Throwable) {
				content.errorMessage(t)
				return@launch
			}

			info.path?.let { path ->
				bar.div(path, classes = setOf("job-meta-info", "ellipsis"))
			}
			info.fileCount?.let { count ->
				bar.div(count, classes = setOf("job-meta-info"))
			}

			content.div(classes = setOf("import-data-image-frame")) {
				image(
					"/kv/jobs/${job.jobId}/gainCorrectedImage/${ImageSize.Large.id}",
					classes = setOf(dynamicImageClassName, "large-scale-down")
				)
					.ifNonExistentUsePlaceholder(ImageSize.Large)
			}

			content.getHTMLElement()?.revalidateDynamicImages()
		}
	}
}


fun Widget.onGoToTomographyRawData(viewport: Viewport, project: ProjectData, job: TomographyRawDataData) {
	onShow(TomographyRawDataView.path(project, job)) {
		viewport.setView(TomographyRawDataView(project, job))
	}
}

class TomographyRawDataView(override val project: ProjectData, private val job: TomographyRawDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = TomographyRawDataView,
	nodeType = TomographyRawDataNode.type,
	loadInfo = {
		val (args, display) = job.newestArgsAndDisplay()
			?: throw IllegalStateException("Job has no data")
		val pypArgs = Args.fromJson(Services.tomographyRawData.getArgs())
		val values = args.values.toArgValues(pypArgs)
		ImportDataImageViewInfo(
			path = values.dataPath,
			fileCount = "${display.numTiltSeries?.formatWithDigitGroupsSeparator() ?: "??"} file(s)"
		)
	},
	onGo = { w, v, p, j -> w.onGoToTomographyRawData(v, p, j as TomographyRawDataData) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyRawData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyRawData.get(jobId)
						viewport.setView(TomographyRawDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyRawDataData) =
			"/project/${project.owner.id}/${project.projectId}/tomographyRawData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyRawDataData) {
			routing.show(path(project, job))
			viewport.setView(TomographyRawDataView(project, job))
		}
	}
}


fun Widget.onGoToSingleParticleRawData(viewport: Viewport, project: ProjectData, job: SingleParticleRawDataData) {
	onShow(SingleParticleRawDataView.path(project, job)) {
		viewport.setView(SingleParticleRawDataView(project, job))
	}
}

class SingleParticleRawDataView(override val project: ProjectData, private val job: SingleParticleRawDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = SingleParticleRawDataView,
	nodeType = SingleParticleRawDataNode.type,
	loadInfo = {
		val (args, display) = job.newestArgsAndDisplay()
			?: throw IllegalStateException("Job has no data")
		val pypArgs = Args.fromJson(Services.singleParticleRawData.getArgs())
		val values = args.values.toArgValues(pypArgs)
		ImportDataImageViewInfo(
			path = values.dataPath,
			fileCount = "${display.numMovies?.formatWithDigitGroupsSeparator() ?: "??"} file(s)"
		)
	},
	onGo = { w, v, p, j -> w.onGoToSingleParticleRawData(v, p, j as SingleParticleRawDataData) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticleRawData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticleRawData.get(jobId)
						viewport.setView(SingleParticleRawDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleRawDataData) =
			"/project/${project.owner.id}/${project.projectId}/singleParticleRawData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleRawDataData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleRawDataView(project, job))
		}
	}
}


fun Widget.onGoToTomographyRelionData(viewport: Viewport, project: ProjectData, job: TomographyRelionDataData) {
	onShow(TomographyRelionDataView.path(project, job)) {
		viewport.setView(TomographyRelionDataView(project, job))
	}
}

class TomographyRelionDataView(override val project: ProjectData, private val job: TomographyRelionDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = TomographyRelionDataView,
	nodeType = TomographyRelionDataNode.type,
	loadInfo = {
		val (args, display) = job.newestArgsAndDisplay()
			?: throw IllegalStateException("Job has no data")
		val pypArgs = Args.fromJson(Services.tomographyRelionData.getArgs())
		val values = args.values.toArgValues(pypArgs)
		ImportDataImageViewInfo(
			path = values.importRelionPath,
			fileCount = "${display.numTiltSeries?.formatWithDigitGroupsSeparator() ?: "??"} file(s)"
		)
	},
	onGo = { w, v, p, j -> w.onGoToTomographyRelionData(v, p, j as TomographyRelionDataData) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyRelionData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyRelionData.get(jobId)
						viewport.setView(TomographyRelionDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyRelionDataData) =
			"/project/${project.owner.id}/${project.projectId}/tomographyRelionData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyRelionDataData) {
			routing.show(path(project, job))
			viewport.setView(TomographyRelionDataView(project, job))
		}
	}
}


fun Widget.onGoToSingleParticleRelionData(viewport: Viewport, project: ProjectData, job: SingleParticleRelionDataData) {
	onShow(SingleParticleRelionDataView.path(project, job)) {
		viewport.setView(SingleParticleRelionDataView(project, job))
	}
}

class SingleParticleRelionDataView(override val project: ProjectData, private val job: SingleParticleRelionDataData) : View by ImportDataImageView(
	project = project,
	job = job,
	routed = SingleParticleRelionDataView,
	nodeType = SingleParticleRelionDataNode.type,
	loadInfo = {
		val (args, display) = job.newestArgsAndDisplay()
			?: throw IllegalStateException("Job has no data")
		val pypArgs = Args.fromJson(Services.singleParticleRelionData.getArgs())
		val values = args.values.toArgValues(pypArgs)
		ImportDataImageViewInfo(
			path = values.importRelionPath,
			fileCount = "${display.numMovies?.formatWithDigitGroupsSeparator() ?: "??"} file(s)"
		)
	},
	onGo = { w, v, p, j -> w.onGoToSingleParticleRelionData(v, p, j as SingleParticleRelionDataData) }
), HasProjectJobsPanel {

	override val focusJobId get() = job.jobId

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticleRelionData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticleRelionData.get(jobId)
						viewport.setView(SingleParticleRelionDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleRelionDataData) =
			"/project/${project.owner.id}/${project.projectId}/singleParticleRelionData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleRelionDataData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleRelionDataView(project, job))
		}
	}
}
