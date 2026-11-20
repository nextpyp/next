package edu.duke.bartesaghi.micromon.nodes


object TomographyMissAlignTrainNodeConfig : NodeConfig {

	const val ID = "tomo-missalign-train"

	override val id = ID
	override val configId = "tomo_missalign_train"
	override val name = "MissAlign (train)"
	override val hasFiles = true

	val tomograms = NodeConfig.Data("inTomograms", NodeConfig.Data.Type.Tomograms)
	val model = NodeConfig.Data("model", NodeConfig.Data.Type.MissAlignModel)

	override val inputs = listOf(tomograms)
	override val outputs = listOf(model)
}