package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.TomographyEasymodeEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.ArgValuesToml
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ITomographyEasymodeEvalService {

	@KVBindingRoute("node/${TomographyEasymodeEvalNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: TomographyEasymodeEvalArgs): TomographyEasymodeEvalData

	@KVBindingRoute("node/${TomographyEasymodeEvalNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: TomographyEasymodeEvalArgs?): TomographyEasymodeEvalData

	@KVBindingRoute("node/${TomographyEasymodeEvalNodeConfig.ID}/get")
	suspend fun get(jobId: String): TomographyEasymodeEvalData

	@KVBindingRoute("node/${TomographyEasymodeEvalNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class TomographyEasymodeEvalArgs(
	val values: ArgValuesToml,
	val filter: String?,
	val filterCombo: String? = null
) {

	fun particlesList(jobId: String): ParticlesList =
		ParticlesList.autoParticles3D(jobId)
}


@Serializable
data class TomographyEasymodeEvalData(
	override val common: CommonJobData,
	val args: JobArgs<TomographyEasymodeEvalArgs>,
	val imageUrl: String,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
