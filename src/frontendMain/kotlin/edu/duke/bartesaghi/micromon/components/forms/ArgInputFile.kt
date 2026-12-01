package edu.duke.bartesaghi.micromon.components.forms

import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgValue
import edu.duke.bartesaghi.micromon.services.FileBrowserType
import io.kvision.core.onEvent


open class ArgInputFile(
	override val arg: Arg,
	filenameGlob: String? = null,
	initialFolder: String? = null,
	private val mapKind: MapSourceKind? = null
) : ArgInputControl, FilesystemPicker.Single.Control(
	FilesystemPicker.Single(
		target = FilesystemPicker.Target.Files,
		name = arg.fullId,
		initialFolder = initialFolder,
		filenameGlob = filenameGlob,
		globTypes = setOf(FileBrowserType.File,  FileBrowserType.Symlink)
	)
) {

	constructor(
		arg: Arg,
		filenameGlob: String,
		nodes: List<Node>,
		mapKind: MapSourceKind? = null,
		folderer: (Node) -> String?
	) : this(
		arg,
		filenameGlob,
		folderFromFirstNode(nodes, folderer),
		mapKind
	)


	companion object {

		fun folderFromFirstNode(nodes: List<Node>, folderer: (node: Node) -> String?): String? =
			nodes.firstOrNull()
				?.let(folderer)
	}


	val default: String? get() = null

	override var argValue: ArgValue?
		get() =
			getValue()?.let { ArgValue.VPath(it) }
		set(v) {
			setValue((v as? ArgValue.VPath)?.value ?: default)
		}

	override fun isDefault(): Boolean =
		getValue() == default

	override var sourceControl: ArgInputControl? = null
	override var destControl : ArgInputControl? = null

	override var onChange: (() -> Unit)? = null

	init {
		// an empty picker with no parent folder starts where this field was last chosen (F8)
		input.memoryKey = arg.fullId
		mapKind?.let { kind ->
			input.installChooser {
				MapSourceDialog(
					kind = kind,
					filenameGlob = filenameGlob,
					initialFolder = initialFolder,
					currentPath = value?.takeIf { it != Arg.AUTO },
					memoryKey = input.memoryKey,
					startFolders = input.startFolders()
				).open { path ->
					value = path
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
