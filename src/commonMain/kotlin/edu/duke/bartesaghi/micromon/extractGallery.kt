package edu.duke.bartesaghi.micromon


data class ExtractGalleryCaption(
	val seriesName: String,
	val particleNumber: Int?
)


private val spikeName = Regex("""^(.*)_spk(\d+)$""")
private val virionSuffix = Regex("""_vir\d+$""")


fun parseExtractGalleryName(name: String): ExtractGalleryCaption {
	val match = spikeName.matchEntire(name)
	if (match != null) {
		val series = match.groupValues[1].replace(virionSuffix, "")
		val number = match.groupValues[2].trimStart('0').ifEmpty { "0" }.toInt()
		return ExtractGalleryCaption(series, number)
	}
	return ExtractGalleryCaption(name, null)
}


fun extractGalleryNameFromUrl(url: String): String? {
	val marker = "/extractGallery/"
	val start = url.indexOf(marker)
	if (start < 0) {
		return null
	}
	val rest = url.substring(start + marker.length)
	return rest.substringBefore("/image/").ifEmpty { null }
}


fun extractGalleryUrlWithSize(url: String, sizeId: String): String {
	val idx = url.lastIndexOf("/image/")
	if (idx < 0) {
		return url
	}
	return url.substring(0, idx) + "/image/" + sizeId
}
