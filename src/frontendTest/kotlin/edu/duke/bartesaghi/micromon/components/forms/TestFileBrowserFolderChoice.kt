package edu.duke.bartesaghi.micromon.components.forms

import io.kvision.test.SimpleSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull


/** Issue 180: what Choose Folder takes once a folder is listed. */
class TestFileBrowserFolderChoice : SimpleSpec {

	private val listed = "/data/project/tomo-segmentation-B221"
	private val entries = listOf("$listed/mrc", "$listed/log")

	@Test
	fun aStaleValueGivesWayToTheListedFolder() {
		run {
			// the value of a deleted block, then a new folder typed and listed
			val stale = "/data/project/tomo-segmentation-B183/mrc"
			assertEquals(listed, FileBrowser.folderChoiceOnShow(stale, listed, entries))
		}
	}

	@Test
	fun aValueListedInTheFolderIsKept() {
		run {
			// opening the picker on a field's value lists its containing folder
			assertEquals("$listed/mrc", FileBrowser.folderChoiceOnShow("$listed/mrc", listed, entries))
		}
	}

	@Test
	fun aValueWithATrailingSlashIsKept() {
		run {
			assertEquals("$listed/mrc", FileBrowser.folderChoiceOnShow("$listed/mrc/", listed, entries))
		}
	}

	@Test
	fun noValueTakesTheListedFolder() {
		run {
			assertEquals(listed, FileBrowser.folderChoiceOnShow(null, listed, entries))
		}
	}

	@Test
	fun theRootListIsNotAFolderToChoose() {
		run {
			assertNull(FileBrowser.folderChoiceOnShow("/gone/mrc", null, listOf("/data", "/scratch")))
			assertEquals("/data", FileBrowser.folderChoiceOnShow("/data", null, listOf("/data", "/scratch")))
		}
	}
}
