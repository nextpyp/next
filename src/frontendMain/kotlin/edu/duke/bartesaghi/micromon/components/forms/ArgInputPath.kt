package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgType
import edu.duke.bartesaghi.micromon.pyp.ArgValue
import io.kvision.core.onEvent


open class ArgInputPath(
	override val arg: Arg
) : ArgInputControl, FilesystemPicker.Control(
	FilesystemPicker(
		target = when ((arg.type as ArgType.TPath).kind) {
			ArgType.TPath.Kind.Files -> when (arg.type.glob) {
				true -> FilesystemPicker.Target.FilesGlob
				false -> FilesystemPicker.Target.Files
			}
			ArgType.TPath.Kind.Folders -> when (arg.type.glob) {
				true -> FilesystemPicker.Target.FoldersGlob
				false -> FilesystemPicker.Target.Folders
			}
		},
		name = arg.fullId
		// TODO: use job inputs to show shortcuts to the user?
	)
) {

	val default: String? get() = when (val d = arg.default) {
		is ArgValue.VRef -> (sourceControlOrThrow as ArgInputPath).getValue().firstOrNull()
		is ArgValue.VPath -> d.value
		else -> null
	}

	override var argValue: ArgValue?
		get() =
			// convert from list of strings (maybe empty) to string (maybe null)
			getValue().firstOrNull()?.let { ArgValue.VPath(it) }
		set(v) {
			// convert from string (maybe null) to list of strings (maybe empty)
			val path = (v as? ArgValue.VPath)?.value ?: default
			if (path != null) {
				setValue(listOf(path))
			} else {
				setValue(emptyList<String>())
			}
		}

	override fun isDefault(): Boolean =
		getValue().firstOrNull() == default

	override var sourceControl: ArgInputControl? = null
	override var destControl : ArgInputControl? = null

	override var onChange: (() -> Unit)? = null

	init {
		// an empty picker starts where this field was last chosen (F8)
		input.memoryKey = arg.fullId
		MapSourceFields.of(arg.fullId)?.let { kind ->
			input.customChoose = {
				MapSourceDialog(
					kind = kind,
					filenameGlob = null,
					initialFolder = null,
					currentPath = getValue().firstOrNull(),
					memoryKey = input.memoryKey,
					startFolders = input.startFolders()
				).open { path ->
					setValue(listOf(path))
				}
			}
		}
		onEvent {
			change = {
				onChange?.invoke()
			}
		}
	}
}
