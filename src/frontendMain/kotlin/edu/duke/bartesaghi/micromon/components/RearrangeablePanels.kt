package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.addBefore
import io.kvision.core.Component
import io.kvision.core.Container
import kotlinx.browser.window


/**
 * Hosts panels whose wrapping order can be changed with header move buttons.
 * Order is persisted in localStorage per [layoutId] and reapplied whenever
 * Live tabs rebuild the panel tree.
 *
 * [Item.host] is the parent child that moves. [Item.controls] is the [SizedPanel]
 * whose header shows the chevrons (usually the same widget).
 */
class RearrangeablePanels(
	private val parent: Container,
	val layoutId: String,
	defaultItems: List<Item>
) {

	class Item(
		val id: String,
		val host: Component,
		val controls: SizedPanel
	) {
		constructor(id: String, panel: SizedPanel) : this(id, panel, panel)
	}

	companion object {
		const val SP_MICROGRAPH = "live:sp-micrograph"
		const val TOMO_SUMMARY = "live:tomo-summary"
		const val TOMO_TILTS = "live:tomo-tilts"
		const val TOMO_ALIGNMENT = "live:tomo-alignment"
		const val TOMO_CTF = "live:tomo-ctf"
		const val TOMO_VOLUME = "live:tomo-volume"
		const val REFINEMENT_MAPS = "refinement:maps"
		const val REFINEMENT_MAP = "refinement:map"
		const val REFINEMENT_CLASSES = "refinement:classes"
		const val REFINEMENT_HELIX_MRCS = "refinement:helix-mrcs"

		fun mergeOrder(
			saved: List<String>,
			defaultItems: List<Item>
		): List<Item> {
			if (saved.isEmpty()) return defaultItems
			val byId = defaultItems.associateBy { it.id }
			val seen = HashSet<String>()
			val ordered = ArrayList<Item>(defaultItems.size)
			for (id in saved) {
				val item = byId[id] ?: continue
				if (seen.add(id)) {
					ordered.add(item)
				}
			}
			for (item in defaultItems) {
				if (item.id !in seen) {
					ordered.add(item)
				}
			}
			return ordered
		}
	}

	private val items = mergeOrder(Storage.panelOrder(layoutId), defaultItems).toMutableList()

	init {
		for (item in items) {
			item.controls.onMove = { delta -> move(delta, item.controls) }
			parent.add(item.host)
		}
		refreshMoveButtons()
	}

	private fun move(delta: Int, panel: SizedPanel) {
		val src = items.indexOfFirst { it.controls === panel }
		if (src < 0) return
		val dst = src + delta
		if (dst !in items.indices) return

		val item = items.removeAt(src)
		items.add(dst, item)
		Storage.setPanelOrder(layoutId, items.map { it.id })
		applyDomOrder()
		refreshMoveButtons()
	}

	private fun applyDomOrder() {
		val hosts = items.map { it.host }
		val hostSet: Set<Component> = hosts.toSet()
		val children = parent.getChildren()
		val start = children.indexOfFirst { it in hostSet }.takeIf { it >= 0 }
			?: children.size

		for (host in hosts) {
			parent.remove(host)
		}

		val anchor = parent.getChildren().getOrNull(start)
		for (host in hosts) {
			if (anchor != null) {
				parent.addBefore(host, anchor)
			} else {
				parent.add(host)
			}
		}

		window.requestAnimationFrame {
			for (item in items) {
				item.controls.fireResize()
			}
		}
	}

	private fun refreshMoveButtons() {
		items.forEachIndexed { index, item ->
			item.controls.setMoveEnabled(index > 0, index < items.lastIndex)
		}
	}
}

fun Container.addRearrangeablePanels(
	layoutId: String,
	items: List<Pair<String, SizedPanel>>
): RearrangeablePanels =
	RearrangeablePanels(this, layoutId, items.map { RearrangeablePanels.Item(it.first, it.second) })

fun Container.addRearrangeablePanelItems(
	layoutId: String,
	items: List<RearrangeablePanels.Item>
): RearrangeablePanels =
	RearrangeablePanels(this, layoutId, items)
