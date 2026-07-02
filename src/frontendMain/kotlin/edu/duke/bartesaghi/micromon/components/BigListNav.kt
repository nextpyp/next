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
				// turning on live mode, go to the newest item
				items.size
					.takeIf { it > 0 }
					?.let { showItem(it - 1, false) }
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
				showItem(items.size - 1, false)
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
	}

	var labeler: ((Int) -> String)?
		get() = core.labeler
		set(value) { core.labeler = value }

	val currentIndex: Int?
		get() = core.index

	// group the back-stepping buttons into a segmented control
	private val backGroup = Div(classes = setOf("big-list-nav-group", "big-list-nav-group-back"))
	init { add(backGroup) }

	private val navFirst = backGroup.button("", icon = "fas fa-step-backward").apply {
		onClick {
			if (core.items.isNotEmpty()) {
				core.showItem(0, true)
			}
		}
		enabled = false
	}

	private val navBack100 =
		if (core.has100) {
			backGroup.button("100", icon = "fas fa-angle-double-left").apply {
				onClick {
					core.index
						?.let { core.showItem(it - 100, true) }
				}
				enabled = false
			}
		} else {
			null
		}

	private val navBack10 = backGroup.button("10", icon = "fas fa-angle-double-left").apply {
		onClick {
			core.index
				?.let { core.showItem(it - 10, true) }
		}
		enabled = false
	}

	private val navBack = backGroup.button("1", icon = "fas fa-angle-left").apply {
		onClick {
			core.index
				?.let { core.showItem(it - 1, true) }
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
				?.let { core.showItem(it + 1, true) }
		}
		enabled = false
	}

	private val navForward10 = fwdGroup.button("10", icon = "fas fa-angle-double-right").apply {
		onClick {
			core.index
				?.let { core.showItem(it + 10, true) }
		}
		enabled = false
	}

	private val navForward100 =
		if (core.has100) {
			fwdGroup.button("100", icon = "fas fa-angle-double-right").apply {
				onClick {
					core.index
						?.let { core.showItem(it + 100, true) }
				}
				enabled = false
			}
		} else {
			null
		}

	private val navLast = fwdGroup.button("", icon = "fas fa-step-forward").apply {
		onClick {
			core.items.size
				.takeIf { it > 0 }
				?.let { core.showItem(it - 1, true) }
		}
		enabled = false
	}

	private val navLive = LabeledToggle(
		value = true,
		label = "Follow",
	).apply {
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

	private fun update() {

		navFirst.enabled = core.index?.let { it > 0 } ?: false
		navBack100?.enabled = core.index?.let { it >= 100 } ?: false
		navBack10.enabled = core.index?.let { it >= 10 } ?: false
		navBack.enabled = core.index?.let { it > 0 } ?: false

		writeIndex()
		navCount.content = core.items
			.takeIf { it.isNotEmpty() }
			?.let { indexLabel(it.indices.last) }

		navForward.enabled = core.index?.let { it + 1 < core.items.size } ?: false
		navForward10.enabled = core.index?.let { it + 10 < core.items.size } ?: false
		navForward100?.enabled = core.index?.let { it + 100 < core.items.size } ?: false
		navLast.enabled = core.index?.let { it != core.items.size - 1 } ?: false

		navLive.value = core.live
	}

	private fun indexLabel(index: Int): String =
		// look for a label from the labeler first
		labeler?.invoke(index)
			// otherwise, just use the index as the label
			?: "${index + 1}"

	private fun writeIndex() {
		navIndex.value =
			core.index?.let { indexLabel(it) }
	}

	private fun readIndex(): Int? {

		val value = navIndex.value
			?: return null

		// look for the value in the list of labels
		return core.items.indices
			.map { indexLabel(it) }
			.indexOfFirst { it == value }
			.takeIf { it >= 0 }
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

			// do the search
			results = searchText.value
				?.takeIf { it.isNotBlank() }
				?.let { onSearch(it) }
				?: emptyList()

			// show the results
			batch {
				if (results.isNotEmpty()) {
					for ((index, result) in results.withIndex()) {
						val elem = resultsElem.div(classes = setOf("result")) {
							span("${result.i + 1}", classes = setOf("index"))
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
