package edu.duke.bartesaghi.micromon.transfers

import edu.duke.bartesaghi.micromon.linux.userprocessor.Response.Stat
import edu.duke.bartesaghi.micromon.linux.userprocessor.readStringAs
import edu.duke.bartesaghi.micromon.linux.userprocessor.statAs
import io.kvision.remote.ServiceException
import java.nio.file.Path
import kotlin.io.path.div


/**
 * Reads `manifest.json` from a bundle directory, or from the sidecar an export
 * writes next to an archive (`<name>.nextpyp.tbz.manifest.json`).
 *
 * The archive itself leads with the same manifest, but reading one member out of
 * a multi-gigabyte tar through the user processor would have to stream the rest
 * of the file, so the sidecar is the supported way to open an archive.
 */
object BundleIO {

	suspend fun readManifest(path: Path, osUsername: String?): BundleManifest {
		when (path.statAs(osUsername)) {
			Stat.Dir -> {
				val text = (path / BundleManifest.FILE).readStringAs(osUsername)
				return BundleManifest.fromJson(text)
			}
			is Stat.File -> {
				val sidecar = Path.of(path.toString() + ".manifest.json")
				if (sidecar.statAs(osUsername) is Stat.File) {
					return BundleManifest.fromJson(sidecar.readStringAs(osUsername))
				}
				throw ServiceException(
					"No manifest next to this archive. Look for ${sidecar.fileName} in the same folder."
				)
			}
			else -> throw ServiceException("Bundle not found: $path")
		}
	}
}
