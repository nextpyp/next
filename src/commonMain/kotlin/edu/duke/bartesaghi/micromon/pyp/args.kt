package edu.duke.bartesaghi.micromon.pyp

import kotlinx.serialization.*
import kotlinx.serialization.json.Json


@Serializable
class Args(
	val blocks: List<Block>,
	val groups: List<ArgGroup>,
	val args: List<Arg>
) {

	fun toJson(): String =
		Json.encodeToString(this)

	companion object {

		fun fromJson(json: String): Args =
			Json.decodeFromString(json)

		fun from(args: List<Arg>): Args =
			Args(
				blocks = emptyList(),
				groups = emptyList(),
				args
			)
	}

	// build the index structures
	// normally, we'd use lazy{} here, but the javascript implementation seems buggy, so we'll just build them eagerly instead
	@Transient
	private val blockLookup: Map<String,Block> =
		blocks.associateBy { it.blockId }

	@Transient
	private val groupLookup: Map<String,ArgGroup> =
		groups.associateBy { it.groupId }

	@Transient
	private val argLookup: Map<String,Arg> =
		args.associateBy { it.fullId }

	@Transient
	private val argsByGroup: Map<String,List<Arg>> =
		args.groupBy { it.groupId }

	init {
		// initialize all the args
		for (arg in args) {
			arg.init(this)
		}
	}

	fun block(blockId: String) =
		blockLookup[blockId]

	fun blockOrThrow(blockId: String) =
		block(blockId)
			?: throw NoSuchElementException("no block $blockId")

	fun group(groupId: String) =
		groupLookup[groupId]

	fun groupOrThrow(groupId: String) =
		group(groupId)
			?: throw NoSuchElementException("no argument group $groupId")

	fun hasArg(arg: Arg): Boolean =
		arg(arg.fullId) != null

	fun arg(fullId: String) =
		argLookup[fullId]

	fun argOrThrow(fullId: String) =
		arg(fullId)
			?: throw NoSuchElementException("no argument $fullId")

	fun arg(groupId: String, argId: String) =
		argLookup[Arg.fullId(groupId, argId)]

	fun argOrThrow(groupId: String, argId: String) =
		arg(groupId, argId)
			?: throw NoSuchElementException("no argument ${Arg.fullId(groupId, argId)}")

	fun args(groupId: String): List<Arg> =
		argsByGroup[groupId] ?: emptyList()

	fun args(group: ArgGroup) =
		args(group.groupId)

	fun filter(blockId: String): Args {

		val groups = blockOrThrow(blockId).groupIds
			.mapNotNull { group(it) }

		val groupArgs = groups.flatMap { group ->
			args(group.groupId)
		}
			.distinctBy { it.fullId }

		// Keep hidden args that visible rows condition on (for example sva_mode on the
		// split SVA blocks). The form hides those controls but still evaluates them.
		val keepIds = groupArgs
			.filter { it.hidden.isVisibleInBlock(blockId) }
			.map { it.fullId }
			.toMutableSet()
		var growing = true
		while (growing) {
			growing = false
			for (arg in groupArgs) {
				if (arg.fullId !in keepIds) {
					continue
				}
				val parentId = arg.condition?.targetFullId(arg.groupId)
					?: continue
				if (parentId in keepIds || groupArgs.none { it.fullId == parentId }) {
					continue
				}
				keepIds.add(parentId)
				growing = true
			}
		}

		return Args(emptyList(), groups, groupArgs.filter { it.fullId in keepIds })
	}

	/** Like [filter], but uses [fallbackBlockId] when [primaryBlockId] is not in the PYP config. */
	fun filterBlockOrFallback(primaryBlockId: String, fallbackBlockId: String): Args {
		val blockId = block(primaryBlockId)?.blockId ?: fallbackBlockId
		return filter(blockId)
	}

	fun filterArgs(fullIds: List<String>): Args {

		// Keep the arguments an asked field is conditioned on, so workflow import can
		// show Segmentation directory when Surface constrained is already true.
		val keepIds = fullIds.toMutableSet()
		var growing = true
		while (growing) {
			growing = false
			for (arg in args) {
				if (arg.fullId !in keepIds) {
					continue
				}
				val parentId = arg.condition?.targetFullId(arg.groupId)
					?: continue
				if (parentId in keepIds || args.none { it.fullId == parentId }) {
					continue
				}
				keepIds.add(parentId)
				growing = true
			}
		}

		return Args(
			blocks = emptyList(),
			groups = emptyList(),
			args = args.filter { it.fullId in keepIds }
		)
	}

	fun appendAll(args: List<Arg>): Args {
		val existing = this.args.map { it.fullId }.toHashSet()
		val additions = args.filter { it.fullId !in existing }
		if (additions.isEmpty()) {
			return this
		}
		return Args(
			blocks,
			groups,
			this.args + additions
		)
	}

	/** Copy named groups (and their args) from [source] that this instance does not already have. */
	fun plusGroups(source: Args, groupIds: List<String>): Args {
		val existingGroups = groups.map { it.groupId }.toHashSet()
		val existingArgs = args.map { it.fullId }.toHashSet()
		val addedGroups = groupIds.mapNotNull { groupId ->
			if (groupId in existingGroups) null else source.group(groupId)
		}
		val addedArgs = groupIds.flatMap { groupId ->
			source.args(groupId).filter { it.fullId !in existingArgs }
		}
		if (addedGroups.isEmpty() && addedArgs.isEmpty()) {
			return this
		}
		return Args(blocks, groups + addedGroups, args + addedArgs)
	}

	override fun toString() = StringBuilder().apply {
		append("Args:\n")
		append("\tBlocks:\n")
		for (block in blocks) {
			append("\t\t$block\n")
		}
		append("\tGroups:\n")
		for (group in groups) {
			append("\t\t$group\n")
		}
		append("\tArgs:\n")
		for (arg in args) {
			append("\t\t$arg\n")
		}
	}.toString()
}


@Serializable
data class Block(
	val blockId: String,
	val name: String,
	val description: String,
	val groupIds: List<String>
) {

	override fun toString() = name
}

@Serializable
class ArgGroup(
	val groupId: String,
	val name: String,
	val description: String
) {

	override fun toString() = name
}

@Serializable
class Arg(
	val groupId: String,
	val argId: String,
	val name: String,
	val description: String,
	val type: ArgType,
	val required: Boolean = false,
	/** When [required], the blocks that require it. Null means every block. */
	val requiredBlockIds: List<String>? = null,
	val default: ArgValue? = null,
	val input: ArgInput? = null,
	val hidden: ArgHidden = ArgHidden.none(),
	val target: ArgTarget = ArgTarget.Pyp,
	val copyToNewBlock: Boolean = true,
	val advanced: Boolean = false,
	val condition: ArgCondition? = null,
	val min: Double? = null,
	val max: Double? = null,
	val step: Double? = null,
	/** Relion CLI flag for this field, e.g. `--particle_diameter`. Not shown in the form. */
	val relionFlag: String? = null,
	/** Sentinel that means "do not pass this Relion flag", e.g. -1. */
	val relionOmitIf: Double? = null,
	/** The file picker offers "Use the parent's output (auto)", which pyp resolves at run time (`allow_auto`). */
	val allowAuto: Boolean = false,
	/** When [allowAuto], the blocks that offer it. Null means every block. */
	val allowAutoBlockIds: List<String>? = null
) {

	companion object {

		fun fullId(groupId: String, argId: String) =
			"${groupId}_$argId"

		/** The value pyp resolves to the parent block's output, see [allowsAutoIn]. */
		const val AUTO = "auto"

		/** The config ids of the sessions, which a `required` block list can name. */
		val SESSION_CONFIG_IDS = setOf("stream_tomo", "stream_spr")
	}

	@Transient
	val fullId: String = fullId(groupId, argId)

	fun init(args: Args) {
		default?.init(args)
	}

	val defaultOrThrow: ArgValue get() =
		default ?: throw NoSuchElementException("argument $fullId has no default value")

	override fun toString() =
		if (default != null) {
			"$name = $default"
		} else {
			name
		}

	fun withCondition(condition: ArgCondition?): Arg =
		copy(condition = condition)

	fun withMax(max: Double?): Arg =
		copy(max = max)

	private fun copy(
		condition: ArgCondition? = this.condition,
		max: Double? = this.max,
	): Arg =
		Arg(
			groupId = groupId,
			argId = argId,
			name = name,
			description = description,
			type = type,
			required = required,
			default = default,
			input = input,
			hidden = hidden,
			target = target,
			copyToNewBlock = copyToNewBlock,
			advanced = advanced,
			condition = condition,
			min = min,
			max = max,
			step = step,
			relionFlag = relionFlag,
			relionOmitIf = relionOmitIf,
			allowAuto = allowAuto,
			allowAutoBlockIds = allowAutoBlockIds,
		)

	/**
	 * True when the file picker of this block offers "auto" (the parent's output).
	 * A session (no block) has no parent, so never.
	 */
	fun allowsAutoIn(blockId: String?): Boolean =
		allowAuto && blockId != null && (allowAutoBlockIds == null || blockId in allowAutoBlockIds)

	/**
	 * True when the argument is required in this block.
	 * A form with no block is a session form: it counts arguments required in every block,
	 * and those whose list names a session (stream_tomo, stream_spr). A session's arguments
	 * only hold the tabs of its own kind, so naming either session is enough.
	 */
	fun isRequiredIn(blockId: String?): Boolean =
		required && when {
			requiredBlockIds == null -> true
			blockId == null -> requiredBlockIds.any { it in SESSION_CONFIG_IDS }
			else -> blockId in requiredBlockIds
		}

	/**
	 * A required argument counts only when this block shows it.
	 * A condition that is not met, such as impose-only fields during a search, leaves it optional.
	 * An unset parent uses that argument's default, the same value the form shows.
	 */
	fun isActivelyRequired(values: ArgValues, blockId: String): Boolean {
		if (!isRequiredIn(blockId) || !hidden.isVisibleInBlock(blockId)) {
			return false
		}
		return isConditionMet(values, blockId, mutableSetOf())
	}

	/**
	 * Like [isActivelyRequired], for a session: a form with no block, so only arguments
	 * required in every block count, and only while their condition is met.
	 */
	fun isActivelyRequiredInSession(values: ArgValues): Boolean =
		isRequiredIn(null) && isConditionMet(values, null, mutableSetOf())

	private fun isConditionMet(values: ArgValues, blockId: String?, seen: MutableSet<String>): Boolean {
		val condition = condition ?: return true
		if (!seen.add(fullId)) {
			return true
		}
		val parent = values.args.arg(condition.targetFullId(groupId))
		if (condition.isSkippedIn(blockId, parent)) {
			return true
		}
		parent ?: return condition.groupId != null
		val token = parent.conditionToken(values)
		if (token !in condition.values) {
			return false
		}
		return parent.isConditionMet(values, blockId, seen)
	}

	private fun conditionToken(values: ArgValues): String {
		val raw = values[this] ?: default?.value
		return when (raw) {
			null -> ""
			is Boolean -> raw.toString()
			else -> raw.toString()
		}
	}
}

class ArgCheckException(val msg: String) : RuntimeException(msg)

@Serializable
sealed class ArgType {

	abstract val argTypeId: String

	/** throw an ArgCheckException if the value is not representable by this type */
	abstract fun check(value: Any?): Any?

	abstract fun valueOf(value: Any?): ArgValue?

	override fun hashCode() = argTypeId.hashCode()
	override fun equals(other: Any?) = other != null && this::class == other::class
	override fun toString() = argTypeId

	// prefix class names with T to avoid collisions with Kotlin built-in types

	// NOTE: these type names are more about mathematical type than any kind of precision/storage specifier
	// eg, a Long is a inegral type, a Double is a floating-point type, and we use the largest available primitive storage

	@Serializable
	class TBool : ArgType() {

		companion object {
			const val id = "bool"
		}

		override val argTypeId = id

		override fun check(value: Any?): Boolean? =
			when (value) {
				is Boolean? -> value
				else -> throw ArgCheckException("value $value is not a bool")
			}

		override fun valueOf(value: Any?) =
			check(value)?.let { ArgValue.VBool(it) }
	}

	@Serializable
	class TInt : ArgType() {

		companion object {
			const val id = "int"
		}

		override val argTypeId = id

		override fun check(value: Any?): Long? =
			when (value) {
				is Long? -> value
				is Int? -> value?.toLong()
				// old database data might have stored integer-valued args as floating-point (e.g. 10.0), so tolerate whole-number doubles/floats
				is Double? -> value?.let {
					if (it % 1.0 != 0.0) throw ArgCheckException("value $it is not an Int or a Long")
					it.toLong()
				}
				is Float? -> value?.let {
					if (it % 1.0f != 0.0f) throw ArgCheckException("value $it is not an Int or a Long")
					it.toLong()
				}
				else -> throw ArgCheckException("value $value is not an Int or a Long")
			}

		override fun valueOf(value: Any?) =
			check(value)?.let { ArgValue.VInt(it) }
	}

	@Serializable
	class TFloat : ArgType() {

		companion object {
			const val id = "float"
			val instance = TFloat()
		}

		override val argTypeId = id

		override fun check(value: Any?): Double? =
			when (value) {
				is Double? -> value
				is Float? -> value?.toDouble()
				is Int? -> value?.toDouble()
				is Long? -> value?.toDouble()
				else -> throw ArgCheckException("value $value is not a Float or a Double")
			}

		override fun valueOf(value: Any?) =
			check(value)?.let { ArgValue.VFloat(it) }
	}

	@Serializable
	class TFloat2 : ArgType() {

		companion object {
			const val id = "float2"
		}

		override val argTypeId = id

		override fun check(value: Any?): Pair<Double,Double>? =
			when (value) {
				null -> null
				is Pair<*,*> -> {
					val x = TFloat.instance.check(value.first) ?: throw ArgCheckException("x can't be null")
					val y = TFloat.instance.check(value.second) ?: throw ArgCheckException("y can't be null")
					x to y
				}
				else -> throw ArgCheckException("value $value is not a Pair")
			}

		override fun valueOf(value: Any?) =
			check(value)?.let {
				ArgValue.VFloat2(it)
			}
	}

	@Serializable
	class TStr : ArgType() {

		companion object {
			const val id = "str"
			val instance = TStr()
		}

		override val argTypeId = id

		override fun check(value: Any?): String? =
			when (value) {
				is String? -> value
				else -> throw ArgCheckException("value $value is not a String")
			}

		override fun valueOf(value: Any?) =
			check(value)?.let { ArgValue.VStr(it) }
	}

	@Serializable
	class TEnum(val values: List<Value>) : ArgType() {

		init {
			// make sure all the value ids are unique
			val ids = values.map { it.id }
			if (ids.size != ids.toSet().size) {
				throw IllegalArgumentException("all enum values must be unique: $ids")
			}
		}

		@Serializable
		data class Value(
			val id: String,
			val name: String
		) {

			// don't allow blank ids because that will mess up null encoding for enums
			init {
				if (id.isBlank()) {
					throw IllegalArgumentException("enum IDs cannot be blank")
				}
			}
		}

		companion object {
			const val id = "enum"
		}

		override val argTypeId: String = id

		override fun check(value: Any?): String? {
			// TOML/JSON may supply numeric enum ids (e.g. extract_box = 96); normalize to string
			val strValue = when (value) {
				null -> null
				is String -> value
				is Number -> value.toString()
				else -> throw ArgCheckException("enum value $value is not a String or Number")
			}
			if (strValue != null && values.none { it.id == strValue }) {
				throw ArgCheckException("enum value \"$strValue\" not one of ${values.map { it.id }}")
			}
			return strValue
		}

		override fun valueOf(value: Any?) =
			check(value)?.let { ArgValue.VEnum(it) }

		override fun hashCode() =
			values.hashCode()

		override fun equals(other: Any?) =
			other is TEnum && this.values == other.values
	}

	@Serializable
	class TPath(
		val kind: Kind,
		val glob: Boolean
	) : ArgType() {

		// NOTE: don't rename `kind` to `type`, that apparently breaks JSON serialization

		enum class Kind(val id: String) {

			Files("files"),
			Folders("folders");

			companion object {

				operator fun get(id: String) =
					values().find { it.id == id }
						?: throw NoSuchElementException("no path kind found for id=$id")
			}
		}

		enum class Count(val id: String) {

			One("one"),
			Many("many");

			companion object {

				operator fun get(id: String) =
					 values().find { it.id == id }
						?: throw NoSuchElementException("no count found for id=$id")
			}
		}


		companion object {
			const val id = "path"
		}

		override val argTypeId = id

		override fun check(value: Any?): String? =
			when (value) {
				is String? -> value
				else -> throw ArgCheckException("value $value is not a String")
			}

		override fun valueOf(value: Any?) =
			check(value)
				?.let { ArgValue.VPath(it) }
	}
}

@Serializable
sealed class ArgValue {

	// prefix class names with V to avoid collisions with Kotlin built-in types

	// NOTE: these type names are more about mathematical type than any kind of precision/storage specifier
	// eg, a Long is a inegral type, a Double is a floating-point type, and we use the largest available primitive storage

	abstract val value: Any

	open fun init(args: Args) {}

	// force subclasses to define these, for correctness
	abstract override fun hashCode(): Int
	abstract override fun equals(other: Any?): Boolean
	abstract override fun toString(): String

	@Serializable
	class VBool(override val value: Boolean) : ArgValue() {
		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VBool && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value.toString()
	}

	@Serializable
	class VInt(override val value: Long) : ArgValue() {
		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VInt && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value.toString()
	}

	@Serializable
	class VFloat(override val value: Double) : ArgValue() {
		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VFloat && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value.toString()
	}

	@Serializable
	class VFloat2(override val value: Pair<Double,Double>) : ArgValue() {
		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VFloat2 && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value.toString()
	}

	@Serializable
	class VStr(override val value: String) : ArgValue() {
		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VStr && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value
	}

	@Serializable
	class VEnum(override val value: String) : ArgValue() {
		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VEnum && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value
	}

	@Serializable
	class VPath(override val value: String) : ArgValue() {

		init {
			// just in case
			if (value.isEmpty()) {
				throw IllegalArgumentException("empty path lists are not allowed, use null values instead")
			}
		}

		override fun hashCode() = value.hashCode()
		override fun equals(other: Any?) =
			(other is VPath && this.value == other.value)
			|| (other is VRef && other.sourceOrThrow == this)
		override fun toString() = value
	}

	@Serializable
	class VRef(val srcFullId: String, val dstFullId: String) : ArgValue() {

		override val value get() = sourceOrThrow.value

		@Transient
		var sourceArg: Arg? = null
			private set

		val sourceArgOrThrow: Arg get() =
			sourceArg
				?: throw NoSuchElementException("value reference has no source arg")

		@Transient
		var source: ArgValue? = null
			private set

		val sourceOrThrow: ArgValue get() =
			source
				?: throw NoSuchElementException("value reference has no source")

		override fun init(args: Args) {

			// bind to the source arg
			val src = args.arg(srcFullId)
				?: throw IllegalArgumentException("referenced argument $srcFullId not found, referenced by argument $dstFullId")
			val dst = args.arg(dstFullId)
				?: throw IllegalArgumentException("self not found: $dstFullId")
			if (src.type != dst.type) {
				throw IllegalArgumentException("source type ($srcFullId=${src.type}) doesn't match destination type ($dstFullId=${dst.type})")
			}
			sourceArg = src
			source = src.default
				?: throw IllegalArgumentException("source type ($srcFullId=${src.type}) doesn't have a default value")
		}

		override fun hashCode() = sourceOrThrow.hashCode()
		override fun equals(other: Any?) =
			this.sourceOrThrow == if (other is VRef) {
				other.sourceOrThrow
			} else {
				other
			}
		override fun toString() = sourceOrThrow.toString()
	}
}


class ArgValues(val args: Args) {

	class MissingValueException(arg: Arg) : NoSuchElementException("missing value: ${arg.fullId}")

	private val values = HashMap<String,Any?>()

	val entries get(): List<Pair<Arg,Any?>> =
		values.entries
			.map { (fullId, value) -> args.argOrThrow(fullId) to value }

	operator fun contains(arg: Arg): Boolean =
		arg.fullId in values

	operator fun get(arg: Arg): Any? =
		values[arg.fullId]

	fun getOrThrow(arg: Arg): Any =
		get(arg) ?: throw MissingValueException(arg)

	fun getOrDefault(arg: Arg): Any {
		get(arg)
			?.let { return it }
		val default = arg.default
			?: throw NoSuchElementException("can't get default value, argument $arg has none")
		return default.value
	}

	operator fun get(groupId: String, argId: String): Any? =
		get(args.argOrThrow(groupId, argId))

	operator fun set(arg: Arg, value: Any?) {
		if (value != null) {
			// enforce type safety at runtime
			values[arg.fullId] = arg.type.check(value)
		} else {
			values.remove(arg.fullId)
		}
	}

	operator fun set(arg: Arg, value: ArgValue?) =
		set(arg, value?.value)

	operator fun set(groupId: String, argId: String, value: Any?) =
		set(args.argOrThrow(groupId, argId), value)

	fun clear() {
		values.clear()
	}

	fun setAll(other: ArgValues) {
		this.values.putAll(other.values)
	}

	fun setAll(toml: ArgValuesToml) {
		setAll(toml.toArgValues(args))
	}

	override fun toString() = StringBuilder().apply {
		append("ArgValues[numArgs=${args.args.size}] {\n")
		for (arg in args.args) {
			val value = get(arg)
				?: continue
			append("\t${arg.fullId} = $value\n")
		}
		append("}")
	}.toString()

	/**
	 * Serializes the argument values into the PYP .pyp_config.toml format
	 */
	fun toToml(): ArgValuesToml =
		StringBuilder().apply {
			val written = HashSet<String>()
			for (arg in args.args) {
				if (!written.add(arg.fullId)) {
					continue
				}
				val value = get(arg) ?: continue

				append(arg.fullId)
				append(" = ")
				append(when (arg.type) {
					is ArgType.TBool -> arg.type.check(value)!!
					is ArgType.TInt -> arg.type.check(value)!!
					is ArgType.TFloat -> arg.type.check(value)!!
					is ArgType.TFloat2 -> arg.type.check(value)!!.let { (x, y) -> "[$x, $y]" }
					is ArgType.TStr -> arg.type.check(value)!!.quote()
					is ArgType.TEnum -> arg.type.check(value)!!.quote()
					is ArgType.TPath -> arg.type.check(value)!!.quote()
				})
				append("\n")
			}
		}.toString()

	fun project(args: Args): ArgValues {
		val out = ArgValues(args)
		for (arg in args.args) {
			out[arg] = this[arg]
		}
		return out
	}

	companion object {
		// make a companion so we can extend it
	}
}

private fun String.quote() = "\"$this\""


/**
 * Signals that this string is actually a TOML-serialized instance of ArgValues
 */
typealias ArgValuesToml = String

/**
 * Remove duplicate top-level `key = value` assignments from flat ArgValues TOML.
 * Keeps the last value for each key so previously corrupted saves can still load.
 */
fun ArgValuesToml.dedupeFlatTomlKeys(): ArgValuesToml {
	if (isEmpty()) {
		return this
	}
	val valuesByKey = LinkedHashMap<String, String>()
	for (raw in split('\n')) {
		val line = raw.trimEnd('\r')
		val trimmed = line.trim()
		val eq = trimmed.indexOf('=')
		if (eq <= 0 || trimmed.startsWith('#') || trimmed.startsWith('[')) {
			continue
		}
		val key = trimmed.substring(0, eq).trim().trimStart('\uFEFF')
		if (key.isEmpty() || key.any { it.isWhitespace() }) {
			continue
		}
		valuesByKey[key] = line
	}
	if (valuesByKey.isEmpty()) {
		return this
	}
	val joined = valuesByKey.values.joinToString("\n")
	return if (endsWith('\n')) "$joined\n" else joined
}

/** Flat TOML key for Relion's Continue from here optimiser STAR. */
const val RELION_CONTINUE_ARG = "relion_continue_fn_cont"

/** Drop one top-level `key = value` line from flat ArgValues TOML. */
fun ArgValuesToml.withoutAssignment(fullId: String): ArgValuesToml {
	if (isEmpty()) {
		return this
	}
	val kept = ArrayList<String>()
	var removed = false
	for (raw in split('\n')) {
		val line = raw.trimEnd('\r')
		val trimmed = line.trim()
		val eq = trimmed.indexOf('=')
		val key = if (eq > 0) trimmed.substring(0, eq).trim() else ""
		if (key == fullId) {
			removed = true
			continue
		}
		kept.add(line)
	}
	if (!removed) {
		return this
	}
	while (kept.lastOrNull()?.isEmpty() == true) {
		kept.removeAt(kept.lastIndex)
	}
	if (kept.isEmpty()) {
		return if (endsWith('\n')) "\n" else ""
	}
	val joined = kept.joinToString("\n")
	return if (endsWith('\n')) "$joined\n" else joined
}

fun ArgValuesToml.withoutRelionContinue(): ArgValuesToml =
	withoutAssignment(RELION_CONTINUE_ARG)

/**
 * De-serialize the ArgValues instance.
 */
expect fun ArgValuesToml.toArgValues(args: Args): ArgValues


@Serializable
sealed class ArgInput {

	abstract val argInputId: String

	/**
	 * Helps the user pick a parameter file for 3D refinement from previous job outputs
	 */
	@Serializable
	class ParFile : ArgInput() {

		companion object {
			const val id = "parfile"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a parameter file for 3D refinement from previous job outputs
	 */
	@Serializable
	class StarFile : ArgInput() {

		companion object {
			const val id = "starfile"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a parameter file for 3D refinement from previous job outputs
	 */
	@Serializable
	class ParquetFile : ArgInput() {

		companion object {
			const val id = "parquetfile"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a parameter file for prismpyp
	 */
	@Serializable
	class CsFile : ArgInput() {

		companion object {
			const val id = "csfile"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a parameter file for 3D refinement from previous job outputs
	 */
	@Serializable
	class PthtarFile : ArgInput() {

		companion object {
			const val id = "pthtarfile"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a parameter file for 3D refinement from previous job outputs
	 */
	@Serializable
	class TxtFile : ArgInput() {

		companion object {
			const val id = "txtfile"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class InitialModel : ArgInput() {

		companion object {
			const val id = "initialModel"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a half map from previous 3D refinement job
	 */
	@Serializable
	class HalfMap : ArgInput() {

		companion object {
			const val id = "halfMap"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class TrainedModel2D : ArgInput() {

		companion object {
			const val id = "trainedModel2D"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class TopazTrainedModel : ArgInput() {

		companion object {
			const val id = "topazTrainedModel"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class IsonetTrainedModel : ArgInput() {

		companion object {
			const val id = "isonetTrainedModel"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a pretained isonet2 model
	 */
	@Serializable
	class Isonet2TrainedModel : ArgInput() {

		companion object {
			const val id = "isonet2TrainedModel"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an easymode network (*.h5 easymode model or *.scnm Ais model)
	 */
	@Serializable
	class EasymodeModel : ArgInput() {

		companion object {
			const val id = "easymodeModel"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class MilopypEvalCoordinates : ArgInput() {

		companion object {
			const val id = "milopypEvalCoordinates"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class MilopypPatches : ArgInput() {

		companion object {
			const val id = "milopypPatches"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class CryocareTrainedModel : ArgInput() {

		companion object {
			const val id = "cryocareTrainedModel"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick an initial model for 3D refinement from previous job outputs
	 */
	@Serializable
	class TrainedModel3D : ArgInput() {

		companion object {
			const val id = "trainedModel3D"
		}

		override val argInputId = id
	}

	/**
	 * A folder of *_seg.rec segmentations, chosen as a segmentation block of the project
	 */
	@Serializable
	class SegmentationFolder : ArgInput() {

		companion object {
			const val id = "segmentationFolder"
		}

		override val argInputId = id
	}

	/**
	 * Helps the user pick a cluster template
	 */
	@Serializable
	class ClusterTemplate : ArgInput() {

		companion object {
			const val id = "template"
		}

		override val argInputId = id
	}
}


/**
 * Tracks which blocks the argument is hidden from.
 * Empty list for hidden from no blocks.
 * Null list for hidden from all blocks.
 *
 * [visibleBlockIds] is an optional allowlist, for arguments that belong to only a
 * handful of the many blocks that share their tab. Null means no allowlist.
 *
 * "Hidden" here means the argument will not be shown in forms,
 * and the argument will not be included in block arg values.
 */
@Serializable
class ArgHidden private constructor(
	val blockIds: List<String>?,
	val visibleBlockIds: List<String>? = null
) {

	fun isVisibleInBlock(blockId: String): Boolean =
		blockIds != null
			&& blockId !in blockIds
			&& (visibleBlockIds == null || blockId in visibleBlockIds)

	companion object {

		fun none() = ArgHidden(emptyList())

		fun all() = ArgHidden(null)

		fun some(blockIds: List<String>) = ArgHidden(blockIds)

		fun only(visibleBlockIds: List<String>, blockIds: List<String> = emptyList()) =
			ArgHidden(blockIds, visibleBlockIds)
	}
}


@Serializable
enum class ArgTarget {
	/** arguments that should be sent to pyp via the command line */
	Pyp,
	/** arguments that should be intercepted by micromon and not passed to the pyp command line */
	Micromon
}


@Serializable
class ArgCondition(
	val argId: String,
	val values: List<String>,
	/**
	 * Group of the argument being tested, when it lives in a different tab than the argument
	 * carrying the condition. Null means the condition targets the same tab.
	 *
	 * A cross-tab condition is skipped entirely on blocks that don't show the targeted argument,
	 * since a block that never offers the choice can't be gated on it.
	 */
	val groupId: String? = null,
	/**
	 * Treat the condition as met on blocks that hide the tested argument (`skip_if_hidden = true`).
	 *
	 * Without it, a hidden argument still drives its conditions through its default value, which
	 * some blocks rely on (for example `sva_mode` on the split SVA blocks). With it, a switch that
	 * only some blocks offer, like the session-only "Denoise tomograms", gates its rows on those
	 * blocks and leaves them always shown on the blocks where the step always runs.
	 */
	val skipIfHidden: Boolean = false
) {

	fun targetFullId(ownerGroupId: String): String =
		Arg.fullId(groupId ?: ownerGroupId, argId)

	/** True when [skipIfHidden] applies: [blockId] hides [target], or doesn't have it at all. */
	fun isSkippedIn(blockId: String?, target: Arg?): Boolean =
		skipIfHidden
			&& blockId != null
			&& (target == null || !target.hidden.isVisibleInBlock(blockId))
}
