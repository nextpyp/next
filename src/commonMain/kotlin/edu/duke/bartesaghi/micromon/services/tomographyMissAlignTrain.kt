package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyMissAlignTrainNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyMissAlignTrainService {

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inTomograms: CommonJobData.DataId, args: TomographyMissAlignTrainArgs): TomographyMissAlignTrainData

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyMissAlignTrainArgs?): TomographyMissAlignTrainData

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyMissAlignTrainData

	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */

	/** Training curves written by pyp to train/missalign_metrics.json, or null before the first epoch finishes. */
	@KVBindingRoute("node/${TomographyMissAlignTrainNodeConfig.ID}/trainingMetrics")
	suspend fun trainingMetrics(jobId: String): Option<MissAlignTrainingMetrics>


	companion object {

		fun trainResultsPath(jobId: String): String =
			"/kv/node/${TomographyMissAlignTrainNodeConfig.ID}/$jobId/train_results"
	}
}


@Serializable
data class TomographyMissAlignTrainArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
)

@Serializable
data class TomographyMissAlignTrainData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyMissAlignTrainArgs>,
	val imageUrl: String
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

/**
 * What miss-alignment reports while training, one entry per training iteration.
 * Per-epoch lists all have the same length as [MissAlignTrainingIteration.epochs];
 * a null marks a value Lightning did not log for that epoch.
 */
@Serializable
data class MissAlignTrainingMetrics(
	val iterations: List<MissAlignTrainingIteration>,
	val totalIterations: Int? = null
)

@Serializable
data class MissAlignTrainingIteration(
	val iteration: Int,
	val label: String = "",
	val epochs: List<Int> = emptyList(),
	val steps: List<Long> = emptyList(),
	/** total loss = triplet loss + precision regularization */
	val trainLoss: List<Double?> = emptyList(),
	val tripletLoss: List<Double?> = emptyList(),
	val precisionReg: List<Double?> = emptyList(),
	/** mean network score for correctly aligned patches (lower is better) */
	val scoreAligned: List<Double?> = emptyList(),
	/** mean network score for deliberately misaligned patches */
	val scoreMisaligned: List<Double?> = emptyList(),
	val meanPrecision: List<Double?> = emptyList(),
	val learningRate: List<Double?> = emptyList(),
	/** alignment run with this iteration's network on the training tilt-series */
	val tiltSeries: List<MissAlignTrainingTiltSeries> = emptyList()
)

@Serializable
data class MissAlignTrainingTiltSeries(
	val name: String,
	val initialLoss: Double,
	val finalLoss: Double,
	val steps: Int = 0
)
