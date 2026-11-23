package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.services.*
import edu.duke.bartesaghi.micromon.toFixed
import js.nouislider.NoUiSlider
import kotlinext.js.jsObject
import kotlin.js.Date


fun doubleFormatter(precision: Int) = jsObject<NoUiSlider.Format> {
	to = { it.toFixed(precision) }
	from = { it.toDouble() }
}

fun intFormatter() = jsObject<NoUiSlider.Format> {
	// Pip positions are evenly spaced, so labels are often fractional even for
	// integer properties — never dump raw Double.toString() precision.
	to = { raw: dynamic ->
		val v = when (raw) {
			is Number -> raw.toDouble()
			else -> raw.toString().toDoubleOrNull() ?: 0.0
		}
		v.toFixed(2).trimEnd('0').trimEnd('.')
	}
	from = { it.toDoubleOrNull() ?: 0.0 }
}

fun datetimeFormatter() = jsObject<NoUiSlider.Format> {
	to = { Date(it).toLocaleString() }
	from = { 0 } // don't really need to parse date/time strings in the slider
}

/** Compact axis labels for Time range sliders (avoids overlapping long locale strings). */
fun datetimePipFormatter() = jsObject<NoUiSlider.Format> {
	to = { raw: dynamic ->
		val ms = when (raw) {
			is Number -> raw.toDouble()
			else -> raw.toString().toDoubleOrNull() ?: 0.0
		}
		Date(ms).asDynamic().toLocaleDateString(
			js("undefined"),
			jsObject {
				year = "2-digit"
				month = "numeric"
				day = "numeric"
			}
		) as String
	}
	from = { 0 }
}


class PreprocessingDataPropertyFormatter(
	val selector: (PreprocessingData) -> Double?,
	val formatter: (Double) -> String,
	val sliderFormatter: NoUiSlider.Format
) {

	val selectorFormatter: (PreprocessingData) -> String? = {
		selector(it)?.let { formatter(it) }
	}
}


inline fun <reified T> formatter(
	crossinline selector: (T) -> Double?,
	noinline formatter: (Double) -> String,
	sliderFormatter: NoUiSlider.Format
) = PreprocessingDataPropertyFormatter(
	{ prop -> selector(prop as T) },
	formatter,
	sliderFormatter
)


object PreprocessingDataPropertyFormatters {

	private val formatters = HashMap<String,PreprocessingDataPropertyFormatter>()

	operator fun get(prop: PreprocessingDataProperty): PreprocessingDataPropertyFormatter =
		formatters[prop.id]
			?: throw NoSuchElementException("no formatter configured for preprocessing data property ${prop.id}")

	private operator fun set(prop: PreprocessingDataProperty, value: PreprocessingDataPropertyFormatter) {
		formatters[prop.id] = value
	}

	init {

		// micrograph formatters

		this[MicrographProp.Time] = formatter<MicrographMetadata>(
			{ it.timestamp.toDouble() },
			{ Date(it).toLocaleString() },
			datetimeFormatter()
		)

		this[MicrographProp.CCC] = formatter<MicrographMetadata>(
			{ it.ccc },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[MicrographProp.CCCC] = formatter<MicrographMetadata>(
			{ it.cccc },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[MicrographProp.Defocus1] = formatter<MicrographMetadata>(
			{ it.defocus1 },
			{ it.toFixed(1) },
			doubleFormatter(1)
		)

		this[MicrographProp.Defocus2] = formatter<MicrographMetadata>(
			{ it.defocus2 },
			{ it.toFixed(1) },
			doubleFormatter(1)
		)

		this[MicrographProp.AngleAstig] = formatter<MicrographMetadata>(
			{ it.angleAstig },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[MicrographProp.AverageMotion] = formatter<MicrographMetadata>(
			{ it.averageMotion },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[MicrographProp.MaxMotion] = formatter<MicrographMetadata>(
			{ it.maxMotion },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[MicrographProp.NumParticles] = formatter<MicrographMetadata>(
			{ it.numAutoParticles?.toDouble() },
			{ it.toString() },
			intFormatter()
		)


		// tilt series formatters

		this[TiltSeriesProp.Time] = formatter<TiltSeriesData>(
			{ it.timestamp.toDouble() },
			{ Date(it).toLocaleString() },
			datetimeFormatter()
		)

		this[TiltSeriesProp.CCC] = formatter<TiltSeriesData>(
			{ it.ccc },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[TiltSeriesProp.CCCC] = formatter<TiltSeriesData>(
			{ it.cccc },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[TiltSeriesProp.Defocus1] = formatter<TiltSeriesData>(
			{ it.defocus1 },
			{ it.toFixed(1) },
			doubleFormatter(1)
		)

		this[TiltSeriesProp.Defocus2] = formatter<TiltSeriesData>(
			{ it.defocus2 },
			{ it.toFixed(1) },
			doubleFormatter(1)
		)

		this[TiltSeriesProp.AngleAstig] = formatter<TiltSeriesData>(
			{ it.angleAstig },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[TiltSeriesProp.AverageMotion] = formatter<TiltSeriesData>(
			{ it.averageMotion },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[TiltSeriesProp.MaxMotion] = formatter<TiltSeriesData>(
			{ it.maxMotion },
			{ it.toFixed(2) },
			doubleFormatter(2)
		)

		this[TiltSeriesProp.NumParticles] = formatter<TiltSeriesData>(
			{ it.numAutoParticles?.toDouble() },
			{ it.toString() },
			intFormatter()
		)

		// MissAlign (infer) only; null (blank) for every other block
		this[TiltSeriesProp.MissAlignImprovement] = formatter<TiltSeriesData>(
			{ it.missAlignLoss?.improvement },
			{ it.toFixed(3) },
			doubleFormatter(3)
		)

		this[TiltSeriesProp.MissAlignFinalLoss] = formatter<TiltSeriesData>(
			{ it.missAlignLoss?.finalLoss },
			{ it.toFixed(3) },
			doubleFormatter(3)
		)

		this[TiltSeriesProp.MissAlignSteps] = formatter<TiltSeriesData>(
			{ it.missAlignLoss?.steps?.toDouble() },
			{ it.toInt().toString() },
			intFormatter()
		)
	}
}


val PreprocessingDataProperty.formatter: PreprocessingDataPropertyFormatter get() =
	PreprocessingDataPropertyFormatters[this]
