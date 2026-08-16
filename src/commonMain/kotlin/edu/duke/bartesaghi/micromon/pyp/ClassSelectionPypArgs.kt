package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.nodes.SingleParticleClassSelectionNodeConfig


object ClassSelectionPypArgs {

	const val BLOCK_ID = "spr_class_select"

	init {
		check(BLOCK_ID == SingleParticleClassSelectionNodeConfig.configId)
	}

	val rankerGroup = ArgGroup(
		groupId = "select_ranker",
		name = "Class ranker",
		description = "Automatic 2D class selection with relion_class_ranker"
	)

	val metadataGroup = ArgGroup(
		groupId = "select_metadata",
		name = "Metadata",
		description = "Select particles or classes from Relion metadata values"
	)

	val duplicatesGroup = ArgGroup(
		groupId = "select_duplicates",
		name = "Duplicates",
		description = "Remove duplicate particles"
	)

	val filamentsGroup = ArgGroup(
		groupId = "select_filaments",
		name = "Filaments",
		description = "Select filaments from the bi-hierarchical dendrogram"
	)

	val block = Block(
		blockId = BLOCK_ID,
		name = "Class Selection",
		description = "Relion Subset selection: class ranker, metadata, duplicates, and filaments",
		groupIds = listOf(rankerGroup.groupId, metadataGroup.groupId, duplicatesGroup.groupId, filamentsGroup.groupId)
	)

	val classRanker = Arg(
		groupId = rankerGroup.groupId,
		argId = "class_ranker",
		name = "Automatically select 2D classes",
		description = "Run relion_class_ranker after 2D classification and include classes at or above the score threshold",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false)
	)

	val minScore = Arg(
		groupId = rankerGroup.groupId,
		argId = "min_score",
		name = "Minimum threshold for auto-selection",
		description = "Include classes with rlnClassScore at or above this value (0 = poor, 1 = excellent)",
		type = ArgType.TFloat(),
		default = ArgValue.VFloat(0.15),
		condition = ArgCondition(classRanker.argId, listOf("true"))
	)

	val minParticles = Arg(
		groupId = rankerGroup.groupId,
		argId = "min_particles",
		name = "Select at least this many particles",
		description = "If positive, select at least this many particles even if some class scores are below the threshold (−1 = off)",
		type = ArgType.TInt(),
		default = ArgValue.VInt(-1L),
		condition = ArgCondition(classRanker.argId, listOf("true"))
	)

	val minClasses = Arg(
		groupId = rankerGroup.groupId,
		argId = "min_classes",
		name = "Select at least this many classes",
		description = "If positive, select at least this many classes even if some scores are below the threshold (−1 = off)",
		type = ArgType.TInt(),
		default = ArgValue.VInt(-1L),
		condition = ArgCondition(classRanker.argId, listOf("true"))
	)

	val recenter = Arg(
		groupId = rankerGroup.groupId,
		argId = "recenter",
		name = "Re-center the class averages",
		description = "Automatically center selected 2D class averages",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false),
		condition = ArgCondition(classRanker.argId, listOf("true"))
	)

	val regroup = Arg(
		groupId = rankerGroup.groupId,
		argId = "regroup",
		name = "Regroup the particles",
		description = "Group particles from multiple micrographs when per-micrograph groups would be too small",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false),
		condition = ArgCondition(classRanker.argId, listOf("true"))
	)

	val nrGroups = Arg(
		groupId = rankerGroup.groupId,
		argId = "nr_groups",
		name = "Approximate number of groups",
		description = "Target number of particle groups when regrouping",
		type = ArgType.TInt(),
		default = ArgValue.VInt(5L),
		condition = ArgCondition(regroup.argId, listOf("true"))
	)

	val selectMetadata = Arg(
		groupId = metadataGroup.groupId,
		argId = "enable",
		name = "Select based on metadata values",
		description = "Keep particles or classes whose chosen Relion metadata label falls in the given range",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false)
	)

	val metadataLabel = Arg(
		groupId = metadataGroup.groupId,
		argId = "label",
		name = "Metadata label for subset selection",
		description = "Relion star column to threshold, e.g. rlnEstimatedResolution or rlnClassDistribution",
		type = ArgType.TStr(),
		default = ArgValue.VStr("rlnEstimatedResolution"),
		condition = ArgCondition(selectMetadata.argId, listOf("true"))
	)

	val metadataMin = Arg(
		groupId = metadataGroup.groupId,
		argId = "min",
		name = "Minimum metadata value",
		description = "Lower bound for the selected metadata label",
		type = ArgType.TFloat(),
		default = ArgValue.VFloat(-9999.0),
		condition = ArgCondition(selectMetadata.argId, listOf("true"))
	)

	val metadataMax = Arg(
		groupId = metadataGroup.groupId,
		argId = "max",
		name = "Maximum metadata value",
		description = "Upper bound for the selected metadata label",
		type = ArgType.TFloat(),
		default = ArgValue.VFloat(9999.0),
		condition = ArgCondition(selectMetadata.argId, listOf("true"))
	)

	val removeDuplicates = Arg(
		groupId = duplicatesGroup.groupId,
		argId = "enable",
		name = "Remove duplicates",
		description = "Discard particles closer than the minimum inter-particle distance",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false)
	)

	val duplicateDistance = Arg(
		groupId = duplicatesGroup.groupId,
		argId = "min_distance",
		name = "Minimum inter-particle distance (A)",
		description = "Particles closer than this distance are treated as duplicates",
		type = ArgType.TFloat(),
		default = ArgValue.VFloat(30.0),
		condition = ArgCondition(removeDuplicates.argId, listOf("true"))
	)

	val selectFilaments = Arg(
		groupId = filamentsGroup.groupId,
		argId = "enable",
		name = "Select filaments by dendrogram",
		description = "Run FilamentTools and write subset star files from dendrogram branches",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false)
	)

	val dendrogramThreshold = Arg(
		groupId = filamentsGroup.groupId,
		argId = "threshold",
		name = "Dendrogram threshold",
		description = "Cut height for the filament-type dendrogram (0–1). Lower values produce more clusters. After the first run, later jobs can try other thresholds quickly.",
		type = ArgType.TFloat(),
		default = ArgValue.VFloat(0.85),
		condition = ArgCondition(selectFilaments.argId, listOf("true"))
	)

	val minClassSize = Arg(
		groupId = filamentsGroup.groupId,
		argId = "min_class_size",
		name = "Minimum class size",
		description = "Positive values write subset star files for dendrogram branches at this size threshold",
		type = ArgType.TInt(),
		default = ArgValue.VInt(-1L),
		condition = ArgCondition(selectFilaments.argId, listOf("true"))
	)

	val groups = listOf(rankerGroup, metadataGroup, duplicatesGroup, filamentsGroup)

	val args = listOf(
		classRanker, minScore, minParticles, minClasses, recenter, regroup, nrGroups,
		selectMetadata, metadataLabel, metadataMin, metadataMax,
		removeDuplicates, duplicateDistance,
		selectFilaments, dendrogramThreshold, minClassSize
	)

	fun mergeInto(base: Args): Args {
		if (base.block(BLOCK_ID) != null) {
			return base
		}
		return Args(
			blocks = base.blocks + block,
			groups = base.groups + groups,
			args = base.args + args
		)
	}
}
