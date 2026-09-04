package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.onClick
import edu.duke.bartesaghi.micromon.pyp.MdocPreview
import edu.duke.bartesaghi.micromon.pyp.MdocScopeFieldPreview
import io.kvision.html.*
import io.kvision.panel.SimplePanel
import kotlinx.browser.window
import kotlin.math.abs


/**
 * Detect / apply microscope parameters from mdoc files.
 * Hosted at the top of the Microscope (`scope`) ArgsForm tab when Sources has mdocs.
 */
class MdocScopeBanner(
	enabled: Boolean = true,
) : SimplePanel(setOf("mdoc-scope-banner")) {

	var onApplyScope: ((MdocScopeApply) -> Unit)? = null

	var enabled: Boolean = enabled
		set(value) {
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

	private val body = div(classes = setOf("mdoc-scope-banner-body"))

	init {
		add(body)
		renderBody()
	}

	fun setCurrentValues(pixel: Double?, voltage: Double?, tiltAxis: Double?, dose: Double?) {
		currentPixel = pixel
		currentVoltage = voltage
		currentTiltAxis = tiltAxis
		currentDose = dose
		renderBody()
	}

	fun applyScopeFields(apply: MdocScopeApply) {
		apply.pixel?.let { currentPixel = it }
		apply.voltage?.let { currentVoltage = it }
		apply.tiltAxis?.let { currentTiltAxis = it }
		apply.dose?.let { currentDose = it }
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
			if (window.confirm("Replace $label ($current) with the mdoc value ($value)?") != true) {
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
			span("From mdoc files", classes = setOf("mdoc-scope-banner-label"))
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
					add(scopeRow("Tilt-axis angle (degrees)", p.scopeTiltAxis, currentTiltAxis) { MdocScopeApply(tiltAxis = it) })
					add(scopeRow("Dose per exposure (e/A^2)", p.scopeDose, currentDose) { MdocScopeApply(dose = it) })
				}
			}
		})
	}

	private fun scopeRow(
		label: String,
		field: MdocScopeFieldPreview,
		current: Double?,
		buildApply: (Double) -> MdocScopeApply,
	): Div =
		Div(classes = setOf("mdoc-scope-banner-row")).apply {
			span(label, classes = setOf("mdoc-scope-banner-field-label"))
			val valueText = when {
				!field.present -> "missing"
				!field.consistent -> {
					val min = field.min
					val max = field.max
					if (min != null && max != null) "conflict ($min–$max)" else "conflict"
				}
				field.reading != null -> field.reading.toString()
				else -> "missing"
			}
			span(valueText, classes = setOf("mdoc-scope-banner-value"))
			val reading = field.reading
			if (enabled && field.present && field.consistent && reading != null) {
				button("Apply", classes = setOf("mdoc-scope-banner-apply")).onClick {
					applyOneField(label, reading, current, buildApply)
				}
			} else {
				span("", classes = setOf("mdoc-scope-banner-apply-spacer"))
			}
		}
}


data class MdocScopeApply(
	val pixel: Double? = null,
	val voltage: Double? = null,
	val tiltAxis: Double? = null,
	val dose: Double? = null
) {
	val hasAny: Boolean
		get() = pixel != null || voltage != null || tiltAxis != null || dose != null
}
