package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.invoke
import io.kvision.core.AttributeSetBuilder
import io.kvision.form.*
import io.kvision.form.select.SelectInput
import io.kvision.panel.SimplePanel
import io.kvision.utils.obj
import js.UnshadowedWidget
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.option
import kotlinx.html.js.select
import org.w3c.dom.CustomEventInit
import org.w3c.dom.HTMLSelectElement


open class NativeSelect(
	name: String? = null,
	options: List<Pair<String, String>> = emptyList(),
	value: String? = null,
	label: String? = null,
	init: (NativeSelect.() -> Unit)? = null
) : SimplePanel(setOf("form-group")), StringFormControl {

	companion object {
		internal var counter = 0
	}

	private val idc = "kv_form_native_select_${counter++}"
	final override val input = NativeSelectInput(
		name,
		value,
		classes = setOf("form-control"),
		options = options,
	)
	final override val flabel: FieldLabel = FieldLabel(idc, label, false, setOf("control-label"))
	final override val invalidFeedback: InvalidFeedback =
		InvalidFeedback().apply { visible = false }

	init {
		input.id = idc
		input.eventTarget = this
		this.addPrivate(flabel)
		this.addPrivate(input)
		this.addPrivate(invalidFeedback)
		input.select.addEventListener("change", {
			this@NativeSelect.dispatchEvent("change", obj<CustomEventInit> { detail = input.value })
		})
		init?.invoke(this)
	}

	// delegate implementations to the input
	override var name: String?
		get() = input.name
		set(value) { input.name = value }
	override var value: String?
		get() = input.value
		set(value) { input.value = value }
	final override var disabled: Boolean
		get() = input.disabled
		set(value) { input.disabled = value }
	override fun subscribe(observer: (String?) -> Unit): () -> Unit =
		input.subscribe(observer)
}


/**
 * Bootstrap-select dropdown attached to [document.body] so menus are not clipped by
 * overflow settings on the args form layout.
 */
open class BodySelect(
	name: String? = null,
	options: List<Pair<String, String>>? = null,
	value: String? = null,
	label: String? = null,
	init: (BodySelect.() -> Unit)? = null,
) : SimplePanel(setOf("form-group")), StringFormControl {

	companion object {
		internal var counter = 0
	}

	private val idc = "kv_form_body_select_${counter++}"
	final override val input = BodySelectInput(
		options = options,
		value = value,
		classes = setOf("form-control"),
	)
	final override val flabel: FieldLabel = FieldLabel(idc, label, false, setOf("control-label"))
	final override val invalidFeedback: InvalidFeedback =
		InvalidFeedback().apply { visible = false }

	init {
		input.id = idc
		input.name = name
		input.eventTarget = this
		addPrivate(flabel)
		addPrivate(input)
		addPrivate(invalidFeedback)
		init?.invoke(this)
	}

	override var name: String?
		get() = input.name
		set(value) { input.name = value }
	override var value: String?
		get() = input.value
		set(value) { input.value = value }
	final override var disabled: Boolean
		get() = input.disabled
		set(value) { input.disabled = value }
	override fun subscribe(observer: (String?) -> Unit): () -> Unit =
		input.subscribe(observer)
}


class BodySelectInput(
	options: List<Pair<String, String>>? = null,
	value: String? = null,
	classes: Set<String> = setOf("form-control"),
) : SelectInput(options, value, classes = classes) {

	override fun buildAttributeSet(attributeSetBuilder: AttributeSetBuilder) {
		super.buildAttributeSet(attributeSetBuilder)
		attributeSetBuilder.add("data-container", "body")
	}

	override fun afterDestroy() {
		// KVision never tears down the bootstrap-select instance, and data-container="body" keeps the
		// menu in document.body, so removing this widget while the menu is open leaves the menu on the
		// page as an overlay that nothing can close.
		val jq = getElementJQueryD()
		if (jq != null && jq.data("selectpicker") != null) {
			jq.selectpicker("destroy")
		}
		super.afterDestroy()
	}
}


open class NativeSelectInput(
	name: String? = null,
	value: String? = null,
	classes: Set<String> = emptySet(),
	options: List<Pair<String, String>> = emptyList(),
	init: (NativeSelectInput.() -> Unit)? = null
) : UnshadowedWidget(classes), GenericFormComponent<String?>, FormInput {

	// add a real honest browser-native HTMLSelectElement
	val select: HTMLSelectElement = document.create.select(classes = "native")
	init {
		elem.appendChild(select)
		for (className in classes) {
			select.classList.add(className)
		}
	}

	final override var name: String?
		get() = select.name
		set(value) { select.name = value ?: "" }
	final override var value: String?
		get() = select.value
			.takeIf { it.isNotEmpty() }
		set(value) { select.value = value ?: "" }
	final override var disabled: Boolean
		get() = select.disabled
		set(value) { select.disabled = value }

	// make no-op implementations for stuff we don't care about
	override fun subscribe(observer: (String?) -> Unit): () -> Unit = {}
	override var size: InputSize?
		get() = InputSize.SMALL
		set(_) {}
	override var validationStatus: ValidationStatus?
		get() = null
		set(_) {}

	init {
		this.name = name
		setOptions(options)
		this.value = value
		this.id?.let { select.id = it }
		init?.invoke()
	}

	fun setOptions(options: List<Pair<String, String>>) {
		select.innerHTML = ""
		for ((optValue, label) in options) {
			select.appendChild(
				document.create.option(content = label).apply {
					this.value = optValue
				}
			)
		}
	}
}
