package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.iconStyled
import edu.duke.bartesaghi.micromon.onClick
import io.kvision.html.*


/** Compact array job ID picker with a fully styled (light) dropdown menu. */
class LogArrayIdDropdown(
	ids: List<Int>,
	value: Int?,
) : Div(classes = setOf("array-id-dropdown")) {

	var onChange: (Int) -> Unit = {}

	var value: Int? = value?.takeIf { ids.contains(it) } ?: ids.firstOrNull()
		private set

	private val valueLabel = Span(classes = setOf("array-id-dropdown-value"))
	private val menu = Div(classes = setOf("array-id-dropdown-menu"))
	private val menuItems = ids.map { id ->
		id to Button("$id", classes = setOf("array-id-dropdown-item")).apply {
			onClick {
				this@LogArrayIdDropdown.select(id)
				this@LogArrayIdDropdown.closeMenu()
			}
		}
	}

	init {
		val toggle = Div(classes = setOf("array-id-dropdown-toggle"))
		toggle.add(valueLabel)
		toggle.iconStyled("fas fa-caret-down", classes = setOf("array-id-dropdown-caret"))
		toggle.onClick {
			if (this@LogArrayIdDropdown.hasCssClass("open")) {
				this@LogArrayIdDropdown.closeMenu()
			} else {
				this@LogArrayIdDropdown.openMenu()
			}
		}
		add(toggle)
		add(menu)
		for ((_, item) in menuItems) {
			menu.add(item)
		}
		menu.visible = false
		syncUi()
	}

	private fun select(id: Int) {
		value = id
		syncUi()
		onChange(id)
	}

	private fun openMenu() {
		menu.visible = true
		addCssClass("open")
	}

	private fun closeMenu() {
		menu.visible = false
		removeCssClass("open")
	}

	private fun syncUi() {
		valueLabel.content = value?.toString() ?: "—"
		for ((id, item) in menuItems) {
			if (id == value) {
				item.addCssClass("active")
			} else {
				item.removeCssClass("active")
			}
		}
	}
}
