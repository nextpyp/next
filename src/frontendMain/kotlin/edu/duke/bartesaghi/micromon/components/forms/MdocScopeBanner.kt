package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.MdocPreview
import edu.duke.bartesaghi.micromon.pyp.MdocScopeFieldPreview
import io.kvision.html.*
import io.kvision.panel.SimplePanel
import kotlinx.browser.window
import kotlin.math.abs
import kotlin.math.roundToInt


/**
 * Detect / apply microscope parameters from mdoc files.
 * Hosted at the top of the Microscope (`scope`) ArgsForm tab when Sources has mdocs,
 * and in session settings (see [SessionMdocScope]).
 */
class MdocScopeBanner(
	enabled: Boolean = true,
	/** Show the tilt-axis row (tomography only). */
	private val showTiltAxis: Boolean = true,
	/** Show the tilts-per-series row (tomography sessions; needs a full mdoc parse). */
	showNumTilts: Boolean = false,
	/** Show preview warnings under the rows (e.g. sampled / unreadable files). */
	private val showWarnings: Boolean = false,
) : SimplePanel(setOf("mdoc-scope-banner")) {

	var onApplyScope: ((MdocScopeApply) -> Unit)? = null

	/** When set, a Refresh button re-reads the mdoc files. */
	var onRefresh: (() -> Unit)? = null
		set(value) {
			field = value
			renderBody()
		}

	var enabled: Boolean = enabled
		set(value) {
			field = value
			renderBody()
		}

	var showNumTilts: Boolean = showNumTilts
		set(value) {
			if (field == value) return
			field = value
			renderBody()
		}

	private var hasMdocPaths: Boolean = false
	private var loading: Boolean = false
	private var error: String? = null
	private var preview: MdocPreview? = null
	private var currentPixel: Double? = null
	private var currentVoltage: Double? = null
	private var currentTiltAxis: Double? = null
	private var currentDose: Double? = null
	private var currentNumTilts: Double? = null

	private val body = div(classes = setOf("mdoc-scope-banner-body"))

	init {
		add(body)
		renderBody()
	}

	fun setCurrentValues(pixel: Double?, voltage: Double?, tiltAxis: Double?, dose: Double?, numTilts: Int? = null) {
		currentPixel = pixel
		currentVoltage = voltage
		currentTiltAxis = tiltAxis
		currentDose = dose
		currentNumTilts = numTilts?.toDouble()
		renderBody()
	}

	fun applyScopeFields(apply: MdocScopeApply) {
		apply.pixel?.let { currentPixel = it }
		apply.voltage?.let { currentVoltage = it }
		apply.tiltAxis?.let { currentTiltAxis = it }
		apply.dose?.let { currentDose = it }
		apply.numTilts?.let { currentNumTilts = it.toDouble() }
		renderBody()
	}

	fun setPreviewState(
		hasMdocPaths: Boolean,
		loading: Boolean,
		error: String?,
		preview: MdocPreview?,
	) {
		this.hasMdocPaths = hasMdocPaths
		this.loading = loading
		this.error = error
		this.preview = preview
		renderBody()
	}

	private fun applyOneField(label: String, value: Double, current: Double?, build: (Double) -> MdocScopeApply) {
		if (current != null && abs(current - value) > 0.01) {
			if (window.confirm("Replace $label (${formatValue(current)}) with the mdoc value (${formatValue(value)})?") != true) {
				return
			}
		}
		onApplyScope?.invoke(build(value))
	}

	private fun renderBody() {
		body.removeAll()
		visible = hasMdocPaths
		if (!hasMdocPaths) {
			return
		}
		body.add(Div(classes = setOf("mdoc-scope-banner-layout")).apply {
			div(classes = setOf("mdoc-scope-banner-header")) {
				span("From mdoc files", classes = setOf("mdoc-scope-banner-label"))
				val refresh = onRefresh
				if (refresh != null && !loading) {
					button("Refresh", icon = "fas fa-sync-alt", classes = setOf("mdoc-scope-banner-refresh")).onClick {
						refresh()
					}
				}
			}
			when {
				loading ->
					span("Reading mdoc files…", classes = setOf("mdoc-scope-banner-hint"))
				error != null ->
					span(error!!, classes = setOf("mdoc-scope-banner-warning"))
				preview == null || preview!!.mdocCount == 0 ->
					span("No mdoc files available to read microscope parameters.", classes = setOf("mdoc-scope-banner-hint"))
				else -> {
					val p = preview!!
					add(scopeRow("Pixel size (A)", p.scopePixel, currentPixel) { MdocScopeApply(pixel = it) })
					add(scopeRow("Acceleration voltage (kV)", p.scopeVoltage, currentVoltage) { MdocScopeApply(voltage = it) })
					if (showTiltAxis) {
						// Reference only: SerialEM measures this angle against a different axis than
						// scope_tilt_axis, and the offset varies (often, but not always, 90 degrees),
						// so the mdoc value cannot be applied as is.
						add(scopeRow("Tilt-axis angle in mdoc (degrees)", p.scopeTiltAxis, currentTiltAxis, buildApply = null))
					}
					add(scopeRow("Dose per exposure (e/A^2)", p.scopeDose, currentDose) { MdocScopeApply(dose = it) })
					if (showNumTilts) {
						add(scopeRow("Number of tilts", p.scopeNumTilts, currentNumTilts) {
							MdocScopeApply(numTilts = it.roundToInt())
						})
					}
					if (showWarnings) {
						for (warning in p.warnings) {
							span(warning, classes = setOf("mdoc-scope-banner-warning"))
						}
					}
				}
			}
		})
	}

	private fun scopeRow(
		label: String,
		field: MdocScopeFieldPreview,
		current: Double?,
		/** null for values shown for reference only, which cannot be applied as is */
		buildApply: ((Double) -> MdocScopeApply)?,
	): Div =
		Div(classes = setOf("mdoc-scope-banner-row")).apply {
			span(label, classes = setOf("mdoc-scope-banner-field-label"))
			val reading = field.reading
			val range = if (field.min != null && field.max != null) {
				"${formatValue(field.min)}–${formatValue(field.max)}"
			} else {
				null
			}
			val valueText = when {
				!field.present -> "missing"
				// e.g. tilt counts: a most-common value is offered even when series differ
				!field.consistent && reading != null -> "${formatValue(reading)} (range $range)"
				!field.consistent -> if (range != null) "conflict ($range)" else "conflict"
				reading != null -> formatValue(reading)
				else -> "missing"
			}
			span(valueText, classes = setOf("mdoc-scope-banner-value"))
			if (buildApply == null) {
				span("reference only", classes = setOf("mdoc-scope-banner-apply-spacer", "mdoc-scope-banner-reference")).apply {
					title = "SerialEM measures the tilt axis from a different reference than this parameter, " +
						"and the offset varies, so set the Tilt-axis angle yourself."
				}
			} else if (enabled && field.present && reading != null) {
				button("Apply", classes = setOf("mdoc-scope-banner-apply")).onClick {
					applyOneField(label, reading, current, buildApply)
				}
			} else {
				span("", classes = setOf("mdoc-scope-banner-apply-spacer"))
			}
		}

	private fun formatValue(value: Double): String =
		if (value == value.roundToInt().toDouble()) value.roundToInt().toString() else value.toString()
}


data class MdocScopeApply(
	val pixel: Double? = null,
	val voltage: Double? = null,
	val tiltAxis: Double? = null,
	val dose: Double? = null,
	val numTilts: Int? = null,
) {
	val hasAny: Boolean
		get() = pixel != null || voltage != null || tiltAxis != null || dose != null || numTilts != null
}
