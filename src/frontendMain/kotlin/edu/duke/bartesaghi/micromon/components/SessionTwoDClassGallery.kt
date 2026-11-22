package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.services.TwoDClassesData
import io.kvision.html.Div


/**
 * Per-class session gallery. Selection filters the open tab and is not saved.
 */
class SessionTwoDClassGallery : Div(classes = setOf("session-two-d-class-host")) {

	private val gallery = TwoDClassGallery(showPills = true)
	private val excludedByIteration = HashMap<String, MutableSet<Int>>()
	private var iterationId: String? = null

	init {
		add(gallery)
		gallery.onToggle = { cls -> toggle(cls.classNum) }
		gallery.onIncludeAll = { setExcluded(emptySet()) }
		gallery.onExcludeAll = { setExcluded(gallery.classes.map { it.classNum }.toSet()) }
		gallery.onInvertSelection = {
			val excluded = gallery.excludedClassNums
			setExcluded(gallery.classes.map { it.classNum }.filter { it !in excluded }.toSet())
		}
		gallery.onSelectRange = { classNums ->
			val next = gallery.excludedClassNums.toMutableSet()
			next.removeAll(classNums.toSet())
			setExcluded(next)
		}
		gallery.onDeselectRange = { classNums ->
			val next = gallery.excludedClassNums.toMutableSet()
			next.addAll(classNums)
			setExcluded(next)
		}
		gallery.onSelectOnly = { cls ->
			setExcluded(gallery.classes.map { it.classNum }.filter { it != cls.classNum }.toSet())
		}
	}

	fun showIteration(twoDClasses: TwoDClassesData) {
		iterationId = twoDClasses.twoDClassesId
		gallery.excludedClassNums = excludedByIteration[twoDClasses.twoDClassesId]?.toSet() ?: emptySet()
		gallery.imageUrl = { classNum, size -> twoDClasses.classImageUrlSession(classNum, size) }
		gallery.metadataLabels = twoDClasses.metadataLabels
		gallery.classes = twoDClasses.classes
	}

	fun clearDisplayed() {
		iterationId = null
		gallery.excludedClassNums = emptySet()
		gallery.metadataLabels = emptyList()
		gallery.classes = emptyList()
	}

	fun clearIterations() {
		excludedByIteration.clear()
		clearDisplayed()
	}

	private fun toggle(classNum: Int) {
		val next = gallery.excludedClassNums.toMutableSet()
		if (classNum in next) {
			next.remove(classNum)
		} else {
			next.add(classNum)
		}
		setExcluded(next)
	}

	private fun setExcluded(excluded: Set<Int>) {
		val id = iterationId ?: return
		if (excluded.isEmpty()) {
			excludedByIteration.remove(id)
		} else {
			excludedByIteration[id] = excluded.toMutableSet()
		}
		gallery.excludedClassNums = excluded
	}
}
