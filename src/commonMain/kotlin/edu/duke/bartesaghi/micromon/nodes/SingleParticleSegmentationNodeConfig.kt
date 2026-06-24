package edu.duke.bartesaghi.micromon.nodes


object SingleParticleSegmentationNodeConfig : NodeConfig {

	const val ID = "sp-segmentation"

	override val id = ID
	override val configId = "spr_segment"
	override val name = "Segmentation"
	override val hasFiles = true
	override val status = NodeConfig.NodeStatus.Preview

	val inMicrographs = NodeConfig.Data("inMicrographs", NodeConfig.Data.Type.Micrographs)
	val segmentation = NodeConfig.Data("segmentation", NodeConfig.Data.Type.Segmentation)

	override val inputs = listOf(inMicrographs)
	override val outputs = listOf(segmentation)
}
