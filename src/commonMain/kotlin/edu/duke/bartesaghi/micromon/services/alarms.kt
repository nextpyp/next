package edu.duke.bartesaghi.micromon.services

import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


/**
 * Per-user alarm preferences (Slack / Teams / Discord webhooks and email).
 * Each channel has its own enable flag, destination, and event toggles.
 */
@KVService
interface IAlarmsService {

	@KVBindingRoute("alarms/getMySettings")
	suspend fun getMyAlarmSettings(): UserAlarmSettingsView

	@KVBindingRoute("alarms/setMySettings")
	suspend fun setMyAlarmSettings(settings: UserAlarmSettingsUpdate): UserAlarmSettingsView

	@KVBindingRoute("alarms/testMyChannel")
	suspend fun testMyAlarmChannel(channel: AlarmChannelKind): AlarmTestResult
}


@Serializable
enum class AlarmChannelKind {
	Slack,
	Teams,
	Discord,
	Email
}


@Serializable
data class AlarmEventFlags(
	val projectRunSucceeded: Boolean = false,
	val projectRunFailed: Boolean = false,
	val projectJobFailed: Boolean = false,
	val sessionDaemonFinished: Boolean = false,
	val sessionJobFailed: Boolean = false,
	val transferSucceeded: Boolean = false,
	val transferFailed: Boolean = false,
	val filesystemLowSpace: Boolean = false
)


/** One channel as returned to the client (webhook URLs masked). */
@Serializable
data class AlarmChannelView(
	val enabled: Boolean = false,
	val events: AlarmEventFlags = AlarmEventFlags(),
	val webhookConfigured: Boolean = false,
	val webhookMasked: String? = null,
	val emailAddress: String? = null
)


@Serializable
data class UserAlarmSettingsView(
	val enabled: Boolean = false,
	val slack: AlarmChannelView = AlarmChannelView(),
	val teams: AlarmChannelView = AlarmChannelView(),
	val discord: AlarmChannelView = AlarmChannelView(),
	val email: AlarmChannelView = AlarmChannelView()
)


/**
 * Update for one channel.
 *
 * [webhookUrl] / [emailAddress]:
 * - `null` — leave unchanged
 * - `""` — clear
 * - otherwise — set
 */
@Serializable
data class AlarmChannelUpdate(
	val enabled: Boolean = false,
	val events: AlarmEventFlags = AlarmEventFlags(),
	val webhookUrl: String? = null,
	val emailAddress: String? = null
)


@Serializable
data class UserAlarmSettingsUpdate(
	val enabled: Boolean = false,
	val slack: AlarmChannelUpdate = AlarmChannelUpdate(),
	val teams: AlarmChannelUpdate = AlarmChannelUpdate(),
	val discord: AlarmChannelUpdate = AlarmChannelUpdate(),
	val email: AlarmChannelUpdate = AlarmChannelUpdate()
)


@Serializable
data class AlarmTestResult(
	val ok: Boolean,
	val message: String
)
