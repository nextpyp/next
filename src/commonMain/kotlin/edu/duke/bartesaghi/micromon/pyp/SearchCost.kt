package edu.duke.bartesaghi.micromon.pyp

import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.roundToInt


/**
 * Size of the exhaustive searches whose run time is a product of a few form fields,
 * so a form can say how much work its values ask for before the run starts.
 * Pure arithmetic, no timing model.
 */
object SearchCost {

	// Reference-based refinement (tomo-reference-refinement), tab csp_tomo_reference

	const val referenceGroupId = "csp_tomo_reference"
	val referencePhiFullId = Arg.fullId(referenceGroupId, "ToleranceParticlesPhi")
	val referencePsiFullId = Arg.fullId(referenceGroupId, "ToleranceParticlesPsi")
	val referenceThetaFullId = Arg.fullId(referenceGroupId, "ToleranceParticlesTheta")
	val referenceAngleStepFullId = Arg.fullId(referenceGroupId, "AngleStep")
	val referenceShiftsFullId = Arg.fullId(referenceGroupId, "ToleranceParticlesShifts")
	val referenceShiftStepFullId = Arg.fullId(referenceGroupId, "ShiftStep")
	val referenceFullIds = listOf(
		referencePhiFullId,
		referencePsiFullId,
		referenceThetaFullId,
		referenceAngleStepFullId,
		referenceShiftsFullId,
		referenceShiftStepFullId,
	)

	/** Poses for the form defaults: 30° ranges at 10° steps, 20 Å shifts at 5 Å steps. */
	const val referenceDefaultPoses = 1_728L

	/** Above this many poses per particle, the hint turns into a warning. */
	const val referenceWarnPoses = 100_000L

	/**
	 * Poses scored per particle, as pyp computes `csp_NumberOfRandomIterations` for
	 * tomo-reference-refinement in pyp_main.py: 2·range/step per angle and for the shifts,
	 * a factor of 1 when the range or the step is 0, the product rounded up.
	 * Same order of multiplication as pyp, so the rounding matches its log line.
	 */
	fun referencePoses(
		phi: Double,
		psi: Double,
		theta: Double,
		angleStep: Double,
		shiftRange: Double,
		shiftStep: Double,
	): Long {
		fun factor(range: Double, step: Double): Double =
			if (range > 0 && step > 0) 2 * range / step else 1.0
		val translations = factor(shiftRange, shiftStep)
		val rotationsPhi = factor(phi, angleStep)
		val rotationsPsi = factor(psi, angleStep)
		val rotationsTheta = factor(theta, angleStep)
		return ceil(rotationsPhi * rotationsPsi * rotationsTheta * translations).toLong()
	}

	// Relion 3D classification (spr/tomo-relion-class3d), tab relion_gui_sampling

	const val relionSamplingFullId = "relion_gui_sampling_healpix_order"
	const val relionLocalSearchesFullId = "relion_gui_sampling_local_searches"

	/** The sampling the comparison is made against: Relion's own default. */
	const val relionReferenceDegrees = 7.5

	/** Finer than 3.7° (healpix order 5 and up, 1.8° and finer) warns. */
	const val relionWarnOrder = 5

	/** The degrees of an enum value of the sampling field, such as `1_8` for 1.8°. */
	fun relionSamplingDegrees(enumValue: String): Double? =
		enumValue.replace('_', '.').toDoubleOrNull()?.takeIf { it > 0 }

	/** Healpix order of an angular sampling: 60° / 2^order (7.5° = 3, 1.8° = 5). */
	fun healpixOrder(degrees: Double): Int =
		log2(60.0 / degrees).roundToInt().coerceAtLeast(0)

	/**
	 * Orientations Relion samples in a global search, before symmetry:
	 * 12·4^order directions, times 360° / sampling = 6·2^order in-plane angles.
	 */
	fun relionOrientations(degrees: Double): Long {
		val order = healpixOrder(degrees)
		var directions = 12L
		var psi = 6L
		repeat(order) {
			directions *= 4
			psi *= 2
		}
		return directions * psi
	}

	/** Work per iteration relative to [relionReferenceDegrees], e.g. 64 for 1.8°. */
	fun relionWorkVsReference(degrees: Double): Double =
		relionOrientations(degrees).toDouble() / relionOrientations(relionReferenceDegrees).toDouble()

	/** 1234567 -> "1,234,567" (Kotlin/JS has no locale formatting in common code). */
	fun formatCount(n: Long): String {
		val digits = kotlin.math.abs(n).toString()
		val grouped = digits.reversed().chunked(3).joinToString(",").reversed()
		return if (n < 0) "-$grouped" else grouped
	}

	/** A multiplier for display: "2,894x", "64x", "1.5x". */
	fun formatTimes(ratio: Double): String =
		if (ratio >= 10) {
			"${formatCount(ratio.roundToInt().toLong())}x"
		} else {
			"${(ratio * 10).roundToInt() / 10.0}x".replace(".0x", "x")
		}

	/** 7.5 -> "7.5°", 15.0 -> "15°", the same on the JVM and in the browser. */
	fun formatDegrees(degrees: Double): String =
		if (degrees == kotlin.math.floor(degrees)) "${degrees.toLong()}°" else "$degrees°"

	class Hint(val text: String, val warn: Boolean)

	fun referenceHint(poses: Long): Hint {
		val ratio = poses.toDouble() / referenceDefaultPoses
		val text = when {
			poses == referenceDefaultPoses -> "Search: ${formatCount(poses)} poses per particle (the default)"
			ratio > 1 -> "Search: ${formatCount(poses)} poses per particle, ${formatTimes(ratio)} the default (${formatCount(referenceDefaultPoses)})"
			else -> "Search: ${formatCount(poses)} poses per particle (default ${formatCount(referenceDefaultPoses)})"
		}
		val warn = poses > referenceWarnPoses
		return Hint(if (warn) "$text. This can take hours per tilt-series." else text, warn)
	}

	fun relionHint(degrees: Double, localSearches: Boolean): Hint {
		val orientations = formatCount(relionOrientations(degrees))
		val ratio = relionWorkVsReference(degrees)
		val reference = formatDegrees(relionReferenceDegrees)
		val sampling = formatDegrees(degrees)
		val comparison = when {
			ratio > 1 -> ", ${formatTimes(ratio)} the work of $reference per iteration"
			ratio < 1 -> ", ${formatTimes(1 / ratio)} less work than $reference per iteration"
			else -> ""
		}
		if (localSearches) {
			return Hint("Sampling $sampling: $orientations orientations before symmetry$comparison; local searches cover only part of them", false)
		}
		val warn = healpixOrder(degrees) >= relionWarnOrder
		val text = "Sampling $sampling: $orientations orientations before symmetry$comparison"
		return Hint(if (warn) "$text. A global search this fine can take hours per iteration." else text, warn)
	}
}
