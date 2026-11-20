package edu.duke.bartesaghi.micromon.nodes


object TomographyMissAlignInferNodeConfig : NodeConfig {

	const val ID = "tomo-missalign-infer"

	override val id = ID
	override val configId = "tomo_missalign_infer"
	override val name = "MissAlign (infer)"
	override val hasFiles = true

	val tomograms = NodeConfig.Data("tomograms", NodeConfig.Data.Type.Tomograms)
	/** Optional: wire MissAlign (train) for custom models; leave unconnected to use pretrained. */
	val inModel = NodeConfig.Data("model", NodeConfig.Data.Type.MissAlignModel)
	val outTomograms = NodeConfig.Data("outTomograms", NodeConfig.Data.Type.Tomograms)

	override val inputs = listOf(tomograms, inModel)
	override val outputs = listOf(outTomograms)
}