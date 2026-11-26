package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.Storage
import edu.duke.bartesaghi.micromon.components.forms.MapSourceDialog
import edu.duke.bartesaghi.micromon.components.forms.MapSourceKind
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
import org.w3c.xhr.ARRAYBUFFER
import org.w3c.xhr.XMLHttpRequest
import org.w3c.xhr.XMLHttpRequestResponseType
import kotlin.math.min


/**
 * Mesh isosurface viewer. Same volume-picker surface as [ThreeDeeViewer],
 * backed by marching cubes instead of ray marching.
 */
class IsoViewer(
	/** Filesystem folder opened by Load from file. The current block directory. */
	private val folder: String? = null
) : Div(classes = setOf("iso-viewer")) {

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
		private var fileName: String? = null
		private var committed = "none"
		private var applying = false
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
			if (key == "file") {
				val name = fileName ?: return "Map $number"
				return "Map $number · $name"
			}
			if (key == null || key == "none" || key == "load") return "Map $number"
			val index = key.removePrefix("vol_").toIntOrNull() ?: return "Map $number"
			val name = volumes.getOrNull(index)?.name ?: return "Map $number"
			return "Map $number · $name"
		}

		fun refreshOptions() {
			val current = dropdown.value?.takeUnless { it == "load" } ?: committed
			val options = volumeOptions()
			applying = true
			dropdown.options = options
			dropdown.value = if (options.any { it.first == current }) current else "none"
			applying = false
			renderer.setSlotLabel(number, label())
			park()
		}

		fun abort() {
			val xhr = request ?: return
			request = null
			xhr.abort()
		}

		/** Stop a map download and return the menu to Choose map. */
		private fun cancelDownload() {
			abort()
			endLoadStatus()
			fileName = null
			committed = "none"
			val options = volumeOptions()
			applying = true
			dropdown.options = options
			dropdown.value = "none"
			applying = false
			renderer.clearMap(number)
			renderer.setSlotLabel(number, label())
			replot()
		}

		private fun volumeOptions(): List<StringPair> {
			fun Int.volKey(): String = "vol_$this"
			return ArrayList<StringPair>().apply {
				add(StringPair("none", "Choose map"))
				add(StringPair("load", "Load from file…"))
				fileName?.let { add(StringPair("file", it)) }
				for ((voli, vol) in volumes.withIndex()) {
					add(StringPair(voli.volKey(), vol.name))
				}
			}
		}

		private fun restoreCommitted() {
			applying = true
			dropdown.value = committed
			applying = false
			renderer.setSlotLabel(number, label())
		}

		/** Drop a local file once the slot is showing a server map or nothing. */
		private fun leaveFile(key: String) {
			committed = key
			if (fileName == null) return
			fileName = null
			val options = volumeOptions()
			applying = true
			dropdown.options = options
			if (options.any { it.first == key }) dropdown.value = key
			applying = false
		}

		private fun createDropdown(): SimpleSelect {
			fun Int.volKey(): String = "vol_$this"
			val dropdown = SimpleSelect(
				label = "",
				options = volumeOptions()
			)

			dropdown.onEvent {
				change = e@{
					if (applying) return@e
					when (dropdown.value) {
						"load" -> {
							openFilePicker()
							return@e
						}
						"file" -> {
							committed = "file"
							renderer.setSlotLabel(number, label())
							return@e
						}
					}

					abort()
					endLoadStatus()

					fun Int.volKey(): String = "vol_$this"
					val vol = volumes.withIndex()
						.associate { (voli, vol) -> voli.volKey() to vol }[dropdown.value]
						?: run {
							leaveFile("none")
							renderer.clearMap(number)
							renderer.setSlotLabel(number, label())
							replot()
							return@e
						}
					leaveFile(dropdown.value ?: "none")
					renderer.setSlotLabel(number, label())

					val report = beginLoadStatus {
						cancelDownload()
					}

					request = XMLHttpRequest().apply {
						open("GET", vol.url, true)
						responseType = XMLHttpRequestResponseType.ARRAYBUFFER
						onload = {
							if (request == this@apply && response != null) {
								when (val status = status) {
									200.toShort() -> {
										endLoadStatus()
										try {
											renderer.setMap(number, response)
										} catch (d: dynamic) {
											reportJsError(d)
											Toast.error("Failed to build 3D model from MRC file: $d")
										}
										replot()
									}
									else -> {
										endLoadStatus()
										Toast.error("Failed to load MRC file: $status $statusText")
									}
								}
							}
							js("undefined")
						}
						onprogress = {
							if (request == this@apply) {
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
								report(amountLoaded, contentLength)
							}
							js("undefined")
						}
						onerror = {
							console.log("HTTP GET failed: $statusText")
						}
						ontimeout = {
							console.log("HTTP GET timeout")
						}
						send()
					}
				}
			}
			return dropdown
		}

		private fun encodePath(path: String): String {
			val encode = js("encodeURIComponent")
			return encode(path) as String
		}

		private fun openFilePicker() {
			MapSourceDialog(
				kind = MapSourceKind.Reference,
				filenameGlob = "*.mrc|*.MRC|*.map|*.MAP|*.rec|*.REC|*.ccp4|*.CCP4",
				initialFolder = folder,
				currentPath = null
			).open(
				onPath = { path -> loadServerMap(path) },
				onDismiss = { restoreCommitted() }
			)
		}

		private fun loadServerMap(path: String) {
			val name = path.substringAfterLast('/').ifBlank { path }
			val url = "/kv/form/mapFile?path=" + encodePath(path)
			abort()
			val report = beginLoadStatus {
				cancelDownload()
			}
			request = XMLHttpRequest().apply {
				open("GET", url, true)
				responseType = XMLHttpRequestResponseType.ARRAYBUFFER
				onload = {
					if (request == this@apply) {
						endLoadStatus()
						if (response != null && status == 200.toShort()) {
							var built = false
							try {
								renderer.setMap(number, response)
								built = true
							} catch (d: dynamic) {
								reportJsError(d)
								Toast.error("Failed to build 3D model from MRC file: $d")
								restoreCommitted()
							}
							if (built) {
								fileName = name
								committed = "file"
								applying = true
								dropdown.options = volumeOptions()
								dropdown.value = "file"
								applying = false
								renderer.setSlotLabel(number, label())
								replot()
							}
						} else {
							Toast.error("Failed to load MRC file: $status $statusText")
							restoreCommitted()
						}
					}
					js("undefined")
				}
				onprogress = {
					if (request == this@apply) {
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
						report(amountLoaded, contentLength)
					}
					js("undefined")
				}
				onerror = {
					if (request == this@apply) {
						endLoadStatus()
						Toast.error("Failed to load MRC file")
						restoreCommitted()
					}
					js("undefined")
				}
				ontimeout = {
					if (request == this@apply) {
						endLoadStatus()
						Toast.error("MRC file download timed out")
						restoreCommitted()
					}
					js("undefined")
				}
				send()
			}
		}

		private fun beginLoadStatus(onCancel: () -> Unit): (Double, Double) -> Unit {
			endLoadStatus()
			statusDiv.addCssClass("is-loading")
			val progress = statusDiv.progress(0, 100) {
				progressNumeric(0)
			}
			val caption = progress.span("0%  0 B / 0 B", classes = setOf("progress-caption"))
			val captionOnFill = progress.span("0%  0 B / 0 B", classes = setOf("progress-caption-fill"))
			val cancelButton = statusDiv.button("", icon = "fas fa-ban", classes = setOf("cancel"))
			cancelButton.onClick { onCancel() }
			return { loaded, total ->
				val percent = if (total > 0.0) min(100, (loaded / total * 100).toInt()) else 0
				progress.getFirstProgressBar()?.value = percent
				val loadedText = loaded.toLong().toBytesString()
				val totalText = total.toLong().toBytesString()
				val text = "$percent%  $loadedText / $totalText"
				caption.content = text
				captionOnFill.content = text
				progress.getHTMLElement()?.style?.setProperty("--load", "$percent%")
			}
		}

		private fun endLoadStatus() {
			statusDiv.removeCssClass("is-loading")
			statusDiv.removeAll()
			statusDiv.content = ""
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
