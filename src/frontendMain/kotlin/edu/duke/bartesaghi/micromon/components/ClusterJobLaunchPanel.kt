package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.*
import kotlinx.coroutines.launch


/**
 * The Launch tab of a cluster job's logs: whether the submission worked, why the job is waiting,
 * the representative command, its parameters and the launch script.
 *
 * Shared by [ClusterJobLogViewer] and anything that shows a job's logs inline (eg, the session Gain check tab).
 *
 * Carries `log-view` for its controls row: that class is what the toolbar styling is scoped to,
 * and [ScriptView] already leans on it the same way, so the row lands identical to the Output
 * tab's without a second copy of it in the stylesheet.
 */
class ClusterJobLaunchPanel(
	private val clusterJobId: String,
) : Div(classes = setOf("launch", "log-tab-body", "log-view")) {

	private val launchContentElem = Div(classes = setOf("launch-content"))

	/**
	 * Wrap toggle for everything in the Launch tab.
	 *
	 * The tab shows several text views at once - console output, the representative command, the
	 * launch script - and each brings a controls row of its own. Those rows are hidden in favour of
	 * this one toolbar, so the tab reads like the Output tab rather than like a stack of panels, which
	 * means this pill has to drive their wrapping as well as the tab's own text blocks.
	 */
	private val launchWrapPill = LogFilterPill(
		value = Storage.logWrapLines ?: true,
		label = "Wrap",
		title = "Wrap long lines",
	).apply {
		onChange = { value ->
			Storage.logWrapLines = value
			this@ClusterJobLaunchPanel.applyLaunchWrap(value)
		}
	}

	/** Wrap setters for the text views in the Launch tab, collected as they are built. */
	private val launchWrapAppliers = ArrayList<(Boolean) -> Unit>()

	private val launchControlsElem = Div(classes = setOf("controls")).apply {
		add(LogFontSizeControl())
		add(this@ClusterJobLaunchPanel.launchWrapPill)
	}

	init {
		if (!launchWrapPill.value) {
			addCssClass("nowrap")
		}
		add(launchControlsElem)
		add(launchContentElem)
	}

	/**
	 * Show the launch info from [clusterJobLog].
	 * Returns true when the Launch tab is worth showing first, ie, the launch failed or hasn't happened.
	 */
	fun update(clusterJobLog: ClusterJobLog): Boolean {

		// show the launch tab by default, since that's where the launch errors will be
		var showLaunchTab = true

		launchContentElem.removeAll()

		// show the launch info
		if (clusterJobLog.submitFailure != null) {

			launchContentElem.h2("Success:")
			launchContentElem.div(classes = setOf("section")) {
				content = "No"
			}
			launchContentElem.h2("Reason:")
			launchContentElem.div(classes = setOf("section")) {
				tag(TAG.PRE) {
					content = clusterJobLog.submitFailure
				}
			}

		} else if (clusterJobLog.launchResult != null) {

			launchContentElem.h2("Success:")
			launchContentElem.div(classes = setOf("section")) {
				content =
					if (clusterJobLog.launchResult.success) {
						// launch worked! show something else instead
						showLaunchTab = false
						"Yes"
					} else {
						"No"
					}
			}
			launchContentElem.h2("Command")
			launchContentElem.div(classes = setOf("commands", "section")) {
				content = clusterJobLog.launchResult.command ?: "(no launch command)"
			}
			launchContentElem.h2("Console Output")
			launchContentElem.div(classes = setOf("commands", "section")) {
				val log = clusterJobLog.launchResult.out
					.takeIf { it.isNotBlank() }
				if (log != null) {
					add(this@ClusterJobLaunchPanel.launchLogView(log))
				} else {
					span("(none)", classes = setOf("empty"))
				}
			}

		}
		
		// show waiting info, if any
		// NOTE: Always show waiting info, even if the job has launched (from the website),
		//       because the job could still be waiting inside the job scheduler (eg, SLURM).
		launchContentElem.h1("Waiting")
		val elem = launchContentElem.div()
		val loading = elem.loading("Checking ...")
		AppScope.launch {

			val reason = try {
				Services.clusterJobs.waitingReason(clusterJobId)
			} catch (t: Throwable) {
				launchContentElem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loading)
			}

			elem.content = reason
		}

		// show the commands
		launchContentElem.h1("Representative command").apply {
			title = "Cluster jobs may have many different commands. Shown here is one such command, as an example."
		}
		launchContentElem.div(classes = setOf("commands")) {
			content = clusterJobLog.representativeCommand
		}

		// show the params, if any
		launchContentElem.h1("Parameters")
		launchContentElem.div(classes = setOf("params")) {
			val params = clusterJobLog.commandParams
				?.takeIf { it.isNotBlank() }
			if (params != null) {

				// load the args for this job
				val paramsLoading = loading()
				AppScope.launch {
					val args = try {
						Args.fromJson(Services.jobs.getAllArgs())
					} finally {
						remove(paramsLoading)
					}

					// render the arg values
					table {
						for ((arg, value) in params.toArgValues(args).entries) {
							if (value == null) {
								continue
							}
							tr {
								td(arg.fullId, classes = setOf("name"))
								td(":")
								td(value.toString(), classes = setOf("value"))
							}
						}
					}
				}
			} else {
				content = "(none)"
			}
		}

		// show the full launch script
		launchContentElem.h1("Script")
		launchContentElem.div(classes = setOf("script")) {

			// show the chosen template, if any
			div("Template: ${clusterJobLog.template ?: "(none)"}")

			// show the launch script
			if (clusterJobLog.launchScript != null) {
				add(this@ClusterJobLaunchPanel.launchScriptView(clusterJobLog.launchScript))
			} else {
				content = "(none)"
			}
		}

		return showLaunchTab
	}

	private fun applyLaunchWrap(wrap: Boolean) {
		if (wrap) removeCssClass("nowrap") else addCssClass("nowrap")
		for (applyWrap in launchWrapAppliers) {
			applyWrap(wrap)
		}
	}

	/** A log view for the Launch tab: no controls row of its own, wrapping driven by the tab toolbar. */
	private fun launchLogView(text: String): LogView =
		LogView.fromText(text).apply {
			hideControls()
			setWrap(this@ClusterJobLaunchPanel.launchWrapPill.value)
			this@ClusterJobLaunchPanel.launchWrapAppliers.add(this::setWrap)
		}

	/** As [launchLogView], for the launch script. */
	private fun launchScriptView(text: String): ScriptView =
		ScriptView.fromText(text).apply {
			setWrap(this@ClusterJobLaunchPanel.launchWrapPill.value)
			this@ClusterJobLaunchPanel.launchWrapAppliers.add(this::setWrap)
		}

}
