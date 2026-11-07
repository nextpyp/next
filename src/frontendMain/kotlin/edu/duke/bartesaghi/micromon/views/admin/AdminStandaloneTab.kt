package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.flash
import edu.duke.bartesaghi.micromon.loading
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.StandaloneData
import edu.duke.bartesaghi.micromon.services.unwrap
import io.kvision.core.Container
import io.kvision.html.*
import js.getHTMLElement


class AdminStandaloneTab(val elem: Container) {

	init {
		elem.addCssClass("tab")
		elem.addCssClass("admin-standalone")
		update()
	}

	private fun update() {

		elem.removeAll()

		AppScope.launch {

			val loading = elem.loading("Loading ...")
			val data = try {
				Services.admin.standaloneData().unwrap()
			} catch (t: Throwable) {
				elem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loading)
			}

			if (data == null) {
				elem.div("Standalone mode is not running", classes = setOf("admin-notice"))
				return@launch
			}

			elem.div(classes = setOf("tab-button-bar")) {
				button("Refresh")
					.onClick { update() }
			}

			val sheet = elem.div(classes = setOf("admin-sheet"))

			sheet.div(classes = setOf("admin-card")) {
				h3("Resources")
				for (resource in data.resources) {
					div(classes = setOf("admin-section")) {
						h4(resource.name)
						adminKv("Available", resource.available.toString())
						adminKv("Used", resource.used.toString())
						adminKv("Total", resource.total.toString())
					}
				}
				div(classes = setOf("admin-section")) {
					h4("Available GPU IDs")
					val gpuIds = data.availableGpus
						.takeIf { it.isNotEmpty() }
						?.joinToString(", ")
						?: "(none)"
					div(gpuIds)
				}
			}

			sheet.div(classes = setOf("admin-card")) {
				h3("Running Tasks")
				if (data.tasksRunning.isEmpty()) {
					div("(none)", classes = setOf("empty"))
				} else {
					for (task in data.tasksRunning) {
						div {
							link("${task.jobId} / ${task.taskId}")
								.onShowTask(task)
						}
					}
				}
			}

			sheet.div(classes = setOf("admin-card")) {
				h3("Waiting Tasks")
				if (data.tasksWaiting.isEmpty()) {
					div("(none)", classes = setOf("empty"))
				} else {
					for (task in data.tasksWaiting) {
						div {
							link("${task.jobId} / ${task.taskId}")
								.onShowTask(task)
						}
					}
				}
			}

			sheet.div(classes = setOf("admin-card")) {
				h3("Jobs")
				if (data.jobs.isEmpty()) {
					div("(none)", classes = setOf("empty"))
				} else {
					for (job in data.jobs) {
						div(classes = setOf("admin-section")) {
							h4("${job.name} (${job.standaloneId})")
							adminKv("Cluster ID", job.clusterId)
							adminKv("Owner ID", job.ownerId ?: "(none)")
							adminKv("Waiting Reason", job.waitingReason)
							adminKv("Canceled", job.canceled.toString())

							div(classes = setOf("admin-section")) {
								h5("Resources Requested")
								if (job.resources.isEmpty()) {
									div("(none)", classes = setOf("empty"))
								} else {
									for ((name, num) in job.resources) {
										adminKv(name, num.toString())
									}
								}
							}

							h5("Tasks")
							for (task in job.tasks) {
								div(classes = setOf("admin-section")) {
									id = job.ref(task).taskUid()
									h5("Task ${task.taskId}")
									adminKv("Array Element", task.arrayId?.toString() ?: "(none)")
									adminKv("Process ID", task.pid?.toString() ?: "(none)")
									adminKv("Waiting Reason", task.waitingReason ?: "(none)")
									adminKv("Finished", task.finished.toString())
									div(classes = setOf("admin-section")) {
										h5("Resources Currently Reserved")
										if (task.resources.isEmpty()) {
											div("(none)", classes = setOf("empty"))
										} else {
											for ((resource, num) in task.resources) {
												adminKv(resource, num.toString())
											}
											task.reservedGpus
												.takeIf { it.isNotEmpty() }
												?.let { gpuIds ->
													adminKv("GPU IDs", gpuIds.joinToString(", "))
												}
										}
									}
								}
							}
						}
					}
				}
			}
		}
	}

	private fun StandaloneData.TaskRef.taskUid(): String =
		"task-${jobId}-${taskId}"

	private fun Link.onShowTask(ref: StandaloneData.TaskRef) {
		onClick {
			elem.getHTMLElement()
				?.querySelector("#${ref.taskUid()}")
				?.flash()
		}
	}
}
