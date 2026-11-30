package edu.duke.bartesaghi.micromon.nodes


object SvaFamily {

	const val LEGACY_ID = Tomography3DAVGNodeConfig.ID
	const val CENTER_ID = "tomo-sva-center"
	const val CLASSIFY_ID = "tomo-sva-classify"
	const val REFINE_ID = "tomo-sva-refine"
	const val MRA_ID = "tomo-sva-mra"

	val newModeIds = setOf(CENTER_ID, CLASSIFY_ID, REFINE_ID, MRA_ID)
	val averagingIds = newModeIds + LEGACY_ID

	/** Calculate reconstruction, Ab-initio, and Reference-based. */
	val reconstructionFamilyIds = setOf(
		TomographyReferenceFreeRefinementNodeConfig.ID,
		TomographyInitialRefinementNodeConfig.ID,
		TomographyReferenceBasedRefinementNodeConfig.ID
	)

	/** Blocks that may sit immediately after the combined legacy SVA block. */
	val legacyDownstreamIds = reconstructionFamilyIds + setOf(
		TomographyClassSelectionNodeConfig.ID,
		LEGACY_ID
	)

	/** After centering: classification (0 → 1) or the reconstruction family. */
	val centerDownstreamIds = reconstructionFamilyIds + CLASSIFY_ID

	/** After classification: refine (1 → 2), Class Selection, or the reconstruction family. */
	val classifyDownstreamIds = reconstructionFamilyIds + setOf(REFINE_ID, TomographyClassSelectionNodeConfig.ID)

	/** After Class Selection: the same reconstruction off-ramps as centering and classification. */
	val classSelectionDownstreamIds = reconstructionFamilyIds

	fun isAveraging(nodeId: String): Boolean =
		nodeId in averagingIds

	fun isNewMode(nodeId: String): Boolean =
		nodeId in newModeIds

	fun isLegacyDownstream(nodeId: String): Boolean =
		nodeId in legacyDownstreamIds

	fun isReconstructionFamily(nodeId: String): Boolean =
		nodeId in reconstructionFamilyIds

	fun isCenterDownstream(nodeId: String): Boolean =
		nodeId in centerDownstreamIds

	fun isClassifyDownstream(nodeId: String): Boolean =
		nodeId in classifyDownstreamIds

	fun isClassSelectionDownstream(nodeId: String): Boolean =
		nodeId in classSelectionDownstreamIds

	/** Classify / refine / MRA: stay in the SVA cycle (classify can also feed the reconstruction family). */
	fun isCycleInternal(nodeId: String): Boolean =
		nodeId == CLASSIFY_ID || nodeId == REFINE_ID || nodeId == MRA_ID

	fun modeFor(nodeId: String): String? =
		when (nodeId) {
			CENTER_ID -> "0"
			CLASSIFY_ID -> "1"
			REFINE_ID -> "2"
			MRA_ID -> "3"
			else -> null
		}

	fun formatClassSelection(included: Collection<Int>, referenceClassNum: Int): String {
		val unique = included.toSet()
		val ref = referenceClassNum.takeIf { it in unique } ?: unique.minOrNull() ?: return ""
		val rest = unique.filter { it != ref }.sorted()
		return (listOf(ref) + rest).joinToString(",")
	}

	fun parseClassSelection(raw: String?): Pair<List<Int>, Int?> {
		val nums = parseClassSelectionOrder(raw)
		if (nums.isEmpty()) {
			return emptyList<Int>() to null
		}
		return nums.sorted() to nums.first()
	}

	/** Reference first, then the remaining included classes — the order 3DAVG writes refined averages. */
	fun parseClassSelectionOrder(raw: String?): List<Int> {
		if (raw.isNullOrBlank()) {
			return emptyList()
		}
		val seen = linkedSetOf<Int>()
		for (part in raw.split(',')) {
			val n = part.trim().toIntOrNull() ?: continue
			if (n > 0) {
				seen.add(n)
			}
		}
		return seen.toList()
	}

	fun refinedFileIndex(classNum: Int, selectionOrder: List<Int>): Int {
		val idx = selectionOrder.indexOf(classNum)
		return if (idx >= 0) idx else classNum - 1
	}

	/** Map displayed / original class ids onto 1-based refined file indices. */
	fun compactedClassNums(included: Collection<Int>, selectionOrder: List<Int>): List<Int> =
		included.map { refinedFileIndex(it, selectionOrder) + 1 }
			.filter { it > 0 }
			.distinct()
			.sorted()
}
