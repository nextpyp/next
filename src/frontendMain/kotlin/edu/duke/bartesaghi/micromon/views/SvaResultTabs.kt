package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.emptyMessage
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.utils.px


class SvaTabSource(
	val job: JobData,
	val iterations: List<Int>,
	val iterationsNav: BigListNav,
	val currentIteration: () -> Int?
)


class SvaClassesMapTab(
	private val src: SvaTabSource,
	numClasses: Int
) : Div(classes = setOf("reconstruction-tab")) {

	private val classesRadio = ClassesRadio("Class", true)
	private val classesPanel = ContentSizedPanel(
		"Classes",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val classesElem = Div(classes = setOf("classes"))
		.also { classesPanel.add(it) }

	private val iterationsNav = src.iterationsNav.clone()
	private val plotImages = ArrayList<FetchImage>()
	private val classImages = ArrayList<FetchImage>()
	private val classMrcDownloads = ArrayList<FileDownloadBadge>()

	init {
		val self = this
		div(classes = setOf("nav")) {
			span("Iteration")
			add(self.iterationsNav)
			add(self.classesRadio)
		}
		add(classesPanel)
		classesRadio.count = numClasses
		classesRadio.checkedClasses = classesRadio.allClasses()
		classesPanel.onResize = { index ->
			Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
			updateClasses(numClasses)
		}
		classesRadio.onUpdate = { updateClasses(numClasses) }
		iterationsNav.onShow = { updateClasses(numClasses) }
		updateClasses(numClasses)
	}

	fun updateClasses(numClasses: Int) {
		classesElem.removeAll()
		classImages.clear()
		classMrcDownloads.clear()
		val iter = src.currentIteration() ?: run {
			classesElem.emptyMessage("No iteration chosen")
			return
		}
		if (classesRadio.checkedClasses.isEmpty()) {
			classesElem.emptyMessage("No classes to show")
			return
		}
		val self = this
		val jobId = src.job.jobId
		val shortName = src.job.shortNumberedName
		val imageSize = ImageSize.values()[classesPanel.index]
		for (classNum in classesRadio.checkedClasses) {
			classesElem.div(classes = setOf("class")) {
				div(classes = setOf("frame")) {
					val img = FetchImage {
						width = imageSize.approxWidth.px
						fetch(ITomography3DAVGService.classImagePath(jobId, iter, classNum, imageSize))
					}
					add(img)
					self.classImages.add(img)
					div("Class $classNum", classes = setOf("label"))
				}
				val formattedIteration = "iteration_" + iter.toString().asDynamic().padStart(3, "0")
				val formattedClass = "average_" + classNum.toString().asDynamic().padStart(3, "0")
				val mrcDownload = FileDownloadBadge(
					filetype = ".mrc",
					url = ITomography3DAVGService.classMrcPath(jobId, iter, classNum),
					filename = "${shortName}_${formattedIteration}_level_${numClasses}_${formattedClass}.mrc",
					loader = { Services.tomography3DAVG.classMrcData(jobId, iter, classNum) }
				)
				add(mrcDownload)
				self.classMrcDownloads.add(mrcDownload)
				mrcDownload.load()
			}
		}
	}

	fun revalidate() {
		for (img in plotImages) img.revalidate()
		for (img in classImages) img.revalidate()
		for (download in classMrcDownloads) download.load()
	}
}


class SvaAveragesMapTab(
	private val job: JobData,
	private val numIter: Int,
	applySymmetry: Boolean
) : Div(classes = setOf("reconstruction-tab")) {

	private val iterationsPanel = ContentSizedPanel(
		"Unsymmetrized",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val iterationsElem = Div(classes = setOf("classes")).also { iterationsPanel.add(it) }
	private val iterationsSymmetrizedPanel = ContentSizedPanel(
		"Rotationally symmetrized",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val iterationsSymmetrizedElem = Div(classes = setOf("classes")).also { iterationsSymmetrizedPanel.add(it) }
	private val iterationImages = ArrayList<FetchImage>()
	private val iterationMrcDownloads = ArrayList<FileDownloadBadge>()
	private val iterationSymmetrizedImages = ArrayList<FetchImage>()
	private val iterationSymmetrizedMrcDownloads = ArrayList<FileDownloadBadge>()

	init {
		add(iterationsPanel)
		if (applySymmetry) add(iterationsSymmetrizedPanel)
		iterationsPanel.onResize = { index ->
			Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
			updateIterations()
		}
		if (applySymmetry) {
			iterationsSymmetrizedPanel.onResize = { index ->
				Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
				updateIterationsSymmetrized()
			}
		}
		updateIterations()
		if (applySymmetry) updateIterationsSymmetrized()
	}

	fun updateIterations() {
		iterationsElem.removeAll()
		iterationImages.clear()
		iterationMrcDownloads.clear()
		val self = this
		val jobId = job.jobId
		val shortName = job.shortNumberedName
		val imageSize = ImageSize.values()[iterationsPanel.index]
		for (iterNum in 0..numIter) {
			iterationsElem.div(classes = setOf("class")) {
				div(classes = setOf("frame")) {
					val img = FetchImage {
						width = imageSize.approxWidth.px
						fetch(ITomography3DAVGService.averageImagePath(jobId, iterNum, imageSize))
					}
					add(img)
					self.iterationImages.add(img)
					div("Iteration $iterNum", classes = setOf("label"))
				}
				val mrcDownload = FileDownloadBadge(
					filetype = ".mrc",
					url = ITomography3DAVGService.averageMrcPath(jobId, iterNum),
					filename = "${shortName}_global_average_${iterNum}.mrc",
					loader = { Services.tomography3DAVG.averageMrcData(jobId, iterNum) }
				)
				add(mrcDownload)
				self.iterationMrcDownloads.add(mrcDownload)
				mrcDownload.load()
			}
		}
	}

	fun updateIterationsSymmetrized() {
		iterationsSymmetrizedElem.removeAll()
		iterationSymmetrizedImages.clear()
		iterationSymmetrizedMrcDownloads.clear()
		val self = this
		val jobId = job.jobId
		val shortName = job.shortNumberedName
		val imageSize = ImageSize.values()[iterationsSymmetrizedPanel.index]
		for (iterNum in 0..numIter) {
			iterationsSymmetrizedElem.div(classes = setOf("class")) {
				div(classes = setOf("frame")) {
					val img = FetchImage {
						width = imageSize.approxWidth.px
						fetch(ITomography3DAVGService.averageSymmetrizedImagePath(jobId, iterNum, imageSize))
					}
					add(img)
					self.iterationSymmetrizedImages.add(img)
					div("Iteration $iterNum", classes = setOf("label"))
				}
				val mrcDownload = FileDownloadBadge(
					filetype = ".mrc",
					url = ITomography3DAVGService.averageSymmetrizedMrcPath(jobId, iterNum),
					filename = "${shortName}_global_average_${iterNum}_symmetrized.mrc",
					loader = { Services.tomography3DAVG.averageSymmetrizedMrcData(jobId, iterNum) }
				)
				add(mrcDownload)
				self.iterationSymmetrizedMrcDownloads.add(mrcDownload)
				mrcDownload.load()
			}
		}
	}

	fun revalidate() {
		for (img in iterationImages) img.revalidate()
		for (img in iterationSymmetrizedImages) img.revalidate()
		for (download in iterationMrcDownloads) download.load()
		for (download in iterationSymmetrizedMrcDownloads) download.load()
	}
}


class SvaRefinedClassesMapTab(
	private val src: SvaTabSource,
	numClasses: Int
) : Div(classes = setOf("reconstruction-tab")) {

	private val classesRadio = ClassesRadio("Class", true)
	private val classesPanel = ContentSizedPanel(
		"Classes",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val classesElem = Div(classes = setOf("classes")).also { classesPanel.add(it) }
	private val iterationsNav = src.iterationsNav.clone()
	private val plotImages = ArrayList<FetchImage>()
	private val classImages = ArrayList<FetchImage>()
	private val classMrcDownloads = ArrayList<FileDownloadBadge>()

	init {
		val self = this
		div(classes = setOf("nav")) {
			span("Iteration")
			add(self.iterationsNav)
			add(self.classesRadio)
		}
		add(classesPanel)
		classesRadio.count = numClasses
		classesRadio.checkedClasses = classesRadio.allClasses()
		classesPanel.onResize = { index ->
			Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
			updateClasses(numClasses)
		}
		classesRadio.onUpdate = { updateClasses(numClasses) }
		iterationsNav.onShow = { updateClasses(numClasses) }
		updateClasses(numClasses)
	}

	fun updateClasses(numClasses: Int) {
		classesElem.removeAll()
		classImages.clear()
		classMrcDownloads.clear()
		val iter = src.currentIteration() ?: run {
			classesElem.emptyMessage("No iteration chosen")
			return
		}
		if (classesRadio.checkedClasses.isEmpty()) {
			classesElem.emptyMessage("No classes to show")
			return
		}
		val self = this
		val jobId = src.job.jobId
		val shortName = src.job.shortNumberedName
		val imageSize = ImageSize.values()[classesPanel.index]
		for (classNum in classesRadio.checkedClasses) {
			classesElem.div(classes = setOf("class")) {
				div(classes = setOf("frame")) {
					val img = FetchImage {
						width = imageSize.approxWidth.px
						fetch(ITomography3DAVGService.refinedClassImagePath(jobId, iter, classNum, imageSize))
					}
					add(img)
					self.classImages.add(img)
					div("Class $classNum", classes = setOf("label"))
				}
				val formattedIteration = "iteration_" + iter.toString().asDynamic().padStart(3, "0")
				val formattedClass = "average_" + classNum.toString().asDynamic().padStart(3, "0")
				val mrcDownload = FileDownloadBadge(
					filetype = ".mrc",
					url = ITomography3DAVGService.classMrcPath(jobId, iter, classNum),
					filename = "${shortName}_${formattedIteration}_refined_level_${numClasses}_${formattedClass}.mrc",
					loader = { Services.tomography3DAVG.refinedClassMrcData(jobId, iter, classNum) }
				)
				add(mrcDownload)
				self.classMrcDownloads.add(mrcDownload)
				mrcDownload.load()
			}
		}
	}

	fun revalidate() {
		for (img in plotImages) img.revalidate()
		for (img in classImages) img.revalidate()
		for (download in classMrcDownloads) download.load()
	}
}


class SvaReferencesMapTab(
	private val job: JobData,
	private val numIter: Int
) : Div(classes = setOf("reconstruction-tab")) {

	private val referencesPanel = ContentSizedPanel(
		"Unfiltered",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val referencesElem = Div(classes = setOf("classes")).also { referencesPanel.add(it) }
	private val referencesFilteredPanel = ContentSizedPanel(
		"Filtered",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val referencesFilteredElem = Div(classes = setOf("classes")).also { referencesFilteredPanel.add(it) }
	private val referencesImages = ArrayList<FetchImage>()
	private val referencesMrcDownloads = ArrayList<FileDownloadBadge>()
	private val referencesFilteredImages = ArrayList<FetchImage>()
	private val referencesFilteredMrcDownloads = ArrayList<FileDownloadBadge>()

	init {
		add(referencesPanel)
		add(referencesFilteredPanel)
		referencesPanel.onResize = { index ->
			Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
			updateReferences()
		}
		referencesFilteredPanel.onResize = { index ->
			Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
			updateReferencesFiltered()
		}
		updateReferences()
		updateReferencesFiltered()
	}

	fun updateReferences() {
		referencesElem.removeAll()
		referencesImages.clear()
		referencesMrcDownloads.clear()
		val self = this
		val jobId = job.jobId
		val shortName = job.shortNumberedName
		val imageSize = ImageSize.values()[referencesPanel.index]
		for (iterNum in 1..numIter) {
			referencesElem.div(classes = setOf("class")) {
				div(classes = setOf("frame")) {
					val img = FetchImage {
						width = imageSize.approxWidth.px
						fetch(ITomography3DAVGService.referencesImagePath(jobId, iterNum, imageSize))
					}
					add(img)
					self.referencesImages.add(img)
					div("Iteration $iterNum", classes = setOf("label"))
				}
				val formattedIteration = "iteration_" + iterNum.toString().asDynamic().padStart(3, "0")
				val mrcDownload = FileDownloadBadge(
					filetype = ".mrc",
					url = ITomography3DAVGService.referencesMrcPath(jobId, iterNum),
					filename = "${shortName}_${formattedIteration}_refined_selected_average_0.mrc",
					loader = { Services.tomography3DAVG.referencesMrcData(jobId, iterNum) }
				)
				add(mrcDownload)
				self.referencesMrcDownloads.add(mrcDownload)
				mrcDownload.load()
			}
		}
	}

	fun updateReferencesFiltered() {
		referencesFilteredElem.removeAll()
		referencesFilteredImages.clear()
		referencesFilteredMrcDownloads.clear()
		val self = this
		val jobId = job.jobId
		val shortName = job.shortNumberedName
		val imageSize = ImageSize.values()[referencesFilteredPanel.index]
		for (iterNum in 1..numIter) {
			referencesFilteredElem.div(classes = setOf("class")) {
				div(classes = setOf("frame")) {
					val img = FetchImage {
						width = imageSize.approxWidth.px
						fetch(ITomography3DAVGService.referencesFilteredImagePath(jobId, iterNum, imageSize))
					}
					add(img)
					self.referencesFilteredImages.add(img)
					div("Iteration $iterNum", classes = setOf("label"))
				}
				val formattedIteration = "iteration_" + iterNum.toString().asDynamic().padStart(3, "0")
				val mrcDownload = FileDownloadBadge(
					filetype = ".mrc",
					url = ITomography3DAVGService.referencesFilteredMrcPath(jobId, iterNum),
					filename = "${shortName}_${formattedIteration}_refined_selected_average_0_filtered.mrc",
					loader = { Services.tomography3DAVG.referencesFilteredMrcData(jobId, iterNum) }
				)
				add(mrcDownload)
				self.referencesFilteredMrcDownloads.add(mrcDownload)
				mrcDownload.load()
			}
		}
	}

	fun revalidate() {
		revalidateImages()
		reloadDownloads()
	}

	/** Reload the previews. Safe to call repeatedly: an unchanged image is left in place. */
	fun revalidateImages() {
		for (img in referencesImages) img.revalidate()
		for (img in referencesFilteredImages) img.revalidate()
	}

	fun reloadDownloads() {
		for (download in referencesMrcDownloads) download.load()
		for (download in referencesFilteredMrcDownloads) download.load()
	}

	/** True once every reference preview is a real map, not a missing-file placeholder. */
	fun referencesReady(): Boolean =
		referencesImages.isNotEmpty()
			&& referencesFilteredImages.isNotEmpty()
			&& referencesImages.all { it.ready }
			&& referencesFilteredImages.all { it.ready }
}


class SvaTestMetricFilterMapTab(
	private val job: JobData
) : Div(classes = setOf("reconstruction-tab")) {

	private val testMetricFilterPanel = ContentSizedPanel(
		"Filtered",
		ImageSize.values().map { it.approxWidth },
		(Storage.Tomography3DAVGClassSize ?: ImageSize.Small).ordinal
	)
	private val testMetricFilterElem = Div(classes = setOf("classes")).also { testMetricFilterPanel.add(it) }
	private val testMetricFilterImages = ArrayList<FetchImage>()
	private val testMetricFilterMrcDownloads = ArrayList<FileDownloadBadge>()

	init {
		add(testMetricFilterPanel)
		testMetricFilterPanel.onResize = { index ->
			Storage.Tomography3DAVGClassSize = ImageSize.values()[index]
			updateTestMetricFilter()
		}
		updateTestMetricFilter()
	}

	fun updateTestMetricFilter() {
		testMetricFilterElem.removeAll()
		testMetricFilterImages.clear()
		testMetricFilterMrcDownloads.clear()
		val self = this
		val jobId = job.jobId
		val shortName = job.shortNumberedName
		val imageSize = ImageSize.values()[testMetricFilterPanel.index]
		testMetricFilterElem.div(classes = setOf("class")) {
			div(classes = setOf("frame")) {
				val img = FetchImage {
					width = imageSize.approxWidth.px
					fetch(ITomography3DAVGService.testMetricFilterImagePath(jobId, imageSize))
				}
				add(img)
				self.testMetricFilterImages.add(img)
			}
			val mrcDownload = FileDownloadBadge(
				filetype = ".mrc",
				url = ITomography3DAVGService.testMetricFilterMrcPath(jobId),
				filename = "${shortName}_test_metric_filtered.mrc",
				loader = { Services.tomography3DAVG.testMetricFilterMrcData(jobId) }
			)
			add(mrcDownload)
			self.testMetricFilterMrcDownloads.add(mrcDownload)
			mrcDownload.load()
		}
	}

	fun revalidate() {
		for (img in testMetricFilterImages) img.revalidate()
		for (download in testMetricFilterMrcDownloads) download.load()
	}
}


class SvaClassesMovieTab(
	private val src: SvaTabSource,
	private val numClasses: Int,
	private val refined: Boolean = false,
	private val classNums: List<Int>? = null
) : Div() {

	private val iterationsNav = src.iterationsNav.clone()
	private val movie = ClassesMovie(
		src.job,
		imagePather = { classNum, size ->
			src.currentIteration()?.let { iter ->
				if (refined) {
					ITomography3DAVGService.refinedClassImagePath(src.job.jobId, iter, classNum, size)
				} else {
					ITomography3DAVGService.classImagePath(src.job.jobId, iter, classNum, size)
				}
			} ?: ""
		}
	)

	init {
		add(iterationsNav)
		iterationsNav.onShow = { reset() }
		add(movie)
		reset()
	}

	fun reset() {
		movie.update(classNums ?: (1..numClasses).toList())
	}
}


class SvaMrcThreeDeeTab(
	private val src: SvaTabSource,
	numClasses: Int,
	refined: Boolean = false,
	classNums: List<Int>? = null
) : Div() {

	private val viewer = IsoViewer(src.job.common.path)

	init {
		add(viewer)
		val nums = classNums?.ifEmpty { null } ?: (1..numClasses).toList()
		viewer.volumes = src.iterations.flatMap { iter ->
			nums.map { classNum ->
				IsoViewer.VolumeData(
					name = "Iteration $iter, Class $classNum",
					url = if (refined) {
						ITomography3DAVGService.refinedClassMrcPath(src.job.jobId, iter, classNum)
					} else {
						ITomography3DAVGService.classMrcPath(src.job.jobId, iter, classNum)
					}
				)
			}
		}
	}

	fun close() {
		viewer.close()
	}
}


class SvaAveragesThreeDeeTab(
	job: JobData,
	numIterations: Int
) : Div() {

	private val viewer = IsoViewer(job.common.path)

	init {
		add(viewer)
		viewer.volumes = (0..numIterations).map { iter ->
			IsoViewer.VolumeData(
				name = "Unsymmetrized, Iteration $iter",
				url = ITomography3DAVGService.averageMrcPath(job.jobId, iter)
			)
		}
	}

	fun close() {
		viewer.close()
	}
}


class SvaReferencesMrcThreeDeeTab(
	job: JobData,
	numIterations: Int
) : Div() {

	private val viewer = IsoViewer(job.common.path)

	init {
		add(viewer)
		viewer.volumes = (1..numIterations).map { iter ->
			IsoViewer.VolumeData(
				name = "Iteration $iter",
				url = ITomography3DAVGService.referencesMrcPath(job.jobId, iter)
			)
		}
	}

	fun close() {
		viewer.close()
	}
}


class SvaTestMetricFilterMrcThreeDeeTab(
	job: JobData
) : Div() {

	private val viewer = IsoViewer(job.common.path)

	init {
		add(viewer)
		viewer.volumes = listOf(
			IsoViewer.VolumeData(
				name = "Filtered map",
				url = ITomography3DAVGService.testMetricFilterMrcPath(job.jobId)
			)
		)
	}

	fun close() {
		viewer.close()
	}
}


suspend fun loadSvaParams(jobId: String): Tomography3DAVGParams? =
	Services.tomography3DAVG.getParams(jobId).unwrap()

fun svaClassMrcDownload(
	job: JobData,
	iter: Int,
	classNum: Int,
	numClasses: Int,
	refined: Boolean = false
): FileDownloadBadge {
	val iterTok = iter.toString().padStart(3, '0')
	val avgTok = (classNum - 1).toString().padStart(3, '0')
	val level = if (refined) "refined_level" else "level"
	return FileDownloadBadge(
		filetype = ".mrc",
		url = if (refined) {
			ITomography3DAVGService.refinedClassMrcPath(job.jobId, iter, classNum)
		} else {
			ITomography3DAVGService.classMrcPath(job.jobId, iter, classNum)
		},
		filename = "${job.shortNumberedName}_iteration_${iterTok}_${level}_${numClasses}_average_${avgTok}.mrc",
		loader = {
			if (refined) {
				Services.tomography3DAVG.refinedClassMrcData(job.jobId, iter, classNum)
			} else {
				Services.tomography3DAVG.classMrcData(job.jobId, iter, classNum)
			}
		}
	)
}
