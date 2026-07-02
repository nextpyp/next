package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Disclosure
import edu.duke.bartesaghi.micromon.IconStyled
import edu.duke.bartesaghi.micromon.disclosure
import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.services.RunStatus
import edu.duke.bartesaghi.micromon.services.SessionData
import edu.duke.bartesaghi.micromon.services.SingleParticleSessionData
import edu.duke.bartesaghi.micromon.services.TomographySessionData
import edu.duke.bartesaghi.micromon.views.Viewport
import edu.duke.bartesaghi.micromon.views.onGoToSingleParticleSession
import edu.duke.bartesaghi.micromon.views.onGoToTomographySession
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.Span
import io.kvision.html.div
import io.kvision.html.span
import kotlin.js.Date


/**
 * Tree of running sessions grouped by start date, styled like the Jobs/Run panel history tree.
 */
class RunningSessionsTree(
	private val viewport: Viewport,
) : Div(classes = setOf("running-sessions")) {

	private val periodsElem = Div(classes = setOf("running-sessions-periods"))
	private val periodElems = HashMap<JobsTimePeriod, Disclosure>()

	init {
		add(periodsElem)
	}

	fun load(sessions: List<SessionData>) {
		periodsElem.removeAll()
		periodElems.clear()

		if (sessions.isEmpty()) {
			return
		}

		val now = Date()
		for (session in sessions.sortedByDescending { it.created }) {
			addSession(session, now)
		}

		sessions.maxByOrNull { it.created }?.let { newest ->
			periodFor(newest.created).elem.open = true
		}
	}

	private fun addSession(session: SessionData, now: Date) {
		val startDate = Date(session.created)
		val period = JobsTimePeriod.from(now, startDate)
		val entry = SessionEntry(session, startDate, period)
		val periodElem = period.elem
		if (periodElem.parent == null) {
			periodsElem.add(periodElem)
		}
		periodElem.disclosedElem.add(entry.elem)
	}

	private fun periodFor(timestamp: Long): JobsTimePeriod =
		JobsTimePeriod.from(timestamp)

	private val JobsTimePeriod.elem: Disclosure
		get() = periodElems.getOrPut(this) {
			periodsElem.disclosure(label = { span(display, classes = setOf("jobs-period-label")) }).apply {
				addCssClass("jobs-period")
				open = false
			}
		}

	private inner class SessionEntry(
		private val session: SessionData,
		startDate: Date,
		period: JobsTimePeriod,
	) {

		val statusElem = IconStyled(RunStatus.Running.toIcon(), classes = setOf("status-icon"))
		val nameElem = Span(session.numberedName, classes = setOf("name"))
		val metaElem = Span(JobsTimePeriod.formatStartMeta(period, startDate), classes = setOf("meta"))
		val sessionButton = Button(
			"View",
			icon = "fas fa-server",
			classes = setOf("jobs-action-btn"),
		).apply {
			title = "Open session page"
			when (session) {
				is SingleParticleSessionData -> onGoToSingleParticleSession(viewport, session)
				is TomographySessionData -> onGoToTomographySession(viewport, session)
			}
			onClick { event -> event.stopPropagation() }
		}

		val elem = Div(classes = setOf("running-session", "jobs-tree-leaf", "jobs-tree-row", "status-running")).apply {
			div(classes = setOf("label-row")) {
				add(statusElem)
				add(nameElem)
				add(metaElem)
				add(sessionButton)
			}
		}
	}
}
