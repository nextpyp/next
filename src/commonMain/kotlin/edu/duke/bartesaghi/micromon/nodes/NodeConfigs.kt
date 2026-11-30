package edu.duke.bartesaghi.micromon.nodes


object NodeConfigs {

	val nodes = listOf(
		SingleParticleRawDataNodeConfig,
		SingleParticleMergeDataNodeConfig,
		SingleParticleMergeParticlesNodeConfig,
		SingleParticleRelionDataNodeConfig,
		SingleParticleImportDataNodeConfig,
		SingleParticleSessionDataNodeConfig,
		SingleParticlePreprocessingNodeConfig,
		SingleParticlePurePreprocessingNodeConfig,
		SingleParticleDenoisingNodeConfig,
		SingleParticleDenoisingTrainingNodeConfig,
		SingleParticleDenoisingEvalNodeConfig,
		SingleParticleSegmentationNodeConfig,
		SingleParticlePrismPypNodeConfig,
		SingleParticlePickingNodeConfig,
		SingleParticleParticlesTrainNodeConfig,
		SingleParticleParticlesEvalNodeConfig,
		SingleParticleDrgnNodeConfig,
		SingleParticleCoarseRefinementNodeConfig,
		SingleParticleClass2dRefinementNodeConfig,
		SingleParticleRelionExtractNodeConfig,
		SingleParticleClassSelectionNodeConfig,
		SingleParticleClass3dSelectionNodeConfig,
		SingleParticleHelixInimodel2dNodeConfig,
		SingleParticleInitialRefineRelionNodeConfig,
		SingleParticleRelionClass3dNodeConfig,
		SingleParticleRelionRefinementNodeConfig,
		SingleParticleRelionCtfRefineNodeConfig,
		SingleParticleRelionPolishNodeConfig,
		SingleParticleMcoreRefineNodeConfig,
		SingleParticleFineRefinementNodeConfig,
		SingleParticleFlexibleRefinementNodeConfig,
		SingleParticlePostprocessingNodeConfig,
		SingleParticleMaskingNodeConfig,
		SingleParticleImageHandlerNodeConfig,
		SingleParticleHelixToolboxNodeConfig,
		SingleParticleStackHandlerNodeConfig,
		Tomography3DAVGNodeConfig,
		TomographySvaCenterNodeConfig,
		TomographySvaClassifyNodeConfig,
		TomographySvaRefineNodeConfig,
		TomographySvaMraNodeConfig,
		TomographyClassSelectionNodeConfig,
		TomographyClass3dSelectionNodeConfig,
		TomographyRawDataNodeConfig,
		TomographyMergeDataNodeConfig,
		TomographyMergeParticlesNodeConfig,
		TomographyRelionDataNodeConfig,
		TomographyImportDataNodeConfig,
		TomographyImportDataPureNodeConfig,
		TomographySessionDataNodeConfig,
		TomographyPreprocessingNodeConfig,
		TomographyPurePreprocessingNodeConfig,
		TomographyWarpPreprocessingNodeConfig,
		TomographyRelionRefinementNodeConfig,
		TomographyRelionClass3dNodeConfig,
		TomographyInitialRefineRelionNodeConfig,
		TomographyMcoreRefineNodeConfig,
		TomographyDenoisingTrainingNodeConfig,
		TomographyDenoisingEvalNodeConfig,
		TomographyMissAlignTrainNodeConfig,
		TomographyMissAlignInferNodeConfig,
		TomographyPickingNodeConfig,
		TomographySegmentationOpenNodeConfig,
		TomographySegmentationClosedNodeConfig,
		TomographyPickingOpenNodeConfig,
		TomographyPickingClosedNodeConfig,
		TomographyStackExtractNodeConfig,
		TomographySubvolExtractNodeConfig,
		TomographyMiloTrainNodeConfig,
		TomographyMiloEvalNodeConfig,
		TomographyParticlesTrainNodeConfig,
		TomographyParticlesEvalNodeConfig,
		TomographyFulltiltEvalNodeConfig,
		TomographyEasymodeEvalNodeConfig,
		TomographyDrgnTrainNodeConfig,
		TomographyDrgnEvalNodeConfig,
		TomographyDrgnEvalVolsNodeConfig,
		TomographyDrgnFilteringNodeConfig,
		TomographyInitialRefinementNodeConfig,
		TomographyReferenceFreeRefinementNodeConfig,
		TomographyReferenceBasedRefinementNodeConfig,
		TomographyNewCoarseRefinementNodeConfig,
		TomographyNewCoarseClassificationNodeConfig,
		TomographyCoarseRefinementNodeConfig,
		TomographyFineRefinementNodeConfig,
		TomographyMovieCleaningNodeConfig,
		TomographyFlexibleRefinementNodeConfig,
		TomographyAfterFlexibleRefinementNodeConfig
	).apply {

		// make sure all the node IDs are unique
		val ids = HashSet<String>()
		val duplicatedIds = this.map { it.id }
			.filter { !ids.add(it) }
			.toSet()
		if (duplicatedIds.isNotEmpty()) {
			throw Error("Node IDs should be unique! Duplicated ids: $duplicatedIds")
		}

		BlockStage.assertCovers(this)
	}

	private val nodesLookup = nodes.associateBy { it.id }

	operator fun get(id: String): NodeConfig? =
		nodesLookup[id]

	/**
	 * Type-only lookup of nodes whose inputs match [data]'s type.
	 * Does **not** apply cross-type bridges or forbidden pairs — prefer
	 * [findCompatibleConsumers] / [isCompatibleConnection] for wiring UI and workflows.
	 */
	fun findNodesUsing(data: NodeConfig.Data): List<Pair<NodeConfig,List<NodeConfig.Data>>> =
		nodes.mapNotNull { nodeConfig ->
			val matchingInputs = nodeConfig.findInputs(data)
			if (matchingInputs.isNotEmpty()) {
				nodeConfig to matchingInputs
			} else {
				null
			}
		}

	/**
	 * Whether [outData] from [outNodeConfig] can feed [inData] on [inNodeConfig].
	 *
	 * Exact type match, plus intentional cross-type bridges, minus forbidden pairs:
	 * - Allowed: Relion refinement → M-core, M-core → M-core
	 * - Forbidden: Relion initial refinement / Class3D → M-core, M-core → Relion refinement
	 *   (SPA and tomo). SPA M-core also cannot follow 3D Class Selection, CTF refine, Polish,
	 *   or helical reconstruction, and does not feed Relion blocks or Particle Extraction.
	 * - Relion refinement / Class3D (tomo) only after native 3D refinement, Calculate reconstruction,
	 *   or Particle Stack Extraction (or Relion 3D initial reference / Relion refinement / Relion Class3D).
	 *   Not after Sub-tomogram averaging.
	 * - Particle Stack Extraction only feeds Relion 3D initial reference, Relion refinement,
	 *   Relion 3D classification, and tomoDRGN (train-vae). Its output port is MovieRefinement;
	 *   those inputs are MovieRefinements, so that pair is a cross-type bridge.
	 * - tomoDRGN (train-vae) only follows Particle Stack Extraction, not refinement blocks
	 * - Masking follows Relion 3D initial reference, Relion refinement, Relion 3D classification,
	 *   and M-core. Map operations and Helix toolbox follow those, Relion helical reconstruction,
	 *   SPA Class Selection, and 2D Classification.
	 *   Post-processing follows Relion refinement and M-core, not Relion 3D
	 *   classification or Relion 3D initial reference.
	 *   Those outputs are RelionRefinements / RelionMovieRefinements.
	 * - Forbidden: Relion 3D initial reference → Relion 3D initial reference (SPA and tomo)
	 * - Allowed: Relion helical reconstruction only after 2D Classification, Class Selection,
	 *   or Stack operations
	 * - SPA Relion CTF refine / Polish only after Relion Refine3D, CtfRefine, or Polish
	 * - Forbidden: SPA 2D Classification / Class Selection / Relion 3D initial reference
	 *   after native Particle refinement, Particle filtering, or Movie refinement
	 * - SPA 2D Classification only feeds another 2D Classification, Class Selection,
	 *   Map operations, Helix toolbox, or Stack operations
	 * - SPA Class Selection and Stack operations only feed 2D Classification, Particle Extraction,
	 *   Relion 3D initial reference, Relion 3D classification, Relion refinement,
	 *   Relion helical reconstruction, Map operations, or Helix toolbox (no nested Class Selection).
	 *   Class Selection can also feed Stack operations. Map operations and Helix toolbox have no outputs.
	 * - SPA 3D Class Selection only after Relion 3D classification, and only feeds
	 *   Relion refinement, Relion 3D classification, or Particle Extraction
	 * - Tomography 3D Class Selection only after Relion 3D classification, and only feeds
	 *   Relion refinement, Relion 3D classification, or Particle Stack Extraction
	 * - SPA particle sources (Particle Picking, or particles imported from nextPYP) feed
	 *   Particle Extraction, but not 2D Classification or Relion 3D initial reference /
	 *   classification / refinement
	 * - SPA Particle Extraction after a particle source, Class Selection, Stack operations,
	 *   Relion refinement, Relion 3D classification, 3D Class Selection, Relion CTF refinement,
	 *   or a native refinement (Particle refinement, Particle filtering, Movie refinement).
	 *   It feeds 2D Classification, Relion 3D initial reference / classification / refinement,
	 *   and cryoDRGN (Continuous Heterogeneity).
	 * - cryoDRGN (Continuous Heterogeneity) only follows Particle Extraction
	 * - Particle Stack Extraction also accepts Relion refinement, Relion 3D classification,
	 *   and 3D Class Selection (RelionMovieRefinements → MovieRefinements)
	 * - Tomography Class Selection does not feed Particle Stack Extraction or
	 *   Sub-volume Extraction
	 * - Tomography Class Selection after legacy Sub-tomogram averaging (needed so that
	 *   combined SVA can still subset classes before reconstruction)
	 * - Legacy Sub-tomogram averaging only feeds Class Selection, Calculate reconstruction,
	 *   another legacy SVA, Reference-based refinement, or Ab-initio reconstruction
	 * - Calculate reconstruction / Ab-initio / Reference-based after SVA centering,
	 *   SVA classification, Class Selection, or legacy Sub-tomogram averaging
	 * - STA centering only after Sub-volume Extraction
	 * - Sub-volume Extraction only feeds STA centering
	 * - Particle Stack Extraction only feeds Relion 3D initial reference, Relion refinement,
	 *   and Relion 3D classification
	 * - Centering only feeds classification or the reconstruction family
	 * - Classification only feeds refine or the reconstruction family
	 * - Class Selection only feeds the reconstruction family (same off-ramps as
	 *   centering and classification)
	 * - New SVA modes follow 0 → 1 → 2 → 3 → 1; no centering → centering
	 * - Refine / MRA only connect to other new SVA modes
	 * (Mirrored by the M-core and Relion refinement addNode services.)
	 */
	/** SPA blocks whose output is picked (not yet extracted) particles. */
	private fun isSpParticleSource(nodeConfig: NodeConfig): Boolean =
		nodeConfig.id == SingleParticlePickingNodeConfig.ID
			|| nodeConfig.id == SingleParticleMergeParticlesNodeConfig.ID

	/** SPA native nextPYP 3D refinements (poses in pyp parfiles, not Relion STARs). */
	private fun isSpNativeRefinement(nodeConfig: NodeConfig): Boolean =
		nodeConfig.id == SingleParticleCoarseRefinementNodeConfig.ID
			|| nodeConfig.id == SingleParticleFineRefinementNodeConfig.ID
			|| nodeConfig.id == SingleParticleFlexibleRefinementNodeConfig.ID

	fun isCompatibleConnection(
		outNodeConfig: NodeConfig,
		outData: NodeConfig.Data,
		inNodeConfig: NodeConfig,
		inData: NodeConfig.Data
	): Boolean {
		// Relion refinement / Class3D only after native 3D refinement / Calculate reconstruction,
		// Particle Stack Extraction, Relion 3D initial reference, Relion refinement, or Relion Class3D.
		// Forbidden: Sub-tomogram averaging → Relion, M-core → Relion, picking → Relion, etc.
		if (inNodeConfig.id == TomographyRelionRefinementNodeConfig.ID
			|| inNodeConfig.id == TomographyRelionClass3dNodeConfig.ID
		) {
			if (outNodeConfig.id != TomographyNewCoarseRefinementNodeConfig.ID
				&& outNodeConfig.id != TomographyReferenceFreeRefinementNodeConfig.ID
				&& outNodeConfig.id != TomographyStackExtractNodeConfig.ID
				&& outNodeConfig.id != TomographyInitialRefineRelionNodeConfig.ID
				&& outNodeConfig.id != TomographyRelionRefinementNodeConfig.ID
				&& outNodeConfig.id != TomographyRelionClass3dNodeConfig.ID
				&& outNodeConfig.id != TomographyClass3dSelectionNodeConfig.ID
			) {
				return false
			}
		}
		// tomoDRGN (train-vae) reads the particle stacks of Particle Stack Extraction
		if (inNodeConfig.id == TomographyDrgnTrainNodeConfig.ID
			&& outNodeConfig.id != TomographyStackExtractNodeConfig.ID
		) {
			return false
		}
		// cryoDRGN reads the particle stacks (with poses) of Particle Extraction
		if (inNodeConfig.id == SingleParticleDrgnNodeConfig.ID
			&& outNodeConfig.id != SingleParticleRelionExtractNodeConfig.ID
		) {
			return false
		}
		// 3D Class Selection only after Relion 3D classification
		if (inNodeConfig.id == SingleParticleClass3dSelectionNodeConfig.ID
			&& outNodeConfig.id != SingleParticleRelionClass3dNodeConfig.ID
		) {
			return false
		}
		if (inNodeConfig.id == TomographyClass3dSelectionNodeConfig.ID
			&& outNodeConfig.id != TomographyRelionClass3dNodeConfig.ID
		) {
			return false
		}
		// Forbidden: Relion initial refinement / Class3D → M-core
		if ((outNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
				|| outNodeConfig.id == TomographyRelionClass3dNodeConfig.ID)
			&& inNodeConfig.id == TomographyMcoreRefineNodeConfig.ID
		) {
			return false
		}
		// SPA M-core only after Relion refinement or another M-core. Forbidden: Relion 3D initial
		// reference, Class3D, 3D Class Selection, CTF refine, Polish, helical reconstruction → M-core.
		if (inNodeConfig.id == SingleParticleMcoreRefineNodeConfig.ID
			&& outNodeConfig.id != SingleParticleRelionRefinementNodeConfig.ID
			&& outNodeConfig.id != SingleParticleMcoreRefineNodeConfig.ID
		) {
			return false
		}
		// SPA M-core only feeds another M-core plus the map tools handled below (masking, map
		// operations, helix toolbox, stack operations, post-processing). Forbidden: M-core →
		// Relion refinement / Class3D / initial reference / CTF refine / Polish / Particle Extraction.
		if (outNodeConfig.id == SingleParticleMcoreRefineNodeConfig.ID
			&& (inNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionCtfRefineNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionPolishNodeConfig.ID
				|| inNodeConfig.id == SingleParticleClass3dSelectionNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID)
		) {
			return false
		}
		// Forbidden: Relion 3D initial reference → another Relion 3D initial reference
		if (outNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
			&& inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
		) {
			return false
		}
		if (outNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
			&& inNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
		) {
			return false
		}
		// SPA Relion CTF refine / Polish only after Relion Refine3D, CtfRefine, or Polish
		if (inNodeConfig.id == SingleParticleRelionCtfRefineNodeConfig.ID
			|| inNodeConfig.id == SingleParticleRelionPolishNodeConfig.ID
		) {
			if (outNodeConfig.id != SingleParticleRelionRefinementNodeConfig.ID
				&& outNodeConfig.id != SingleParticleRelionCtfRefineNodeConfig.ID
				&& outNodeConfig.id != SingleParticleRelionPolishNodeConfig.ID
			) {
				return false
			}
		}
		// Relion helical reconstruction only after 2D Classification, Class Selection,
		// or Stack operations
		if (inNodeConfig.id == SingleParticleHelixInimodel2dNodeConfig.ID) {
			if (outNodeConfig.id != SingleParticleClass2dRefinementNodeConfig.ID
				&& outNodeConfig.id != SingleParticleClassSelectionNodeConfig.ID
				&& outNodeConfig.id != SingleParticleStackHandlerNodeConfig.ID
			) {
				return false
			}
		}
		// Particle Extraction after picking (or imported particles), 2D Class Selection, Stack
		// operations, a Relion 3D parent (refinement, classification, 3D class selection, CTF refinement),
		// or a native refinement (Particle refinement, Particle filtering, Movie refinement), whose
		// poses it keeps.
		if (inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID) {
			if (!isSpParticleSource(outNodeConfig)
				&& !isSpNativeRefinement(outNodeConfig)
				&& outNodeConfig.id != SingleParticleClassSelectionNodeConfig.ID
				&& outNodeConfig.id != SingleParticleStackHandlerNodeConfig.ID
				&& outNodeConfig.id != SingleParticleRelionRefinementNodeConfig.ID
				&& outNodeConfig.id != SingleParticleRelionClass3dNodeConfig.ID
				&& outNodeConfig.id != SingleParticleClass3dSelectionNodeConfig.ID
				&& outNodeConfig.id != SingleParticleRelionCtfRefineNodeConfig.ID
			) {
				return false
			}
		}
		// Tomography Class Selection does not feed Particle Stack Extraction or
		// Sub-volume Extraction. SPA Class Selection does not feed those either.
		if (outNodeConfig.id == SingleParticleClassSelectionNodeConfig.ID
			|| outNodeConfig.id == TomographyClassSelectionNodeConfig.ID
		) {
			if (inNodeConfig.id == TomographyStackExtractNodeConfig.ID
				|| inNodeConfig.id == TomographySubvolExtractNodeConfig.ID
			) {
				return false
			}
		}
		// Particle Extraction feeds 2D Classification, Relion 3D initial reference,
		// classification, and refinement, and cryoDRGN. Relion inputs are RelionRefinements.
		if (outNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID) {
			val allowedConsumer = inNodeConfig.id == SingleParticleClass2dRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleDrgnNodeConfig.ID
			if (!allowedConsumer) {
				return false
			}
			if (inData.type == outData.type) {
				return true
			}
			return outData.type == NodeConfig.Data.Type.Refinements
				&& inData.type == NodeConfig.Data.Type.RelionRefinements
		}
		// SPA 2D Classification / Class Selection / Relion 3D initial reference
		// cannot follow native nextPYP refinements
		if (inNodeConfig.id == SingleParticleClass2dRefinementNodeConfig.ID
			|| inNodeConfig.id == SingleParticleClassSelectionNodeConfig.ID
			|| inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
		) {
			if (outNodeConfig.id == SingleParticleCoarseRefinementNodeConfig.ID
				|| outNodeConfig.id == SingleParticleFineRefinementNodeConfig.ID
				|| outNodeConfig.id == SingleParticleFlexibleRefinementNodeConfig.ID
			) {
				return false
			}
		}
		// 2D Classification no longer accepts picked or imported particles; extract first
		if (inNodeConfig.id == SingleParticleClass2dRefinementNodeConfig.ID
			&& isSpParticleSource(outNodeConfig)
		) {
			return false
		}
		// Relion 3D initial reference, classification, and refinement do not follow particle picking
		// (or imported particles)
		if (isSpParticleSource(outNodeConfig)
			|| outNodeConfig.id == TomographyPickingNodeConfig.ID
		) {
			if (inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == TomographyRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == TomographyRelionRefinementNodeConfig.ID
			) {
				return false
			}
		}
		// SPA 2D Classification only feeds another 2D Classification, Class Selection,
		// Map operations, Helix toolbox, or Stack operations
		if (outNodeConfig.id == SingleParticleClass2dRefinementNodeConfig.ID) {
			if (inNodeConfig.id != SingleParticleClass2dRefinementNodeConfig.ID
				&& inNodeConfig.id != SingleParticleClassSelectionNodeConfig.ID
				&& inNodeConfig.id != SingleParticleImageHandlerNodeConfig.ID
				&& inNodeConfig.id != SingleParticleHelixToolboxNodeConfig.ID
				&& inNodeConfig.id != SingleParticleStackHandlerNodeConfig.ID
			) {
				return false
			}
		}
		// SPA Class Selection only feeds 2D Classification, Particle Extraction,
		// Relion 3D initial reference / classification / refinement, Relion
		// helical reconstruction, Map operations, Helix toolbox, or Stack operations.
		// Class Selection cannot nest.
		if (outNodeConfig.id == SingleParticleClassSelectionNodeConfig.ID) {
			val allowedConsumer = inNodeConfig.id == SingleParticleClass2dRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID
				|| inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleHelixInimodel2dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleImageHandlerNodeConfig.ID
				|| inNodeConfig.id == SingleParticleHelixToolboxNodeConfig.ID
				|| inNodeConfig.id == SingleParticleStackHandlerNodeConfig.ID
			if (!allowedConsumer) {
				return false
			}
			if (inData.type == outData.type) {
				return true
			}
			return outData.type == NodeConfig.Data.Type.Refinements
				&& inData.type == NodeConfig.Data.Type.RelionRefinements
		}
		// Stack operations feeds the same blocks as Class Selection.
		// It does not feed Class Selection or another Stack operations block.
		if (outNodeConfig.id == SingleParticleStackHandlerNodeConfig.ID) {
			val allowedConsumer = inNodeConfig.id == SingleParticleClass2dRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID
				|| inNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleHelixInimodel2dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleImageHandlerNodeConfig.ID
				|| inNodeConfig.id == SingleParticleHelixToolboxNodeConfig.ID
			if (!allowedConsumer) {
				return false
			}
			if (inData.type == outData.type) {
				return true
			}
			return outData.type == NodeConfig.Data.Type.Refinements
				&& inData.type == NodeConfig.Data.Type.RelionRefinements
		}
		// SPA 3D Class Selection only feeds Relion refinement, Relion 3D classification,
		// or Particle Extraction. Particle Extraction consumes Refinements.
		if (outNodeConfig.id == SingleParticleClass3dSelectionNodeConfig.ID) {
			val allowedConsumer = inNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID
			if (!allowedConsumer) {
				return false
			}
			if (inData.type == outData.type) {
				return true
			}
			return outData.type == NodeConfig.Data.Type.RelionRefinements
				&& inData.type == NodeConfig.Data.Type.Refinements
		}
		// Tomography 3D Class Selection only feeds Relion refinement, Relion 3D
		// classification, or Particle Stack Extraction.
		if (outNodeConfig.id == TomographyClass3dSelectionNodeConfig.ID) {
			val allowedConsumer = inNodeConfig.id == TomographyRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == TomographyRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == TomographyStackExtractNodeConfig.ID
			if (!allowedConsumer) {
				return false
			}
			if (inData.type == outData.type) {
				return true
			}
			return outData.type == NodeConfig.Data.Type.RelionMovieRefinements
				&& inData.type == NodeConfig.Data.Type.MovieRefinements
		}
		// Legacy combined SVA: only the five reconstruction / class-select off-ramps (and itself).
		if (outNodeConfig.id == Tomography3DAVGNodeConfig.ID) {
			return SvaFamily.isLegacyDownstream(inNodeConfig.id) && inData.type == outData.type
		}
		// New SVA cycle: 0 → 1 → 2 → 3 → 1.
		// Centering: classification or the reconstruction family only.
		if (outNodeConfig.id == TomographySvaCenterNodeConfig.ID) {
			return SvaFamily.isCenterDownstream(inNodeConfig.id) && inData.type == outData.type
		}
		// STA centering only after Sub-volume Extraction.
		if (inNodeConfig.id == TomographySvaCenterNodeConfig.ID
			&& outNodeConfig.id != TomographySubvolExtractNodeConfig.ID
		) {
			return false
		}
		if (inNodeConfig.id == TomographySvaClassifyNodeConfig.ID) {
			if (outNodeConfig.id != TomographySvaCenterNodeConfig.ID
				&& outNodeConfig.id != TomographySvaMraNodeConfig.ID
			) {
				return false
			}
		}
		if (inNodeConfig.id == TomographySvaRefineNodeConfig.ID) {
			if (outNodeConfig.id != TomographySvaClassifyNodeConfig.ID) {
				return false
			}
		}
		if (inNodeConfig.id == TomographySvaMraNodeConfig.ID) {
			if (outNodeConfig.id != TomographySvaRefineNodeConfig.ID) {
				return false
			}
		}
		// Class Selection after STA classification or the legacy combined SVA.
		if (inNodeConfig.id == TomographyClassSelectionNodeConfig.ID) {
			if (outNodeConfig.id != Tomography3DAVGNodeConfig.ID
				&& outNodeConfig.id != TomographySvaClassifyNodeConfig.ID
			) {
				return false
			}
		}
		// Class Selection: Calculate reconstruction, Ab-initio, or Reference-based only.
		if (outNodeConfig.id == TomographyClassSelectionNodeConfig.ID) {
			return SvaFamily.isClassSelectionDownstream(inNodeConfig.id) && inData.type == outData.type
		}
		// Reconstruction family: mode 0, classification, class selection, or legacy
		if (inNodeConfig.id == TomographyReferenceFreeRefinementNodeConfig.ID
			|| inNodeConfig.id == TomographyInitialRefinementNodeConfig.ID
			|| inNodeConfig.id == TomographyReferenceBasedRefinementNodeConfig.ID
		) {
			if (SvaFamily.isNewMode(outNodeConfig.id)
				&& outNodeConfig.id != TomographySvaCenterNodeConfig.ID
				&& outNodeConfig.id != TomographySvaClassifyNodeConfig.ID
			) {
				return false
			}
		}
		// Refine / MRA stay in the SVA cycle. Classify can also feed the reconstruction family
		// and Class Selection.
		if (SvaFamily.isCycleInternal(outNodeConfig.id)
			&& !SvaFamily.isNewMode(inNodeConfig.id)
		) {
			val classifyOffRamp = outNodeConfig.id == TomographySvaClassifyNodeConfig.ID
				&& (SvaFamily.isReconstructionFamily(inNodeConfig.id)
					|| inNodeConfig.id == TomographyClassSelectionNodeConfig.ID)
			if (!classifyOffRamp) {
				return false
			}
		}
		// Sub-volume Extraction only feeds STA centering.
		if (outNodeConfig.id == TomographySubvolExtractNodeConfig.ID) {
			return inNodeConfig.id == TomographySvaCenterNodeConfig.ID && inData.type == outData.type
		}
		// Particle Stack Extraction only feeds Relion 3D initial reference, refinement, Class3D,
		// and tomoDRGN (train-vae). The MovieRefinement → MovieRefinements bridge for those inputs is below.
		if (outNodeConfig.id == TomographyStackExtractNodeConfig.ID
			&& inNodeConfig.id != TomographyInitialRefineRelionNodeConfig.ID
			&& inNodeConfig.id != TomographyRelionClass3dNodeConfig.ID
			&& inNodeConfig.id != TomographyRelionRefinementNodeConfig.ID
			&& inNodeConfig.id != TomographyDrgnTrainNodeConfig.ID
		) {
			return false
		}
		// MissAlign infer model input only from MissAlign train (pretrained uses PYP args).
		if (inNodeConfig.id == TomographyMissAlignInferNodeConfig.ID
			&& inData.id == TomographyMissAlignInferNodeConfig.inModel.id
			&& outNodeConfig.id != TomographyMissAlignTrainNodeConfig.ID
		) {
			return false
		}
		if (inData.type == outData.type) {
			return true
		}
		// Masking, map operations, helix toolbox, and stack operations follow Relion 3D initial
		// reference, refinement, 3D classification, and M-core. Map operations, helix toolbox,
		// and stack operations also follow Relion helical reconstruction.
		// Post-processing follows Relion refinement and M-core only.
		// SPA parents write RelionRefinements; tomography parents write RelionMovieRefinements.
		val mapSink = inNodeConfig.id == SingleParticleMaskingNodeConfig.ID
			|| inNodeConfig.id == SingleParticleImageHandlerNodeConfig.ID
			|| inNodeConfig.id == SingleParticleHelixToolboxNodeConfig.ID
			|| inNodeConfig.id == SingleParticleStackHandlerNodeConfig.ID
		if (mapSink || inNodeConfig.id == SingleParticlePostprocessingNodeConfig.ID) {
			val masking = mapSink
			val mapOperations = inNodeConfig.id == SingleParticleImageHandlerNodeConfig.ID
				|| inNodeConfig.id == SingleParticleHelixToolboxNodeConfig.ID
				|| inNodeConfig.id == SingleParticleStackHandlerNodeConfig.ID
			val spaParent = outNodeConfig.id == SingleParticleRelionRefinementNodeConfig.ID
				|| outNodeConfig.id == SingleParticleMcoreRefineNodeConfig.ID
				|| (masking && (
					outNodeConfig.id == SingleParticleRelionClass3dNodeConfig.ID
						|| outNodeConfig.id == SingleParticleInitialRefineRelionNodeConfig.ID
					))
				|| (mapOperations && outNodeConfig.id == SingleParticleHelixInimodel2dNodeConfig.ID)
			val tomoParent = outNodeConfig.id == TomographyRelionRefinementNodeConfig.ID
				|| outNodeConfig.id == TomographyMcoreRefineNodeConfig.ID
				|| (masking && (
					outNodeConfig.id == TomographyRelionClass3dNodeConfig.ID
						|| outNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
					))
			if (spaParent && inData.id == SingleParticleMaskingNodeConfig.refinements.id) {
				return true
			}
			if (tomoParent && inData.id == SingleParticleMaskingNodeConfig.movieRefinements.id) {
				return true
			}
		}
		// MiLoPYP (eval) has a single port typed as MiloCoordinates but also feeds MovieRefinement consumers.
		if (outNodeConfig.id == TomographyMiloEvalNodeConfig.ID
			&& outData.id == TomographyMiloEvalNodeConfig.coordinates.id
			&& inData.type == NodeConfig.Data.Type.MovieRefinement
		) {
			return true
		}
		// Particle Stack Extraction writes Relion stacks on a MovieRefinement port.
		// Relion 3D initial reference, classification, refinement, and tomoDRGN (train-vae)
		// consume MovieRefinements.
		if (outNodeConfig.id == TomographyStackExtractNodeConfig.ID
			&& outData.id == TomographyStackExtractNodeConfig.movieRefinementOut.id
			&& inData.type == NodeConfig.Data.Type.MovieRefinements
			&& (inNodeConfig.id == TomographyInitialRefineRelionNodeConfig.ID
				|| inNodeConfig.id == TomographyRelionClass3dNodeConfig.ID
				|| inNodeConfig.id == TomographyRelionRefinementNodeConfig.ID
				|| inNodeConfig.id == TomographyDrgnTrainNodeConfig.ID)
		) {
			return true
		}
		// Relion refinement, Relion 3D classification, and 3D Class Selection write
		// RelionMovieRefinements. Particle Stack Extraction re-extracts from those
		// on its MovieRefinements input. 3D Class Selection returns above.
		if ((outNodeConfig.id == TomographyRelionRefinementNodeConfig.ID
				|| outNodeConfig.id == TomographyRelionClass3dNodeConfig.ID)
			&& inNodeConfig.id == TomographyStackExtractNodeConfig.ID
			&& outData.type == NodeConfig.Data.Type.RelionMovieRefinements
			&& inData.type == NodeConfig.Data.Type.MovieRefinements
		) {
			return true
		}
		// Movie refinement writes MovieFrameRefinements. Particle Extraction re-extracts its
		// particles from the frame averages, with the poses averaged over the frames.
		if (outNodeConfig.id == SingleParticleFlexibleRefinementNodeConfig.ID
			&& inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID
			&& outData.type == NodeConfig.Data.Type.MovieFrameRefinements
			&& inData.type == NodeConfig.Data.Type.Refinements
		) {
			return true
		}
		// Relion refinement / Class3D / 3D class selection / CTF refine write
		// RelionRefinements. Particle Extraction re-extracts from those.
		if (inNodeConfig.id == SingleParticleRelionExtractNodeConfig.ID
			&& inData.type == NodeConfig.Data.Type.Refinements
			&& outData.type == NodeConfig.Data.Type.RelionRefinements
		) {
			return true
		}
		return false
	}

	/** Downstream (config, input) pairs that can consume [outData] from [outNodeConfig]. */
	fun findCompatibleConsumers(
		outNodeConfig: NodeConfig,
		outData: NodeConfig.Data
	): List<Pair<NodeConfig, NodeConfig.Data>> =
		nodes.flatMap { inNodeConfig ->
			inNodeConfig.inputs
				.filter { inData -> isCompatibleConnection(outNodeConfig, outData, inNodeConfig, inData) }
				.map { inData -> inNodeConfig to inData }
		}

	/**
	 * Retired blocks that "Continue with" no longer offers. Existing blocks of these
	 * types stay valid: [isCompatibleConnection] still accepts them, so they open and run.
	 */
	val notOfferedForNewBlocks: Set<String> = setOf(
		// Sub-tomogram averaging (legacy): replaced by the STA chain (issue 085).
		Tomography3DAVGNodeConfig.ID
	)

	/** [findCompatibleConsumers] without the [notOfferedForNewBlocks]: what "Continue with" lists. */
	fun findOfferedConsumers(
		outNodeConfig: NodeConfig,
		outData: NodeConfig.Data
	): List<Pair<NodeConfig, NodeConfig.Data>> =
		findCompatibleConsumers(outNodeConfig, outData)
			.filter { (inNodeConfig, _) -> inNodeConfig.id !in notOfferedForNewBlocks }

	fun findByConfigId(configId: String): NodeConfig? =
		nodes.find { it.configId == configId }
}
