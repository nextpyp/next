package edu.duke.bartesaghi.micromon.nodes


interface NodeConfig {

	class Data(
		/** Should be unique among the in or out data for this node. */
		val id: String,
		val type: Type
	) {

		val name: String get() = type.displayName

		/**
		 * All data types that can be in/out parameters of a job
		 */
		enum class Type(val displayName: String) {

			/** Raw movies from the microscope */
			Movies("Movies"),

			/** Raw movies from the microscope, at multiple different tilts */
			TiltSeries("Tilt-series"),

			/** Single images created from aligning and processing the movies */
			Micrographs("Micrographs"),

			/** 3D voxel fields constructed from tilt series */
			Tomograms("Tomograms"),

			/** A single refinement */
			Refinement("Particles"),

			/** Multiple refinements */
			Refinements("Particles"),

			/** A single movie refinement */
			MovieRefinement("Particles"),

			/** Multiple movie refinements */
			MovieRefinements("Particles"),

			/**
			 * Relion Refine3D / InitialModel / M-core particle refinements.
			 *
			 * Shared port type so Relion refine and M-core can chain on matching ports.
			 * Forbidden pairs are enforced in NodeConfigs.isCompatibleConnection and the
			 * corresponding addNode services:
			 * - Relion initial refinement → M-core (not allowed)
			 * - M-core → Relion refinement (not allowed)
			 * - Sub-tomogram averaging → Relion refinement (not allowed)
			 * Allowed: Relion refinement → M-core, and M-core → M-core.
			 * Native nextPYP 3D refinement / Calculate reconstruction feed Relion via
			 * [MovieRefinements], not this type.
			 */
			RelionMovieRefinements("Particles"),

			/**
			 * SPA Relion InitialModel / Refine3D / helical inimodel2d particle refinements.
			 *
			 * Distinct from [Refinements] so Relion 3D initial reference cannot chain to
			 * itself or to Class2D / nextPYP refine blocks — only to Relion refinement.
			 * Relion helical reconstruction also uses this type so it can feed Relion refinement.
			 */
			RelionRefinements("Particles"),

			/** A single movie refinement classes */
			MovieRefinementsClasses("Particle classes"),

			/** A single movie frame refinements */
			MovieFrameRefinement("Frames"),

			/** Mutiple movie frame refinements */
			MovieFrameRefinements("Frames"),

			/** A single movie frame refinements */
			MovieFrameAfterRefinement("Frames"),

			/** Mutiple movie frame refinements */
			MovieFrameAfterRefinements("Frames"),

			/** Particle coordinates from Phoenix a parquet file */
			ParticlesParquet("Particles (parquet)"),

			/** A trained model for picking particles */
			ParticlesModel("Particles model"),

			/** A trained model for picking particles (single-particle) */
			SingleParticleParticlesModel("Particles model"),

			/** A trained model for denoising (tomography) */
			DenoisingModel("Denoising model"),

			/** A trained model for MissAlign (tomography) */
			MissAlignModel("MissAlign model"),

			/** A trained model for denoising (single-particle) */
			SingleParticleDenoisingModel("Denoising model"),

			/** A trained model for DRGN */
			DrgnModel("DRGN model"),

			/** A trained model for DRGN */
			DrgnParticles("DRGN particles"),

			/** A trained model for MiLoPYP */
			MiloModel("MiLoPYP model"),

			/** A trained model for MiLoPYP */
			MiloCoordinates("MiLoPYP particles"),

			/** Segmentation model for open surfaces */
			SegmentationOpen("Segmentation (open)"),

			/** Segmentation model for closed surfaces */
			SegmentationClosed("Segmentation (closed)"),

			/** Segmented micrographs (single-particle) */
			Segmentation("Segmentation")
		}
	}

	enum class NodeType {
		SingleParticleRawData,
		TomographyRawData
	}

	enum class NodeStatus {
		/** an old, retired node: only supported on existing projects, but not new ones */
		Legacy,
		/** normal everyday nodes, ready for production use */
		Regular,
		/** a new, in-development node, not ready for general use just yet */
		Preview
	}

	/**
	 * Should be unique over all nodes
	 */
	val id: String

	/**
	 * The block identifier used in the pyp_config.toml file
	 */
	val configId: String

	val name: String
	val enabled: Boolean get() = true
	val hasFiles: Boolean
	val type: NodeType? get() = null
	val status: NodeStatus get() = NodeStatus.Regular
	val inputs: List<Data>
	val outputs: List<Data>

	/**
	 * True if only one input should be used at a time,
	 * False if all inputs are used
	 */
	val inputsExclusive: Boolean get() = true

	fun getInputOrThrow(id: String) =
		inputs.find { id == it.id }
			?: throw NoSuchElementException("no data input with id $id in node ${this.id}")

	fun getOutputOrThrow(id: String) =
		findOutput(id)
			?: throw NoSuchElementException("no data output with id $id in node ${this.id}")

	/**
	 * Like [getOutputOrThrow], but returns null instead of throwing.
	 *
	 * Persisted links reference output ids that may have been removed by a later release,
	 * so callers rebuilding saved links should tolerate a missing port rather than fail.
	 */
	fun findOutput(id: String): Data? =
		outputs.find { id == it.id }

	fun singleOutputOrThrow() =
		outputs
			.takeIf { it.size == 1 }
			?.let { it[0] }
			?: throw IllegalStateException("can't pick single output, node ${this.id} has ${outputs.size} outputs")

	fun findInputs(dataType: Data.Type) =
		inputs.filter { it.type == dataType }

	fun findInputs(data: Data) = findInputs(data.type)
}
