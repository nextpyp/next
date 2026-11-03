package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleClass3dSelectionService {

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inRefinements: CommonJobData.DataId, args: SingleParticleClass3dSelectionArgs): SingleParticleClass3dSelectionData

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleClass3dSelectionArgs?): SingleParticleClass3dSelectionData

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleClass3dSelectionData

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/getClasses")
	suspend fun getClasses(jobId: String): Class3dSelectionCatalog

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/getSelection")
	suspend fun getSelection(jobId: String): Class3dSelectionState

	@KVBindingRoute("node/${SingleParticleClass3dSelectionNodeConfig.ID}/setSelection")
	suspend fun setSelection(jobId: String, iteration: Int, excludedClassNums: List<Int>): Class3dSelectionState
}


@KVService
interface ITomographyClass3dSelectionService {

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inMovieRefinements: CommonJobData.DataId, args: TomographyClass3dSelectionArgs): TomographyClass3dSelectionData

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyClass3dSelectionArgs?): TomographyClass3dSelectionData

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyClass3dSelectionData

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/getClasses")
	suspend fun getClasses(jobId: String): Class3dSelectionCatalog

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/getSelection")
	suspend fun getSelection(jobId: String): Class3dSelectionState

	@KVBindingRoute("node/${TomographyClass3dSelectionNodeConfig.ID}/setSelection")
	suspend fun setSelection(jobId: String, iteration: Int, excludedClassNums: List<Int>): Class3dSelectionState
}


@Serializable
data class SingleParticleClass3dSelectionArgs(
	val values: ArgValuesToml
)

@Serializable
data class TomographyClass3dSelectionArgs(
	val values: ArgValuesToml
)

@Serializable
data class SingleParticleClass3dSelectionData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleClass3dSelectionArgs>,
	val imageURL: String,
	val excludedClassNums: List<Int> = emptyList(),
	val selectedIteration: Int? = null,
	val numParticles: Long? = null,
	val selectedClassNums: List<Int> = emptyList()
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class TomographyClass3dSelectionData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyClass3dSelectionArgs>,
	val imageURL: String,
	val excludedClassNums: List<Int> = emptyList(),
	val selectedIteration: Int? = null,
	val numParticles: Long? = null,
	val selectedClassNums: List<Int> = emptyList()
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}

@Serializable
data class Class3dClassInfoData(
	val classNum: Int,
	val particleCount: Int,
	val particleFraction: Double,
	val resolutionAngstrom: Double?
)

@Serializable
data class Class3dIterationData(
	val iteration: Int,
	val classes: List<Class3dClassInfoData>
)

@Serializable
data class Class3dSelectionCatalog(
	val upstreamJobId: String,
	val iterations: List<Class3dIterationData>
)

@Serializable
data class Class3dSelectionState(
	val iteration: Int,
	val excludedClassNums: List<Int>,
	val includedCount: Int,
	val totalCount: Int,
	val statusMessage: String? = null,
	val stale: Boolean = false,
	val hasFinishedOutput: Boolean = false,
	val numParticles: Long = 0
)
