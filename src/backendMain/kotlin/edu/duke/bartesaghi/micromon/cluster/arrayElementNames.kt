package edu.duke.bartesaghi.micromon.cluster


/**
 * The micrograph or tilt-series each element of an array job works on, as far as its command says:
 * element 1's names first, and several for one element when the array was bundled.
 *
 * pyp writes one command per file into a swarm file and hands us those lines as a grid, so the name is
 * already here - `--file 'raw/TS_01'` - and finding it needs no reading of the job's log, nor of the
 * swarm file itself. Which matters: both live on shared storage, and an array can have thousands of
 * elements.
 *
 * Empty when the elements are not named, ie a session's array, whose single command picks its own line
 * out of the swarm file at run time, and jobs whose elements are iterations or classes rather than
 * files. Empty too for a job whose commands were spilled to a file that has since gone.
 */
fun Commands.arrayElementNames(): List<List<String>> =
	when (this) {
		is CommandsGrid -> commands.map { commandFileNames(it) }
		else -> emptyList()
	}


/** File names carried by one array element's commands, in order, without duplicates. */
fun commandFileNames(commands: List<String>): List<String> =
	commands.mapNotNull { pypFileArgument(it) }
		.distinct()


/**
 * Whether an array's elements are named, without paying to name every one of them.
 *
 * Only the first element is asked, since a grid either came from a swarm of per-file commands or it did
 * not. Lets the website leave the search control out entirely rather than offer one that can only
 * answer nothing.
 */
fun Commands.arrayElementsAreNamed(): Boolean =
	this is CommandsGrid
		&& commands.firstOrNull()?.any { pypFileArgument(it) != null } == true


/**
 * The file a pyp command was given, with any directory dropped, or null if it was given none.
 *
 * The name is a micrograph or a tilt-series, and arrives quoted, inside a longer `/bin/bash -c "..."`
 * that pyp built for one line of a swarm file:
 *
 * 	... export cspswarm=cspswarm; /opt/pyp/bin/run/pyp --file 'TS_01' --path '...' 2>&1 | tee ...
 * 	... export sprswarm=sprswarm; /opt/pyp/bin/run/pyp --file 'raw/14sep05c_00024sq.frames' --path ...
 *
 * so the quotes have to be part of the match: an unquoted `\S+` would take the closing one with it.
 */
private fun pypFileArgument(command: String): String? =
	fileArgument.find(command)
		?.groupValues
		// exactly one of the three alternatives matched, and the others are empty
		?.drop(1)
		?.firstOrNull { it.isNotEmpty() }
		?.substringAfterLast('/')
		?.takeIf { it.isNotEmpty() }

private val fileArgument = Regex("""--file\s+(?:'([^']*)'|"([^"]*)"|(\S+))""")
