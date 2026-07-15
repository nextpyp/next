package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.batch
import edu.duke.bartesaghi.micromon.components.forms.enabled
import edu.duke.bartesaghi.micromon.components.forms.focusASAP
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.core.onEvent
import edu.duke.bartesaghi.micromon.components.LabeledToggle
import io.kvision.form.text.TextInput
import io.kvision.form.text.text
import io.kvision.html.*
import io.kvision.modal.Modal
import js.getHTMLElement
import io.kvision.utils.ch
import io.kvision.utils.px


/**
 * Shows the first, prev 100/10/1, next 1/10/100, last, etc buttons to navigate a big list.
 */
class BigListNav private constructor(
	private var core: Core,
	private var onSearch: BigListNavSearchFn? = null,
	var onShow: (Int) -> Unit
) : Div(classes = setOf("big-list-nav")) {

	constructor(
		items: List<Any>,
		initialIndex: Int? = items.indices.lastOrNull(),
		// NOTE: don't use if-like constructs in the above expression or it will trigger a compiler bug! =(
		initialLive: Boolean? = true,
		has100: Boolean = true,
		onSearch: BigListNavSearchFn? = null,
		onShow: (Int) -> Unit = {}
	) : this(Core(items, initialIndex, initialLive, has100), onSearch, onShow)

	class Core(
		val items: List<Any>,
		var index: Int?,
		initialLive: Boolean?,
		val has100: Boolean
	) {
		val instances = ArrayList<BigListNav>()

		val hasLive: Boolean = initialLive != null
		var live: Boolean = initialLive ?: false
			set(value) {
				if (hasLive) {
					field = value
				}
			}

		var labeler: ((Int) -> String)? = null

		/** When false, navigation skips the item (Gallery/Live inclusion filters). */
		var isItemVisible: (Int) -> Boolean = { true }

		/**
		 * Optional Table display order as source indices. Used when [live] is false.
		 * When Follow is on, navigation uses natural list order (newest at the end).
		 */
		var displayOrderIndices: List<Int>? = null

		/** Indices to walk for first/prev/next/last — table order unless Follow is on. */
		private fun orderedIndices(): List<Int> {
			val order = displayOrderIndices
			return if (live || order == null) {
				items.indices.toList()
			} else {
				val valid = order.filter { it in items.indices }
				if (valid.size == items.size) {
					valid
				} else {
					val seen = valid.toHashSet()
					valid + items.indices.filter { it !in seen }
				}
			}
		}

		fun findVisible(start: Int, direction: Int): Int? {
			val order = orderedIndices()
			if (order.isEmpty()) return null
			var pos = order.indexOf(start)
			if (pos < 0) {
				// Start is not in the order — begin from an edge in the walk direction.
				pos = if (direction >= 0) -1 else order.size
			}
			pos += direction
			while (pos in order.indices) {
				val index = order[pos]
				if (isItemVisible(index)) return index
				pos += direction
			}
			return null
		}

		fun firstVisible(): Int? =
			orderedIndices().firstOrNull { isItemVisible(it) }

		fun lastVisible(): Int? =
			orderedIndices().lastOrNull { isItemVisible(it) }

		fun stepFrom(from: Int, delta: Int): Int? {
			val visible = orderedIndices().filter { isItemVisible(it) }
			if (visible.isEmpty()) return null
			if (delta == 0) return from.takeIf { isItemVisible(it) }
			val pos = visible.indexOf(from)
			if (pos < 0) {
				return if (delta > 0) visible.firstOrNull() else visible.lastOrNull()
			}
			return visible.getOrNull(pos + delta)
		}

		fun showItem(index: Int, stopLive: Boolean) {

			if (stopLive) {
				live = false
			}

			this.index = index

			updateAll()
			for (instance in instances) {
				instance.onShow(index)
			}
		}

		fun setLive(value: Boolean) {
			live = value
			if (value) {
				// turning on live mode, go to the newest visible item
				(lastVisible() ?: items.indices.lastOrNull())
					?.let { showItem(it, false) }
			} else {
				updateAll()
			}
		}

		private fun updateAll() {
			for (instance in instances) {
				instance.update()
			}
		}

		fun newItem() {
			if (items.isEmpty()) {
				index = null
				live = true
				updateAll()
				return
			}
			if (hasLive && live) {
				(lastVisible() ?: (items.size - 1))
					.let { showItem(it, false) }
			} else {
				updateAll()
			}
		}

		fun cleared() {
			index = null
			live = true
			updateAll()
		}

		fun reshow() {
			val index = index
				?: return
			showItem(index, false)
		}

		/** If the current item is hidden by filters, jump to the nearest visible item. */
		fun revalidateVisibility() {
			val current = index
			if (current == null) {
				firstVisible()?.let { showItem(it, false) } ?: updateAll()
				return
			}
			if (isItemVisible(current)) {
				updateAll()
				return
			}
			val order = orderedIndices()
			val pos = order.indexOf(current)
			val next = when {
				pos >= 0 -> findVisible(current, 1) ?: findVisible(current, -1)
				else -> firstVisible()
			}
			if (next != null) {
				showItem(next, false)
			} else {
				index = null
				updateAll()
				for (instance in instances) {
					instance.onShow(-1)
				}
			}
		}

		fun visibleIndices(): List<Int> =
			orderedIndices().filter { isItemVisible(it) }
	}

	var labeler: ((Int) -> String)?
		get() = core.labeler
		set(value) { core.labeler = value }

	var isItemVisible: (Int) -> Boolean
		get() = core.isItemVisible
		set(value) {
			core.isItemVisible = value
			update()
		}

	/** Table display order as source indices; ignored while Follow is on. */
	var displayOrderIndices: List<Int>?
		get() = core.displayOrderIndices
		set(value) {
			core.displayOrderIndices = value
			update()
		}

	val currentIndex: Int?
		get() = core.index

	// group the back-stepping buttons into a segmented control
	private val backGroup = Div(classes = setOf("big-list-nav-group", "big-list-nav-group-back"))
	init { add(backGroup) }

	private val navFirst = backGroup.button("", icon = "fas fa-step-backward").apply {
		onClick {
			core.firstVisible()?.let { core.showItem(it, true) }
		}
		enabled = false
	}

	private val navBack100 =
		if (core.has100) {
			backGroup.button("100", icon = "fas fa-angle-double-left").apply {
				onClick {
					core.index
						?.let { from -> core.stepFrom(from, -100)?.let { core.showItem(it, true) } }
				}
				enabled = false
			}
		} else {
			null
		}

	private val navBack10 = backGroup.button("10", icon = "fas fa-angle-double-left").apply {
		onClick {
			core.index
				?.let { from -> core.stepFrom(from, -10)?.let { core.showItem(it, true) } }
		}
		enabled = false
	}

	private val navBack = backGroup.button("1", icon = "fas fa-angle-left").apply {
		onClick {
			core.index
				?.let { from -> core.stepFrom(from, -1)?.let { core.showItem(it, true) } }
		}
		enabled = false
	}

	// add the search button, if needed
	init {
		if (onSearch != null) {
			button("", icon = "fas fa-search").apply {
				onClick { showSearch() }
			}
		}
	}

	private val navIndex = TextInput(classes = setOf("index")).apply {
		onEvent {
			change = {
				onIndex()
			}
		}
	}
	private val navCount = Span(classes = setOf("count"))

	init {
		val self = this
		span(classes = setOf("counter")) {
			add(self.navIndex)
			span("/", classes = setOf("sep"))
			add(self.navCount)
		}
	}

	// group the forward-stepping buttons into a segmented control
	private val fwdGroup = Div(classes = setOf("big-list-nav-group", "big-list-nav-group-forward"))
	init { add(fwdGroup) }

	private val navForward = fwdGroup.button("1", icon = "fas fa-angle-right").apply {
		onClick {
			core.index
				?.let { from -> core.stepFrom(from, 1)?.let { core.showItem(it, true) } }
		}
		enabled = false
	}

	private val navForward10 = fwdGroup.button("10", icon = "fas fa-angle-double-right").apply {
		onClick {
			core.index
				?.let { from -> core.stepFrom(from, 10)?.let { core.showItem(it, true) } }
		}
		enabled = false
	}

	private val navForward100 =
		if (core.has100) {
			fwdGroup.button("100", icon = "fas fa-angle-double-right").apply {
				onClick {
					core.index
						?.let { from -> core.stepFrom(from, 100)?.let { core.showItem(it, true) } }
				}
				enabled = false
			}
		} else {
			null
		}

	private val navLast = fwdGroup.button("", icon = "fas fa-step-forward").apply {
		onClick {
			core.lastVisible()?.let { core.showItem(it, true) }
		}
		enabled = false
	}

	private val navLive = LabeledToggle(
		value = true,
		label = "Follow",
	).apply {
		// Keep Class (and any following sibling in a tabnav) from sitting flush against Follow.
		marginRight = 24.px
		onEvent {
			change = {
				this@BigListNav.core.setLive(value)
			}
		}
		if (this@BigListNav.core.hasLive) {
			this@BigListNav.add(this)
		}
	}

	val live: Boolean get() =
		core.live

	init {
		core.instances.add(this)
		update()
	}

	fun showItem(index: Int, stopLive: Boolean) {

		// validate the index
		if (index < 0 || index >= core.items.size) {
			return
		}

		core.showItem(index, stopLive)
	}

	/** call this to update the UI after adding a new item to the list */
	fun newItem() {
		core.newItem()
	}

	/** call this to update the UI after adding clearing the items list */
	fun cleared() {
		core.cleared()
	}

	fun reshow() {
		core.reshow()
	}

	fun reshowLocal() {
		core.index?.let { onShow(it) }
	}

	fun revalidateVisibility() {
		core.revalidateVisibility()
	}

	private fun update() {

		val index = core.index
		val visible = core.visibleIndices()
		val pos = index?.let { visible.indexOf(it) } ?: -1

		navFirst.enabled = pos > 0
		val back100 = index?.let { core.stepFrom(it, -100) }
		navBack100?.enabled = back100 != null && back100 != index
		val back10 = index?.let { core.stepFrom(it, -10) }
		navBack10.enabled = back10 != null && back10 != index
		navBack.enabled = index?.let { core.stepFrom(it, -1) != null } ?: false

		writeIndex()
		navCount.content = when {
			visible.isEmpty() -> if (core.items.isEmpty()) null else "0"
			labeler != null -> index?.let { indexLabel(it) } ?: indexLabel(visible.last())
			else -> "${visible.size}"
		}
		resizeCounterFields()

		navForward.enabled = index?.let { core.stepFrom(it, 1) != null } ?: false
		val fwd10 = index?.let { core.stepFrom(it, 10) }
		navForward10.enabled = fwd10 != null && fwd10 != index
		val fwd100 = index?.let { core.stepFrom(it, 100) }
		navForward100?.enabled = fwd100 != null && fwd100 != index
		navLast.enabled = pos >= 0 && pos < visible.lastIndex

		navLive.value = core.live
	}

	private fun indexLabel(index: Int): String =
		// look for a label from the labeler first
		labeler?.invoke(index)
			// otherwise, just use the index as the label
			?: "${index + 1}"

	private fun writeIndex() {
		val index = core.index
		navIndex.value = when {
			index == null -> null
			labeler != null -> indexLabel(index)
			else -> {
				val pos = core.visibleIndices().indexOf(index)
				if (pos >= 0) "${pos + 1}" else indexLabel(index)
			}
		}
	}

	/** Grow the index/count fields so multi-digit totals (e.g. 1333) are not clipped. */
	private fun resizeCounterFields() {
		val indexLen = (navIndex.value?.length ?: 0).coerceAtLeast(3)
		val countLen = (navCount.content?.length ?: 0).coerceAtLeast(2)
		val digits = maxOf(indexLen, countLen)
		navIndex.width = digits.ch
		navCount.width = digits.ch
		navIndex.setAttribute("size", digits.toString())
		navIndex.getHTMLElement()?.setAttribute("size", digits.toString())
	}

	private fun readIndex(): Int? {

		val value = navIndex.value
			?: return null

		// When a custom labeler is set, resolve by label first
		if (labeler != null) {
			val byLabel = core.items.indices
				.map { indexLabel(it) }
				.indexOfFirst { it == value }
				.takeIf { it >= 0 }
			if (byLabel != null) {
				return byLabel.takeIf { core.isItemVisible(it) }
					?: core.findVisible(byLabel, 1)
					?: core.findVisible(byLabel, -1)
			}
		}

		// Numeric entry: 1-based position among visible items
		val asNumber = value.toIntOrNull()?.takeIf { it >= 1 }
			?: return null
		return core.visibleIndices().getOrNull(asNumber - 1)
	}

	private fun onIndex() {

		// read the new index, if possible
		val newIndex = readIndex()

		if (newIndex == null) {
			// invalid, restore the old index
			writeIndex()
			return
		}

		// apply the new index
		core.showItem(newIndex, true)
	}

	private fun showSearch() {

		val onSearch = onSearch
			?: return

		val win = Modal(
			caption = "Search",
			escape = true,
			closeButton = true,
			classes = setOf("dashboard-popup", "max-height-dialog", "big-list-nav-search")
		)

		val searchText = win.text(label = "Name:")

		val resultsElem = win.div(classes = setOf("results"))

		val selectButton = Button("Select")
			.apply {
				enabled = false
				win.addButton(this)
			}

		var results: List<BigListNavSearchResult> = ArrayList()
		val elems = LinkedHashMap<Int,Div>()

		/** indexes into the results list */
		var selectedIndex: Int? = null

		fun select(index: Int?) {

			val cname = "selected"

			// clear any old selection
			for (e in elems.values) {
				e.removeCssClass(cname)
			}
			selectedIndex = null

			// set the new selection, if any
			val result = index?.let { results.getOrNull(it) }
			if (result != null) {
				elems[result.i]?.addCssClass(cname)
				selectedIndex = index
			}

			selectButton.enabled = selectedIndex != null
		}

		fun search() {

			resultsElem.removeAll()
			elems.clear()

			// do the search (skip items hidden by inclusion filters)
			results = searchText.value
				?.takeIf { it.isNotBlank() }
				?.let { onSearch(it) }
				?.filter { core.isItemVisible(it.i) }
				?: emptyList()

			// show the results
			batch {
				if (results.isNotEmpty()) {
					val visible = core.visibleIndices()
					for ((index, result) in results.withIndex()) {
						val visiblePos = visible.indexOf(result.i).takeIf { it >= 0 }?.plus(1) ?: (result.i + 1)
						val elem = resultsElem.div(classes = setOf("result")) {
							span("$visiblePos", classes = setOf("index"))
							span(result.label, classes = setOf("label"))
						}
						elem.onClick {
							select(index)
						}
						elems[result.i] = elem
					}
				} else {
					resultsElem.div("No matching results", classes = setOf("empty", "spaced"))
				}
			}

			// select the first result, if any
			select(0)
		}

		fun choose() {

			val result = selectedIndex
				?.let { results.getOrNull(it) }
				?: return

			win.hide()
			core.showItem(result.i, true)
		}

		// wire up events
		selectButton.onClick {
			choose()
		}
		searchText.onEvent {

			input = f@{
				search()
			}

			keydown = k@ { event ->
				when (event.key.lowercase()) {
					"enter" -> choose()
					"arrowup" -> selectedIndex
						?.let { it - 1 }
						?.takeIf { it in results.indices }
						?.let { select(it) }
					"arrowdown" -> selectedIndex
						?.let { it + 1 }
						?.takeIf { it in results.indices }
						?.let { select(it) }
				}
			}
		}

		win.focusASAP(searchText)
		win.show()
	}

	/**
	 * Creates another instance of this control that shares the same state,
	 * but can call a different callback function when the value changes.
	 *
	 * Useful for sharing the same control across different tabs with each tab showing different content.
	 */
	fun clone(onShow: (Int) -> Unit = {}): BigListNav =
		BigListNav(core, onSearch, onShow)
}


typealias BigListNavSearchFn = (String) -> List<BigListNavSearchResult>

data class BigListNavSearchResult(
	val i: Int,
	val label: String
)

/** to make implementing BigListNavSearchFn easier */
fun <T> List<T>.indexSearch(predicate: (T) -> String?): List<BigListNavSearchResult> =
	withIndex()
		.mapNotNull { (i, thing) -> predicate(thing)?.let { BigListNavSearchResult(i,it) } }
