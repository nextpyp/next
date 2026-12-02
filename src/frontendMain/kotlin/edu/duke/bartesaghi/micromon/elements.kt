package edu.duke.bartesaghi.micromon

import com.github.snabbdom.VNode
import edu.duke.bartesaghi.micromon.services.ImageSize
import js.react.ReactBuilder
import io.kvision.core.*
import io.kvision.html.*
import io.kvision.html.Image
import io.kvision.modal.Alert
import io.kvision.modal.Modal
import io.kvision.navbar.*
import io.kvision.navbar.Nav
import io.kvision.panel.SimplePanel
import io.kvision.toast.Toast
import io.kvision.toast.ToastOptions
import io.kvision.toast.ToastPosition
import io.kvision.window.Window
import io.kvision.utils.perc
import js.getHTMLElement
import js.getHTMLElementOrThrow
import kotlinext.js.jsObject
import kotlinx.browser.document
import kotlinx.browser.window as browserWindow
import edu.duke.bartesaghi.micromon.components.FetchImage
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import org.w3c.dom.*
import org.w3c.fetch.RequestCache
import org.w3c.fetch.RequestInit
import org.w3c.fetch.NO_CACHE
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import kotlin.reflect.KProperty


// See FontAwesome icons:
// https://fontawesome.com/icons?d=gallery&m=free

private val trailingLoadingEllipsis = Regex("""[\s.…]+$""")

fun Container.loading(
	text: String? = "Loading…",
	inline: Boolean = false,
	classes: Set<String> = setOf()
): Container {
	val allClasses = classes + setOf("loading")
	val outer = if (inline) {
		span(classes = allClasses)
	} else {
		div(classes = allClasses)
	}
	outer.apply {
		val label = text?.replace(trailingLoadingEllipsis, "")?.trimEnd()
		if (!label.isNullOrEmpty()) {
			span(label, classes = setOf("loading-label"))
		}
	}
	return outer
}

fun Container.errorMessage(msg: String) =
	div(classes = setOf("error-message")) {
		iconStyled("fas fa-exclamation-circle")
		span(msg)
	}

fun Container.errorMessage(t: Throwable) =
	errorMessage(t.message ?: "Unknown error")

fun Container.warningMessage(msg: String) =
	div(classes = setOf("warning-message")) {
		iconStyled("fas fa-exclamation-triangle")
		span(msg)
	}

fun confirmDeleteWithWarning(
	caption: String,
	question: String,
	warning: String,
	onConfirm: () -> Unit,
) {
	val win = Modal(
		caption = caption,
		escape = true,
		closeButton = true,
		classes = setOf("dashboard-popup")
	)
	win.div(question)
	win.warningMessage(warning)
	win.addButton(Button("Cancel").onClick { win.hide() })
	win.addButton(Button("Delete").onClick {
		win.hide()
		onConfirm()
	})
	win.show()
}

/**
 * Asks before an action that cannot be undone, such as stopping a running job.
 * Escape, the close button and [cancelLabel] all leave things as they are.
 */
fun confirmAction(
	caption: String,
	question: String,
	confirmLabel: String,
	cancelLabel: String = "Cancel",
	confirmStyle: ButtonStyle = ButtonStyle.PRIMARY,
	onConfirm: () -> Unit,
) {
	val win = Modal(
		caption = caption,
		escape = true,
		closeButton = true,
		classes = setOf("dashboard-popup", "confirm-action-popup")
	)
	win.div(question)
	win.addButton(Button(cancelLabel, style = ButtonStyle.SECONDARY).onClick { win.hide() })
	win.addButton(Button(confirmLabel, style = confirmStyle).onClick {
		win.hide()
		onConfirm()
	})
	win.show()
}

/** Toast placement that avoids covering the jobs panel on the right side of project views. */
val jobsPanelToastOptions = ToastOptions(
	positionClass = ToastPosition.BOTTOMLEFT,
)

/** Toast placement in the lower right corner of the screen. */
val bottomRightToastOptions = ToastOptions(
	positionClass = ToastPosition.BOTTOMRIGHT,
)

/** Toast placement in the lower left corner of the screen. */
val bottomLeftToastOptions = ToastOptions(
	positionClass = ToastPosition.BOTTOMLEFT,
)

fun Toast.errorMessage(t: Throwable, msg: String? = null) {
	val errmsg = t.message
	if (msg != null && errmsg != null) {
		error("$msg: $errmsg")
	} else {
		error(msg ?: errmsg ?: "Unknown error")
	}
}

fun ReactBuilder.errorMessage(msg: String) =
	div(className = "error-message") {
		icon("fas fa-exclamation-circle")
		span(msg)
	}

fun Container.emptyMessage(msg: String) {
	div(msg, classes = setOf("empty", "spaced"))
}

/**
 * Centered empty/gate state used on logged-out and access-denied pages,
 * matching the flat chrome empty states elsewhere in the app.
 */
fun Container.gateMessage(
	icon: String,
	title: String,
	message: String? = null,
	init: (Div.() -> Unit)? = null
): Div =
	div(classes = setOf("gate-message")) {
		iconStyled(icon)
		div(title, classes = setOf("gate-title"))
		if (message != null) {
			p(message)
		}
		init?.invoke(this)
	}

fun Throwable.alert() {
	Alert.show("Error", message ?: "Unknown error")
}


fun Container.addBefore(child: Component, before: Component): Boolean {
	// get the index of the target
	val i = getChildren().indexOf(before)
		.takeIf { it >= 0 }
		?: return false
	add(i, child)
	return true
}


/**
 * Re-implement the Navbar class so we can modify the 'brand' area
 */
class NavbarEx(
	classes: Set<String> = setOf(),
	init: (NavbarEx.() -> Unit)? = null
) : SimplePanel(classes) {

	private val idc = "navbarex_$counter"

	val brand = Span(classes = setOf("navbar-brand"))
	private val links = SimplePanel(setOf("collapse", "navbar-collapse")) {
		id = idc
	}

	init {
		addInternal(brand)
		addInternal(NavbarExButton(idc))
		addInternal(links)
		counter++
		init?.invoke(this)
	}

	override fun render(): VNode {
		return render("nav", childrenVNodes())
	}

	override fun add(child: Component): NavbarEx {
		links.add(child)
		return this
	}

	override fun addAll(children: List<Component>): NavbarEx {
		links.addAll(children)
		return this
	}

	override fun remove(child: Component): NavbarEx {
		links.remove(child)
		return this
	}

	override fun removeAll(): NavbarEx {
		links.removeAll()
		return this
	}

	override fun getChildren(): List<Component> {
		return links.getChildren()
	}

	override fun buildClassSet(classSetBuilder: ClassSetBuilder) {
		super.buildClassSet(classSetBuilder)
		classSetBuilder.add("navbar")
		classSetBuilder.add(NavbarExpand.LG.className)
		classSetBuilder.add("navbar-light")
		classSetBuilder.add(BsBgColor.LIGHT.className)
	}

	companion object {
		internal var counter = 0
	}

	val nav: Nav? get() =
		getChildren()
			.filterIsInstance<Nav>()
			.firstOrNull()

	/** Updates the label of the last breadcrumb link (the current page). */
	fun updateLastBreadcrumb(text: String) {
		val link = nav?.getChildren()?.lastOrNull() as? Link ?: return
		link.label = text
	}
}

fun Container.navbarEx(
	classes: Set<String> = setOf(),
	init: (NavbarEx.() -> Unit)? = null
): NavbarEx {
	val navbar = NavbarEx(classes, init)
	this.add(navbar)
	return navbar
}

internal class NavbarExButton(private val idc: String, private val toggle: String = "Toggle navigation") :
	SimplePanel(setOf("navbar-toggler")) {

	init {
		span(classes = setOf("navbar-toggler-icon"))
	}

	override fun render(): VNode {
		return render("button", childrenVNodes())
	}

	override fun buildAttributeSet(attributeSetBuilder: AttributeSetBuilder) {
		super.buildAttributeSet(attributeSetBuilder)
		attributeSetBuilder.add("type", "button")
		attributeSetBuilder.add("data-toggle", "collapse")
		attributeSetBuilder.add("data-target", "#$idc")
		attributeSetBuilder.add("aria-controls", idc)
		attributeSetBuilder.add("aria-expanded", "false")
		attributeSetBuilder.add("aria-label", toggle)
	}
}

fun NavbarEx.navex(
	rightAlign: Boolean = false,
	classes: Set<String> = setOf(),
	init: (Nav.() -> Unit)? = null
): Nav {
	val nav = Nav(rightAlign, classes + setOf("breadcrumbs")).apply { init?.invoke(this) }
	this.add(nav)
	return nav
}


/** you know... one of those click-the-icon-to-make-the-bottom-bit-slide-out things */
class Disclosure(
	label: Container.() -> Unit = {},
	disclosed: Container.() -> Unit = {},
	classes: Set<String> = emptySet()
) : Div(classes = setOf("disclosure") + classes) {

	private val iconElem: IconStyled
	val labelElem: Div
	val disclosedElem: Div

	init {

		val me = this

		iconElem = IconStyled("")
		labelElem = Div(classes = setOf("disclosure-label")) {
			label.invoke(this)
		}
		disclosedElem = Div(classes = setOf("disclosure-disclosed")) {
			disclosed.invoke(this)
		}

		// layout the elems
		div(classes = setOf("disclosure-icon")) {
			add(me.iconElem)
		}
		div(classes = setOf("disclosure-content")) {
			add(me.labelElem)
			add(me.disclosedElem)
		}

		// wire up events
		iconElem.onClick { toggle() }
		labelElem.onClick { toggle() }
	}

	/** Fired when [open] actually changes. Not called for a write of the current value. */
	var onOpenChanged: ((Boolean) -> Unit)? = null

	var open: Boolean
		get() = disclosedElem.visible
		set(value) {
			val changed = disclosedElem.visible != value
			iconElem.icon = when (value) {
				true -> "fas fa-chevron-down"
				false -> "fas fa-chevron-right"
			}
			disclosedElem.visible = value
			// Class for CSS that needs display:flex when open without overriding KVision's display:none when closed.
			if (value) {
				addCssClass("open")
			} else {
				removeCssClass("open")
			}
			if (changed) {
				onOpenChanged?.invoke(value)
			}
		}

	var iconVisible: Boolean
		get() = iconElem.visible
		set(value) { iconElem.visible = value }

	fun toggle() {
		open = !open
	}

	init {
		open = true
	}
}

fun Container.disclosure(label: Container.() -> Unit = {}, disclosed: Container.() -> Unit = {}): Disclosure {
	val disclosure = Disclosure(label, disclosed)
	this.add(disclosure)
	return disclosure
}


/**
 * An Icon wrapper with support for static styles
 * For consistency, use this instead of KVision's Icon() class.
 *
 * NOTE: don't try to shadow KVisons `Icon` class name,
 * that makes it too confusing to know which icon class is being used when reading the code
 */
open class IconStyled(icon: String, val classes: Set<String> = emptySet()) : Icon(icon) {

	override fun buildClassSet(classSetBuilder: ClassSetBuilder) {
		super.buildClassSet(classSetBuilder)
		this.icon.split(" ").forEach { classSetBuilder.add(it) }
		classes.forEach { classSetBuilder.add(it) }
	}
}

/**
 * DSL builder function for the styled icon.
 * For consistency, use this instead of KVision's icon() function.
 *
 * NOTE: don't try to shadow KVisons `icon` function name,
 * that makes it too confusing to know which icon function is being called when reading the code
 */
fun Container.iconStyled(
	icon: String, classes: Set<String> = emptySet(), init: (IconStyled.() -> Unit)? = null
): IconStyled {
	val elem = IconStyled(icon, classes + setOf("icon")).apply { init?.invoke(this) }
	this.add(elem)
	return elem
}


/**
 * How does KVision not have a basic list builder??
 */
open class UnorderedList(
	classes: Set<String> = setOf(),
	init: (Tag.() -> Unit)? = null
) : Tag(
	TAG.UL,
	classes = classes,
	init = init
)


fun Container.unorderedList(
	classes: Set<String> = setOf(),
	init: (UnorderedList.() -> Unit)? = null
) =
	UnorderedList(classes)
		.also {
			init?.invoke(it)
			add(it)
		}


fun UnorderedList.element(
	content: String? = null,
	classes: Set<String> = setOf(),
	init: (Tag.() -> Unit)? = null
) =
	Tag(TAG.LI, content = content, classes = classes, init = init)
		.also { add(it) }



fun HTMLElement.removeAllChildren() {
	children
		.asList()
		.toList() // asList is a view into the collection, so copy into a new list before destroying it with remove()
		.forEach { it.remove() }
}

val HTMLElement.childElements: List<HTMLElement> get() =
	(0 until childElementCount)
		.mapNotNull { childNodes[it] as? HTMLElement }

/**
 * simple DFS on the DOM
 * Returns the first descendent node that satisfies the predicate, or null
 */
fun HTMLElement.walk(predicate: (HTMLElement) -> Boolean): HTMLElement? {

	val root = this

	val elems = ArrayList<HTMLElement>()
	elems.add(root)

	while(elems.isNotEmpty()) {

		val elem = elems.removeLast()

		if (elem !== root && predicate(elem)) {
			return elem
		}

		elems.addAll(elem.childElements)
	}

	return null
}


inline fun <reified T:Widget> T.onClick(noinline handler: T.(MouseEvent) -> Unit): T {
	val self = this
	onEvent {
		this.click = { e ->
			self.handler(e)
		}
	}
	return this
}


/** Position [menu] just below [anchor] using fixed viewport coordinates. */
fun positionMenuBelow(menu: HTMLElement, anchor: HTMLElement, gap: Int = 4, alignEnd: Boolean = false) {
	val rect = anchor.getBoundingClientRect()
	menu.style.position = "fixed"
	menu.style.top = "${rect.bottom + gap}px"
	if (alignEnd) {
		menu.style.left = "auto"
		menu.style.right = "${browserWindow.innerWidth - rect.right}px"
	} else {
		menu.style.left = "${rect.left}px"
		menu.style.right = "auto"
	}
}


/**
 * Close this floating panel when the user clicks outside of it.
 * Returns a function that dismisses listeners programmatically.
 */
fun HTMLElement.closeOnClickOutside(
	onDismiss: (() -> Unit)? = null,
	ignoreClick: ((Event) -> Boolean)? = null
): () -> Unit {
	val panelElem = this
	var listening = false
	var dismissed = false
	lateinit var handler: (Event) -> Unit

	fun stopListening() {
		if (!listening) return
		listening = false
		// Capture phase so diagram canvas handlers that stop propagation still dismiss the panel.
		document.removeEventListener("mousedown", handler, true)
	}

	fun dismiss() {
		if (dismissed) return
		dismissed = true
		stopListening()
		onDismiss?.invoke()
	}

	handler = handler@{ event ->
		if (!listening) return@handler
		if (ignoreClick?.invoke(event) == true) return@handler
		val target = event.target as? Node ?: return@handler
		if (!panelElem.contains(target)) {
			dismiss()
		}
	}

	// Defer so the click that opened the panel does not immediately close it.
	browserWindow.setTimeout({
		if (dismissed) return@setTimeout
		listening = true
		document.addEventListener("mousedown", handler, true)
	}, 100)

	return { dismiss() }
}


/**
 * Close this floating window when the user clicks outside of it.
 * Returns a function that dismisses listeners and closes the window programmatically.
 */
fun Window.closeOnClickOutside(
	onDismiss: (() -> Unit)? = null,
	ignoreClick: ((Event) -> Boolean)? = null
): () -> Unit {
	val win = this
	val closePanel = win.getHTMLElementOrThrow().closeOnClickOutside({
		win.close()
		onDismiss?.invoke()
	}, ignoreClick)
	win.onEvent {
		closeWindow = { closePanel() }
	}
	return { closePanel() }
}


class Popover(val widget: Widget, val container: HTMLElement) {

	fun onInserted(block: (Event) -> Unit) {
		widget.getElementJQueryD().on("inserted.bs.popover", block)
	}

	/**
	 * Tries to find the popover element created by the JS library
	 * Might not find it perfectly though
	 *
	 * If the popover is not showing, this will return null
	 */
	fun popoverElement(): HTMLElement? =
		container
			.childElements
			.filter { it.id.startsWith("popover") }
			.apply {
				if (size > 1) {
					throw Error("multiple popover elements found, can't pick one")
				}
			}
			.firstOrNull()
}

/**
 * The built-in KVision popover implementation leaves much to be desired =(
 */
inline fun <reified T:Widget> T.popover(
	placement: Placement? = null,
	triggers: Set<Trigger>? = null,
	offset: Pair<Number,Number>? = null,
	block: T.() -> HTMLElement
): Popover? {

	// if this element isn't in the real DOM yet, the popover function won't work
	// try to fail gracefully
	if (getElementJQueryD()?.popover == undefined) {
		console.warn("can't get popover function")
		return null
	}

	val widget = this

	// focus-triggered popovers need a tab index to become focusable
	if (triggers != null && Trigger.FOCUS in triggers) {
		if (widget.tabindex == null) {
			widget.tabindex = 9999
		}
	}

	val parentElem = widget.parent?.getHTMLElement()
		?: throw Error("widget has no parent HTML element")

	// https://getbootstrap.com/docs/4.0/components/popovers/
	getElementJQueryD()?.popover(jsObject {

		this.animation = true
		this.title = widget.title
		this.content = block()
		this.html = true

		// attach the popover to the widget parent,
		// to keep it from inheriting any transforms of the widget
		// (like a spinning loading icon =P )
		this.container = parentElem

		// optional settings
		placement?.let { this.placement = it.name.lowercase() }
		triggers?.let { this.trigger = it.joinToString(" ") { trigger -> trigger.name.lowercase() } }
		offset?.let { this.offset = "${it.first},${it.second}" }

		// keep the popover library from eating the title attribute on our widget!
		// see: https://github.com/twbs/bootstrap/issues/15359#issuecomment-356936914
		this.selector = true
	})

	return Popover(this, parentElem)
}

inline fun <reified T:Widget> T.closePopover() {

	if (getElementJQueryD()?.popover == undefined) {
		console.warn("can't get popover function")
		return
	}

	getElementJQueryD()?.popover("hide")
}


inline fun <reified E> NodeList.elements(): List<E> =
	(0 until length)
		.map { get(it) }
		.filterIsInstance<E>()

fun NodeList.elements(): List<HTMLElement> =
	elements<HTMLElement>()


/**
 * Asks the browser to "revalidate" the image,
 * which means asking the server if there is a new version of the image,
 * and if there is, downloading it and displaying it
 */
fun HTMLImageElement.revalidate() {
	// A missing preview swaps this image to a placeholder. Keep the real URL so a
	// later refresh (the file copy finishing) does not reload the placeholder.
	val elem = this
	val current = getAttribute("src")?.takeIf { it.isNotBlank() }
	// After a refresh, src is a blob: URL (see below) and the server's URL is on the object the
	// blob came from. That only counts while the blob is still what is shown: a view that has
	// since pointed the image somewhere else wants the new URL refreshed, not the old one back.
	val shown = elem.asDynamic().fetchedUrl.unsafeCast<FetchImage.FetchedUrl?>()
		?.takeIf { it.blobUrl == current }
	val url = shown?.url
		?: getAttribute("data-image-src")?.takeIf { it.isNotBlank() }
		?: current
		?: return // no image yet: nothing to refresh
	if (url.startsWith("blob:")) {
		return // no server URL to ask
	}

	// Browsers keep an in-memory image cache that ignores cache-control headers, so setting
	// src to the URL it already has never asks the server again. fetch() is not subject to
	// that cache: with no-cache it always revalidates (one request, a 304 when nothing changed),
	// and the image is then shown from a blob: URL of the response, as FetchImage does.
	//
	// This used to probe the URL from a hidden iframe and set src once the probe loaded. The
	// probe ran in the iframe's initial blank document, which the srcdoc then replaced,
	// sometimes cancelling the probe before it fired load or error. The image then never
	// updated and the iframe stayed in the page: a block that had just finished went on
	// showing the blank placeholder until the page was reloaded.
	val seq = ((elem.asDynamic().revalidateSeq as? Int) ?: 0) + 1
	elem.asDynamic().revalidateSeq = seq
	AppScope.launch {

		val response = try {
			browserWindow.fetch(url, jsObject<RequestInit> {
				cache = RequestCache.NO_CACHE
			}).await()
		} catch (t: Throwable) {
			// network trouble: keep showing what we have, the next refresh will try again
			return@launch
		}

		// a newer refresh of this image has started, and its answer is the one to show
		if (elem.asDynamic().revalidateSeq != seq) {
			return@launch
		}

		if (!response.ok) {
			// eg the block was deleted: show the placeholder rather than a picture that no
			// longer exists
			val imageSize = ImageSize[url.substringBefore('?').substringAfterLast('/')] ?: ImageSize.Small
			elem.asDynamic().fetchedUrl = null
			// as the error handlers of these images do, so the next refresh asks for the image
			// again and not for the placeholder
			if (elem.getAttribute("data-image-src").isNullOrBlank()) {
				elem.setAttribute("data-image-src", url)
			}
			elem.src = "/img/placeholder/${imageSize.id}"
			return@launch
		}

		val etag = response.headers.get("etag")
		val fetched = etag
			?.let { e -> FetchImage.FetchedUrl.get(url)?.takeIf { it.etag == e } }
			?: FetchImage.FetchedUrl.make(url, response, etag ?: "")

		if (elem.asDynamic().revalidateSeq != seq) {
			return@launch
		}

		// FetchedUrl revokes its blob once nothing references it, so the image holds on to it
		elem.asDynamic().fetchedUrl = fetched
		if (elem.getAttribute("src") != fetched.blobUrl) {
			elem.src = fetched.blobUrl
		}
	}
}

fun Image.revalidate() {
	val elem = getHTMLElement()
		?: return // not in the DOM yet, nothing to revalidate
	(elem as HTMLImageElement).revalidate()
}


const val dynamicImageClassName = "dynamic-image"

/**
 * An image of a file a job writes, such as a training loss plot, at a URL that does not change
 * when the file does. Setting src alone would show whatever the browser's in-memory image cache
 * holds for that URL, often the placeholder served before the job wrote the file, until the page
 * is reloaded. This one asks the server again each time it is put on the page, and the block page
 * asks again whenever the job updates or finishes (it is tagged with [dynamicImageClassName]).
 */
fun Container.liveImage(url: String, classes: Set<String> = emptySet()): Image =
	image(url, classes = classes + dynamicImageClassName).apply {
		makeLive()
	}

/** Revalidates this image each time it is inserted into the page. See [liveImage]. */
fun Image.makeLive() {
	addCssClass(dynamicImageClassName)
	val img = this
	addAfterInsertHook {
		img.revalidate()
	}
}

/**
 * Revalidates all subtree images tagged with the dynamic image CSS class
 */
fun HTMLElement.revalidateDynamicImages() {
	querySelectorAll(".$dynamicImageClassName")
		.elements<HTMLImageElement>()
		.forEach { it.revalidate() }
}

fun Component.revalidateDynamicImages() {
	val elem = getHTMLElement()
		?: return // not in the DOM yet, nothing to revalidate
	elem.revalidateDynamicImages()
}


fun Widget.flash(numFlashes: Int = 3) =
	getHTMLElement()?.flash(numFlashes)

fun Element.flash(numFlashes: Int = 3) {

	// scroll the element into view
	scrollIntoView()

	val elem = this

	AppScope.launch {
		"highlighted".let {
			for (i in 0 until numFlashes) {
				elem.classList.add(it)
				delay(300)
				elem.classList.remove(it)
				delay(200)
			}
		}
	}
}

fun Image.ifNonExistentUsePlaceholder(imageSize: ImageSize) {
	val img = this
	onEvent {
		error = {
			img.src = "/img/placeholder/${imageSize.id}"
		}
	}
}

fun org.w3c.dom.HTMLImageElement.ifNonExistentUsePlaceholder(imageSize: ImageSize) {
	val placeholder = "/img/placeholder/${imageSize.id}"
	addEventListener("error", {
		if (getAttribute("data-image-src").isNullOrBlank() && !src.endsWith(placeholder)) {
			setAttribute("data-image-src", src)
		}
		if (!src.endsWith(placeholder)) {
			src = placeholder
		}
	})
}


class HtmlIntAttribute(val name: String) {

	operator fun getValue(self: Component, property: KProperty<*>): Int? =
		self.getAttribute(name)?.toInt()

	operator fun setValue(self: Component, property: KProperty<*>, value: Int?) {
		if (value != null) {
			self.setAttribute(name, value.toString())
		} else {
			self.removeAttribute(name)
		}
	}
}

class HtmlStringAttribute(val name: String) {

	operator fun getValue(self: Component, property: KProperty<*>): String? =
		self.getAttribute(name)

	operator fun setValue(self: Component, property: KProperty<*>, value: String?) {
		if (value != null) {
			self.setAttribute(name, value)
		} else {
			self.removeAttribute(name)
		}
	}
}

// weird, no KVision accessors for basic table attributes?
var Td.colspan by HtmlIntAttribute("colspan")
var Td.rowspan by HtmlIntAttribute("rowspan")


var Link.download by HtmlStringAttribute("download")


/** Trigger a browser download of a UTF-8 text file. */
fun downloadTextFile(filename: String, content: String, mimeType: String = "text/plain;charset=utf-8") {
	val blob = org.w3c.files.Blob(arrayOf(content), org.w3c.files.BlobPropertyBag(type = mimeType))
	val url = org.w3c.dom.url.URL.createObjectURL(blob)
	val anchor = document.createElement("a") as HTMLAnchorElement
	anchor.href = url
	anchor.download = filename
	anchor.style.display = "none"
	document.body?.appendChild(anchor)
	anchor.click()
	document.body?.removeChild(anchor)
	org.w3c.dom.url.URL.revokeObjectURL(url)
}


/** Safe `.toml` filename derived from a workflow display name. */
fun workflowTomlFilename(name: String): String {
	val base = name.trim()
		.lowercase()
		.replace(Regex("[^a-z0-9]+"), "_")
		.trim('_')
		.ifEmpty { "workflow" }
	return "$base.toml"
}


fun Double.normalizedToPercent() = (this*100).perc
