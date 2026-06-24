package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.nodes.SingleParticleParticlesEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface ISingleParticleParticlesEvalService {

	@KVBindingRoute("node/${SingleParticleParticlesEvalNodeConfig.ID}/addNode")
	suspend fun addNode(userId: String, projectId: String, inData: CommonJobData.DataId, args: SingleParticleParticlesEvalArgs): SingleParticleParticlesEvalData

	@KVBindingRoute("node/${SingleParticleParticlesEvalNodeConfig.ID}/edit")
	suspend fun edit(jobId: String, args: SingleParticleParticlesEvalArgs?): SingleParticleParticlesEvalData

	@KVBindingRoute("node/${SingleParticleParticlesEvalNodeConfig.ID}/get")
	suspend fun get(jobId: String): SingleParticleParticlesEvalData

	@KVBindingRoute("node/${SingleParticleParticlesEvalNodeConfig.ID}/getArgs")
	suspend fun getArgs(): String /* Args but serialized */
}


@Serializable
data class SingleParticleParticlesEvalArgs(
	val values: ArgValuesToml
) {

	fun particlesList(jobId: String): ParticlesList =
		ParticlesList.autoParticles2D(jobId)
}


@Serializable
data class SingleParticleParticlesEvalData(
	override val common: CommonJobData,
	val args: JobArgs<SingleParticleParticlesEvalArgs>,
	val imageUrl: String,
	val numParticles: Long
) : JobData {
	override fun isChanged() = args.hasNext()
	override fun finishedArgValues() = args.finished?.values
	override fun nextArgValues() = args.next?.values
}
