package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.LogView
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.onGo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.html.*
import kotlin.js.Date


class AdminJobsTab(
	val elem: Container,
	val adminInfo: AdminInfo
) {

	init {
		elem.addCssClass("tab")
		elem.addCssClass("admin-jobs")
		update()
	}

	private fun update() {

		elem.removeAll()

		AppScope.launch {

			// load the jobs data
			val loading = elem.loading("Loading ...")
			val jobs = try {
				Services.admin.jobs()
			} catch (t: Throwable) {
				elem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loading)
			}

			elem.div(classes = setOf("tab-button-bar")) {
				button("Refresh")
					.onClick { update() }
			}

			elem.div(classes = setOf("admin-sheet")) {
				if (jobs.projectRuns.isEmpty()) {
					div("(none)", classes = setOf("empty"))
				} else {
					for (projectRun in jobs.projectRuns) {
						showProjectRun(this, projectRun)
					}
				}
			}
		}
	}

	private fun showProjectRun(elem: Container, projectRun: ProjectRunAdminData) {

		val clusterJobs = projectRun.clusterJobs.associateBy { it.clusterJobId }

		elem.div(classes = setOf("admin-card")) {
			div(classes = setOf("admin-card-head")) {
				h3("Project Run")
				adminStatus(projectRun.data.status)
			}
			adminKv("User Id", projectRun.userId)
			adminKv("User Name", projectRun.userName)
			adminKv("Project Id", projectRun.projectId)
			adminKv("Project Name") {
				link("${projectRun.projectName}").onGo("/project/${projectRun.userId}/${projectRun.projectId}")
			}
			adminKv("Run Id", projectRun.data.runId.toString())
			adminKv("Started at", Date(projectRun.data.timestamp).toLocaleString())
			if (projectRun.data.jobs.isEmpty()) {
				div("(no jobs)", classes = setOf("empty"))
			} else {
				for (jobRun in projectRun.data.jobs) {
					showJobRun(this, jobRun, clusterJobs)
				}
			}
		}
	}

	private fun showJobRun(elem: Container, jobRun: JobRunData, clusterJobs: Map<String,ClusterJobAdminData>) {

		elem.div(classes = setOf("admin-section")) {
			div(classes = setOf("admin-card-head")) {
				h4("Job")
				adminStatus(jobRun.status)
			}
			adminKv("Job Id", jobRun.jobId)
			if (jobRun.clusterJobs.isEmpty()) {
				div("(no cluster jobs)", classes = setOf("empty"))
			} else {
				for (clusterJob in jobRun.clusterJobs) {
					showClusterJob(this, clusterJob, clusterJobs.getValue(clusterJob.clusterJobId))
				}
			}
		}
	}

	private fun showClusterJob(elem: Container, clusterJob: ClusterJobData, clusterJobAdmin: ClusterJobAdminData) {

		elem.div(classes = setOf("admin-section")) {
			div(classes = setOf("admin-card-head")) {
				h5("Cluster Job")
				adminStatus(clusterJob.status)
			}
			adminKv("Cluster Job Id", clusterJob.clusterJobId)
			adminKv("Web Name", clusterJob.webName ?: "(none)")
			adminKv("Cluster Name", clusterJob.clusterName ?: "(none)")
			adminKv("Array Info", clusterJob.arraySummary())
			adminKv(
				"${adminInfo.clusterMode} Id",
				clusterJobAdmin.clusterId?.toString() ?: "(no id available, cluster job not launched)"
			)
			div("Launch command", classes = setOf("admin-kicker"))
			add(clusterJobAdmin.launchResult?.command
				?.let { LogView.fromText(it) }
				?: Span("(none)", classes = setOf("empty"))
			)
			div("Launch console output", classes = setOf("admin-kicker"))
			add(clusterJobAdmin.launchResult?.out
				?.let { LogView.fromText(it) }
				?: Span("(none)", classes = setOf("empty"))
			)
			h5("History")
			if (clusterJobAdmin.history.isEmpty()) {
				div("(no history)", classes = setOf("empty"))
			} else {
				for (historyEntry in clusterJobAdmin.history) {
					div(
						"${historyEntry.status} at ${Date(historyEntry.timestamp).toLocaleString()}",
						classes = setOf("admin-history")
					)
				}
			}
		}
	}

	private fun ClusterJobData.arraySummary(): String {

		val arrayInfo = arrayInfo
			?: return "(none)"

		return "Started ${arrayInfo.started}, Finished ${arrayInfo.ended}, of Total: ${arrayInfo.size}"
	}
}
