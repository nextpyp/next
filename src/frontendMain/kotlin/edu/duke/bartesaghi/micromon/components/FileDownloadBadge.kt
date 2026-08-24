package edu.duke.bartesaghi.micromon.components

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.services.FileDownloadData
import edu.duke.bartesaghi.micromon.services.Option
import edu.duke.bartesaghi.micromon.services.unwrap
import io.kvision.html.Div
import io.kvision.html.span


class FileDownloadBadge(
	filetype: String,
	var url: String? = null,
	var filename: String? = null,
	var loader: (suspend () -> Option<FileDownloadData>)? = null
) : Div(classes = setOf("file-download-badge")) {

	data class Info(
		val data: FileDownloadData,
		val href: String,
		val filename: String
	)

	val link = LinkBadge()
		.apply {
			leftElem.iconStyled("fas fa-download", classes = setOf("icon"))
			leftElem.span(filetype)
		}

	init {
		add(link)
		showEmpty()
	}

	fun load() {

		val loader = loader
			?: run {
				showEmpty()
				return
			}

		AppScope.launch {
			try {
				val data = loader()
					.unwrap()
				show(data)
			} catch (t: Throwable) {
				t.reportError("Failed to get file download data")
				link.rightElem.removeAll()
				link.rightElem.content = "error"
				link.rightColor = LinkBadge.Color.Red
			}
		}
	}

	fun show(data: FileDownloadData?) {
		if (data == null) {
			showEmpty()
			return
		}
		link.rightElem.removeAll()
		link.rightElem.content = data.bytes.toBytesString()
		link.rightColor = LinkBadge.Color.Green
		link.href = url
		filename?.let { link.download = it }
	}

	fun showEmpty() {
		link.rightElem.removeAll()
		link.rightElem.content = LABEL_UNAVAILABLE
		link.rightColor = LinkBadge.Color.Grey
		link.href = null
		link.download = null
	}

	companion object {
		/** Shown both before loading and when there's nothing to download, so the label never flips. */
		private const val LABEL_UNAVAILABLE = "not available"
	}
}
