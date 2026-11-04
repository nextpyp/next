package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.reportJsError
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.toBytesString
import io.kvision.core.StringPair
import io.kvision.core.onEvent
import io.kvision.form.select.SimpleSelect
import io.kvision.html.*
import io.kvision.progress.progress
import io.kvision.progress.progressNumeric
import io.kvision.toast.Toast
import io.kvision.utils.px
import js.UnshadowedWidget
import js.getHTMLElement
import js.micromoniso.MicromonIso
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.html.button
import kotlinx.html.dom.create
import org.khronos.webgl.ArrayBuffer
import org.w3c.xhr.ARRAYBUFFER
import org.w3c.xhr.XMLHttpRequest
import org.w3c.xhr.XMLHttpRequestResponseType
import kotlin.math.min


/**
 * Mesh isosurface viewer. Same volume-picker surface as [ThreeDeeViewer],
 * backed by marching cubes instead of ray marching.
 */
class IsoViewer : Div(classes = setOf("iso-viewer")) {

	data class VolumeData(
		val name: String,
		val url: String
	)

	private val _volumes = ArrayList<VolumeData>()
	var volumes: List<VolumeData>
		get() = _volumes
		set(value) {
			_volumes.clear()
			_volumes.addAll(value)
			updateDropdowns()
		}

	fun addVolume(volume: VolumeData) {
		_volumes.add(volume)
		updateDropdowns()
	}

	private var separateViews = Storage.threeJsDoubleViews ?: true
	private val renderDiv = UnshadowedWidget(classes = setOf("threeD-render"))
	private val renderer = MicromonIso.IsoViewer()
	private val slots = ArrayList<MapSlot>()
	private var nextSlotNumber = 1

	private inner class MapSlot(val number: Int) {

		val statusDiv = Div(classes = setOf("threeD-status"))
		val row = object : Div(classes = setOf("iso-slot")) {
			init {
				addAfterInsertHook { park() }
			}
		}
		private var request: XMLHttpRequest? = null
		val dropdown: SimpleSelect

		init {
			dropdown = createDropdown()
			row.add(dropdown)
			row.add(statusDiv)
		}

		fun park() {
			val host = renderer.slotPicker(number) ?: return
			val node = row.getHTMLElement() ?: return
			var child = host.firstChild
			while (child != null) {
				val next = child.nextSibling
				if (child != node) host.removeChild(child)
				child = next
			}
			if (node.parentNode != host) host.appendChild(node)
		}

		fun label(): String {
			val key = dropdown.value
			if (key == null || key == "none") return "Map $number"
			val index = key.removePrefix("vol_").toIntOrNull() ?: return "Map $number"
			val name = volumes.getOrNull(index)?.name ?: return "Map $number"
			return "Map $number · $name"
		}

		fun refreshOptions() {
			val current = dropdown.value
			val options = volumeOptions()
			dropdown.options = options
			if (current != null && options.any { it.first == current }) {
				dropdown.value = current
			} else {
				dropdown.value = "none"
			}
			renderer.setSlotLabel(number, label())
			park()
		}

		fun abort() {
			request?.abort()
			request = null
		}

		private fun volumeOptions(): List<StringPair> {
			fun Int.volKey(): String = "vol_$this"
			return ArrayList<StringPair>().apply {
				add(StringPair("none", "Choose map"))
				for ((voli, vol) in volumes.withIndex()) {
					add(StringPair(voli.volKey(), vol.name))
				}
			}
		}

		private fun createDropdown(): SimpleSelect {
			fun Int.volKey(): String = "vol_$this"
			val dropdown = SimpleSelect(
				label = "",
				options = volumeOptions()
			)

			dropdown.onEvent {
				change = e@{
					abort()
					statusDiv.removeCssClass("is-loading")
					statusDiv.removeAll()
					statusDiv.content = ""

					fun Int.volKey(): String = "vol_$this"
					val vol = volumes.withIndex()
						.associate { (voli, vol) -> voli.volKey() to vol }[dropdown.value]
						?: run {
							renderer.clearMap(number)
							renderer.setSlotLabel(number, label())
							replot()
							return@e
						}
					renderer.setSlotLabel(number, label())

					statusDiv.addCssClass("is-loading")
					val progress = statusDiv.progress(0, 100) {
						progressNumeric(0)
					}
					val progressLabel = statusDiv.label("0%", classes = setOf("progress-label"))
					val sizeLabel = statusDiv.label("0 B", classes = setOf("size-label"))
					statusDiv.label("/")
					val totalLabel = statusDiv.label("0 B", classes = setOf("size-label"))
					val cancelButton = statusDiv.button("", icon = "fas fa-ban", classes = setOf("cancel"))

					request = XMLHttpRequest().apply {
						open("GET", vol.url, true)
						responseType = XMLHttpRequestResponseType.ARRAYBUFFER
						onload = {
							if (response != null) {
								when (val status = status) {
									200.toShort() -> {
										statusDiv.removeCssClass("is-loading")
										statusDiv.removeAll()
										statusDiv.content = ""
										try {
											renderer.setMap(number, response)
										} catch (d: dynamic) {
											reportJsError(d)
											Toast.error("Failed to build 3D model from MRC file: $d")
										}
										replot()
									}
									else -> {
										statusDiv.removeCssClass("is-loading")
										Toast.error("Failed to load MRC file: $status $statusText")
									}
								}
							}
						}
						onprogress = {
							val contentLength: Double = if (it.lengthComputable) {
								it.total as Double
							} else {
								getResponseHeader("MRC-FILE-SIZE")?.toDouble() ?: 0.0
							}
							var amountLoaded = it.loaded as Double
							if (window.navigator.userAgent.contains("Firefox")) {
								amountLoaded *= 1.11
								amountLoaded = min(amountLoaded, contentLength)
							}
							val percentLoaded = (amountLoaded / contentLength * 100).toInt()
							progress.getFirstProgressBar()?.value = percentLoaded
							sizeLabel.content = amountLoaded.toLong().toBytesString()
							totalLabel.content = contentLength.toLong().toBytesString()
							progressLabel.content = "$percentLoaded%"
							Unit
						}
						onerror = {
							console.log("HTTP GET failed: $statusText")
						}
						ontimeout = {
							console.log("HTTP GET timeout")
						}
						send()
					}

					cancelButton.onClick {
						abort()
						statusDiv.removeCssClass("is-loading")
						statusDiv.removeAll()
						statusDiv.content = ""
					}
				}
			}
			return dropdown
		}
	}

	private val pickerBin = Div(classes = setOf("iso-picker-bin"))


	init {

		val self = this

		add(SizedPanel(
			"Map Display",
			Storage.ThreeDViewSize ?: ImageSize.Medium,
			includeSmall = false
		).apply {

			div(classes = setOf("threeD")) {
				add(self.renderDiv)
			}

			onResize = { newSize: ImageSize ->
				Storage.ThreeDViewSize = newSize
				this@IsoViewer.replot()
			}
		})

		val controlsElem = UnshadowedWidget(setOf("threeD-controls"))
		add(controlsElem)

		val toggleButton = document.create.button(classes = "btn btn-primary")
		toggleButton.innerText = if (separateViews) "Show maps overlaid" else "Show maps separately"
		toggleButton.onclick = {
			separateViews = !separateViews
			toggleButton.innerText = if (separateViews) "Show maps overlaid" else "Show maps separately"
			Storage.threeJsDoubleViews = separateViews
			renderer.setLayoutSeparate(separateViews)
			replot()
		}

		controlsElem.elem.appendChild(toggleButton)

		renderer.init(renderDiv.elem, controlsElem.elem, 0)
		renderer.setLayoutSeparate(separateViews)
		renderer.setCallbacks(
			{ addSlot() },
			{ number -> closeSlot(number) },
			{ number, delta -> moveSlot(number, delta) }
		)
		add(pickerBin)
		addSlot()
		addSlot()
		replot()
	}

	private fun closeSlot(number: Int) {
		val slot = slots.find { it.number == number } ?: return
		removeSlot(slot)
	}

	private fun moveSlot(number: Int, delta: Int) {
		val index = slots.indexOfFirst { it.number == number }
		val next = index + delta
		if (index < 0 || next < 0 || next >= slots.size) return
		val slot = slots.removeAt(index)
		slots.add(next, slot)
		mountSlots()
	}

	private fun addSlot() {
		val number = nextSlotNumber++
		slots.add(MapSlot(number))
		renderer.ensureSlot(number)
		renderer.setSlotLabel(number, "Map $number")
		mountSlots()
	}

	private fun removeSlot(slot: MapSlot) {
		slot.abort()
		renderer.clearMap(slot.number)
		if (slot.row.parent != null) pickerBin.remove(slot.row)
		renderer.removeSlot(slot.number)
		slots.remove(slot)
		if (slots.isEmpty()) {
			addSlot()
		} else {
			mountSlots()
		}
		replot()
	}

	private fun mountSlots() {
		slots.forEach { slot ->
			slot.refreshOptions()
			if (slot.row.parent == null) pickerBin.add(slot.row)
			else slot.park()
		}
	}

	private fun updateDropdowns() {
		slots.forEach { it.refreshOptions() }
	}

	private fun getSize(): Int {
		val targetWidth = Storage.ThreeDViewSize?.approxWidth ?: ImageSize.Medium.approxWidth
		val maxWidth = this.getHTMLElement()?.offsetWidth ?: (window.innerWidth - 45)
		return minOf(targetWidth, maxWidth)
	}

	private fun replot() {
		val size = getSize()
		val height = renderer.resize(size)
		renderDiv.height = height.px
	}

	fun close() {
		renderer.dispose()
	}
}
