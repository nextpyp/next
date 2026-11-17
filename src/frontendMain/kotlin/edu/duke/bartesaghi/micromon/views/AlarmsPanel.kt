package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.AppScope
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import edu.duke.bartesaghi.micromon.components.labeledToggle
import edu.duke.bartesaghi.micromon.errorMessage
import edu.duke.bartesaghi.micromon.services.AlarmChannelKind
import edu.duke.bartesaghi.micromon.services.AlarmChannelUpdate
import edu.duke.bartesaghi.micromon.services.AlarmChannelView
import edu.duke.bartesaghi.micromon.services.AlarmEventFlags
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.UserAlarmSettingsUpdate
import edu.duke.bartesaghi.micromon.services.UserAlarmSettingsView
import io.kvision.core.Container
import io.kvision.core.Display
import io.kvision.form.text.TextInput
import io.kvision.form.text.TextInputType
import io.kvision.html.Button
import io.kvision.html.Div
import io.kvision.html.button
import io.kvision.html.div
import io.kvision.html.h3
import io.kvision.html.link
import io.kvision.html.p
import io.kvision.panel.tabPanel
import io.kvision.toast.Toast
import io.kvision.utils.px


class AlarmsPanel : Div(classes = setOf("tab")) {

	init {
		AppScope.launch {
			val settings = try {
				Services.alarms.getMyAlarmSettings()
			} catch (t: Throwable) {
				errorMessage(t)
				return@launch
			}
			render(settings)
		}
	}

	private fun render(settings: UserAlarmSettingsView) {
		val panel = this
		div(classes = setOf("admin-sheet")) {
			div(classes = setOf("admin-card")) {
				h3("Alarms")
				p("Configure Slack, Teams, Discord, and email independently. Each channel has its own destination, events, and test button.")

				val enabledToggle = labeledToggle(
					value = settings.enabled,
					label = "Enable alarms"
				)

				// Build every channel eagerly so Save always includes Email/Teams/Discord,
				// even if the user never opened that tab.
				lateinit var slack: WebhookChannelState
				lateinit var teams: WebhookChannelState
				lateinit var discord: WebhookChannelState
				lateinit var email: EmailChannelState

				lateinit var saveButton: Button
				lateinit var status: Div

				fun buildUpdate(): UserAlarmSettingsUpdate =
					UserAlarmSettingsUpdate(
						enabled = enabledToggle.value,
						slack = slack.toUpdate(),
						teams = teams.toUpdate(),
						discord = discord.toUpdate(),
						email = email.toUpdate()
					)

				suspend fun saveCurrent(): UserAlarmSettingsView {
					val updated = Services.alarms.setMyAlarmSettings(buildUpdate())
					slack.applySaved(updated.slack)
					teams.applySaved(updated.teams)
					discord.applySaved(updated.discord)
					email.applySaved(updated.email)
					return updated
				}

				fun runChannelTest(kind: AlarmChannelKind, testButton: Button) {
					AppScope.launch {
						testButton.disabled = true
						saveButton.disabled = true
						try {
							saveCurrent()
							val result = Services.alarms.testMyAlarmChannel(kind)
							if (result.ok) {
								Toast.success(result.message)
							} else {
								Toast.error(result.message)
							}
							status.visible = false
						} catch (t: Throwable) {
							status.visible = true
							status.content = t.message ?: "Test failed"
							status.addCssClass("warn")
							Toast.error(t.message ?: "Test failed")
						} finally {
							testButton.disabled = false
							saveButton.disabled = false
						}
					}
				}

				tabPanel(classes = setOf("tabs", "tabs-nested")) {
					val slackHost = Div()
					slack = panel.webhookChannelTab(
						slackHost,
						channel = settings.slack,
						helpPrefix = "Create an ",
						helpLabel = "Incoming Webhook",
						helpUrl = "https://api.slack.com/messaging/webhooks",
						helpSuffix = " in Slack, then paste the URL below.",
						enableLabel = "Enable Slack",
						placeholder = "https://hooks.slack.com/services/...",
						testLabel = "Send Slack test",
						onTest = { btn -> runChannelTest(AlarmChannelKind.Slack, btn) }
					)
					addTab("Slack", slackHost, "fas fa-hashtag")

					val teamsHost = Div()
					teams = panel.webhookChannelTab(
						teamsHost,
						channel = settings.teams,
						helpPrefix = "Create a Teams ",
						helpLabel = "Incoming Webhook",
						helpUrl = "https://learn.microsoft.com/en-us/microsoftteams/platform/webhooks-and-connectors/how-to/add-incoming-webhook",
						helpSuffix = " (or Power Automate workflow URL), then paste it below.",
						enableLabel = "Enable Teams",
						placeholder = "https://....webhook.office.com/...",
						testLabel = "Send Teams test",
						onTest = { btn -> runChannelTest(AlarmChannelKind.Teams, btn) }
					)
					addTab("Teams", teamsHost, "fas fa-users")

					val discordHost = Div()
					discord = panel.webhookChannelTab(
						discordHost,
						channel = settings.discord,
						helpPrefix = "Create a channel ",
						helpLabel = "Webhook",
						helpUrl = "https://support.discord.com/hc/en-us/articles/228383668-Intro-to-Webhooks",
						helpSuffix = " in Discord, then paste the URL below.",
						enableLabel = "Enable Discord",
						placeholder = "https://discord.com/api/webhooks/...",
						testLabel = "Send Discord test",
						onTest = { btn -> runChannelTest(AlarmChannelKind.Discord, btn) }
					)
					addTab("Discord", discordHost, "fas fa-comments")

					val emailHost = Div()
					email = panel.emailChannelTab(
						emailHost,
						settings.email,
						testLabel = "Send email test",
						onTest = { btn -> runChannelTest(AlarmChannelKind.Email, btn) }
					)
					addTab("Email", emailHost, "fas fa-envelope")
				}

				status = div(classes = setOf("admin-notice"))
				status.visible = false

				saveButton = button("Save", icon = "fas fa-save")
				saveButton.onClick {
					AppScope.launch {
						saveButton.disabled = true
						try {
							saveCurrent()
							Toast.success("Alarm settings saved")
							status.visible = false
						} catch (t: Throwable) {
							status.visible = true
							status.content = t.message ?: "Failed to save alarm settings"
							status.addCssClass("warn")
						} finally {
							saveButton.disabled = false
						}
					}
				}
			}
		}
	}

	private class EventToggles(
		val projectRunSucceeded: LabeledToggle,
		val projectRunFailed: LabeledToggle,
		val projectJobFailed: LabeledToggle,
		val sessionDaemonFinished: LabeledToggle,
		val sessionJobFailed: LabeledToggle,
		val transferSucceeded: LabeledToggle,
		val transferFailed: LabeledToggle,
		val filesystemLowSpace: LabeledToggle
	) {
		fun current(): AlarmEventFlags = AlarmEventFlags(
			projectRunSucceeded = projectRunSucceeded.value,
			projectRunFailed = projectRunFailed.value,
			projectJobFailed = projectJobFailed.value,
			sessionDaemonFinished = sessionDaemonFinished.value,
			sessionJobFailed = sessionJobFailed.value,
			transferSucceeded = transferSucceeded.value,
			transferFailed = transferFailed.value,
			filesystemLowSpace = filesystemLowSpace.value
		)
	}

	private class WebhookChannelState(
		val enabled: LabeledToggle,
		val events: EventToggles,
		val input: TextInput,
		val clearButton: Button,
		var configured: Boolean,
		var masked: String?,
		val placeholder: String,
		var clear: Boolean = false
	) {
		fun toUpdate() = AlarmChannelUpdate(
			enabled = enabled.value,
			events = events.current(),
			webhookUrl = when {
				clear && input.value.isNullOrBlank() -> ""
				input.value.isNullOrBlank() -> null
				masked != null && (input.value?.trim() == masked || input.value!!.contains("/...")) -> null
				else -> input.value?.trim()
			}
		)

		fun applySaved(view: AlarmChannelView) {
			clear = false
			configured = view.webhookConfigured
			masked = view.webhookMasked
			clearButton.disabled = !view.webhookConfigured
			input.value = if (view.webhookConfigured) view.webhookMasked else null
			input.placeholder = if (view.webhookConfigured) {
				"Webhook configured — enter a new URL to replace"
			} else {
				placeholder
			}
		}
	}

	private class EmailChannelState(
		val enabled: LabeledToggle,
		val events: EventToggles,
		val input: TextInput,
		val clearButton: Button,
		var clear: Boolean = false
	) {
		fun toUpdate() = AlarmChannelUpdate(
			enabled = enabled.value,
			events = events.current(),
			emailAddress = when {
				clear && input.value.isNullOrBlank() -> ""
				input.value.isNullOrBlank() -> null
				else -> input.value?.trim()
			}
		)

		fun applySaved(view: AlarmChannelView) {
			clear = false
			clearButton.disabled = view.emailAddress.isNullOrBlank()
			input.value = view.emailAddress
		}
	}

	private fun webhookChannelTab(
		host: Container,
		channel: AlarmChannelView,
		helpPrefix: String,
		helpLabel: String,
		helpUrl: String,
		helpSuffix: String,
		enableLabel: String,
		placeholder: String,
		testLabel: String,
		onTest: (Button) -> Unit
	): WebhookChannelState {
		host.p {
			+helpPrefix
			link(helpLabel, helpUrl, target = "_blank")
			+helpSuffix
		}
		val enabledToggle = host.labeledToggle(value = channel.enabled, label = enableLabel)
		host.p("Webhook URL")
		val input = TextInput(
			type = TextInputType.PASSWORD,
			value = if (channel.webhookConfigured) channel.webhookMasked else null
		).apply {
			this.placeholder = if (channel.webhookConfigured) {
				"Webhook configured — enter a new URL to replace"
			} else {
				placeholder
			}
		}
		host.add(input)
		val clearButton = host.button("Clear webhook", icon = "fas fa-times").apply {
			disabled = !channel.webhookConfigured
			marginTop = 12.px
			marginBottom = 12.px
		}
		host.p("Events")
		val events = addEventToggles(host, channel.events)
		val testButton = host.button(testLabel, icon = "fas fa-paper-plane").apply {
			marginTop = 12.px
		}
		testButton.onClick { onTest(testButton) }
		val state = WebhookChannelState(
			enabled = enabledToggle,
			events = events,
			input = input,
			clearButton = clearButton,
			configured = channel.webhookConfigured,
			masked = channel.webhookMasked,
			placeholder = placeholder
		)
		clearButton.onClick {
			state.clear = true
			state.configured = false
			state.masked = null
			input.value = null
			input.placeholder = placeholder
			clearButton.disabled = true
		}
		return state
	}

	private fun emailChannelTab(
		host: Container,
		channel: AlarmChannelView,
		testLabel: String,
		onTest: (Button) -> Unit
	): EmailChannelState {
		host.p("Enter the email address that should receive alarm notifications.")
		val enabledToggle = host.labeledToggle(value = channel.enabled, label = "Enable email")
		host.p("Email address")
		val input = TextInput(
			type = TextInputType.TEXT,
			value = channel.emailAddress
		).apply {
			placeholder = "you@example.com"
		}
		host.add(input)
		val clearButton = host.button("Clear email", icon = "fas fa-times").apply {
			disabled = channel.emailAddress.isNullOrBlank()
			marginTop = 12.px
			marginBottom = 12.px
		}
		host.p("Events")
		val events = addEventToggles(host, channel.events)
		val testButton = host.button(testLabel, icon = "fas fa-paper-plane").apply {
			marginTop = 12.px
		}
		testButton.onClick { onTest(testButton) }
		val state = EmailChannelState(
			enabled = enabledToggle,
			events = events,
			input = input,
			clearButton = clearButton
		)
		clearButton.onClick {
			state.clear = true
			input.value = null
			clearButton.disabled = true
		}
		return state
	}

	private fun addEventToggles(host: Container, flags: AlarmEventFlags): EventToggles {
		lateinit var toggles: EventToggles
		host.div(classes = setOf("alarm-event-toggles")) {
			display = Display.FLEX
			flexDirection = io.kvision.core.FlexDirection.COLUMN
			fun add(label: String, value: Boolean): LabeledToggle =
				labeledToggle(value = value, label = label).also {
					// LabeledToggle defaults to inline-flex; force a vertical stack.
					it.display = Display.FLEX
					it.marginBottom = 6.px
				}
			toggles = EventToggles(
				projectRunSucceeded = add("Project run succeeded", flags.projectRunSucceeded),
				projectRunFailed = add("Project run failed", flags.projectRunFailed),
				projectJobFailed = add("Project job failed", flags.projectJobFailed),
				sessionDaemonFinished = add("Session daemon finished", flags.sessionDaemonFinished),
				sessionJobFailed = add("Session job failed", flags.sessionJobFailed),
				transferSucceeded = add("Transfer finished", flags.transferSucceeded),
				transferFailed = add("Transfer failed or canceled", flags.transferFailed),
				filesystemLowSpace = add("Filesystem low space", flags.filesystemLowSpace)
			)
		}
		return toggles
	}
}
