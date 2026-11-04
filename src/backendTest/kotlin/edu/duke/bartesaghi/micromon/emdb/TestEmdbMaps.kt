package edu.duke.bartesaghi.micromon.emdb

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream


class TestEmdbMaps : FunSpec({

	test("parseCode normalizes a numeric code and keeps leading zeros") {
		val id = EmdbMaps.parseCode("12345").shouldNotBeNull()
		id.emdb shouldBe "EMD-12345"
		id.primaryLocalName shouldBe "emd_12345.mrc"
		EmdbMaps.parseCode("emd-0040").shouldNotBeNull().emdb shouldBe "EMD-0040"
		EmdbMaps.parseCode("EMD-0040").shouldNotBeNull().digits shouldBe "0040"
		EmdbMaps.localMrcName(EmdbMaps.parseCode("0040")!!, "emd_0040_msk_1.map") shouldBe "emd_0040_msk_1.mrc"
		EmdbMaps.parseCode("not-a-code").shouldBeNull()
	}

	test("parseEntry lists zero, one, or several deposited masks") {
		val id = EmdbMaps.parseCode("0040")!!

		val none = EmdbMaps.parseEntry(id, """
			{"admin":{"title":"No mask"},"map":{"file":"emd_0040.map.gz"}}
		""".trimIndent())
		none.title shouldBe "No mask"
		none.primaryMap shouldBe "emd_0040.map.gz"
		none.masks shouldBe emptyList()

		val one = EmdbMaps.parseEntry(id, """
			{"admin":{"title":"One"},"map":{"file":"emd_0040.map.gz"},
			 "interpretation":{"segmentation_list":{"segmentation":{"file":"emd_0040_msk_1.map"}}}}
		""".trimIndent())
		one.masks shouldBe listOf("emd_0040_msk_1.map")

		val several = EmdbMaps.parseEntry(id, """
			{"admin":{"title":"Several"},"map":{"file":"emd_0040.map.gz"},
			 "interpretation":{"segmentation_list":{"segmentation":[
			   {"file":"emd_0040_msk_1.map"},
			   {"file":"emd_0040_msk_2.map"},
			   {"file":"other.txt"},
			   {"file":"emd_0040_msk_1.map"}
			 ]}}}
		""".trimIndent())
		several.masks shouldBe listOf("emd_0040_msk_1.map", "emd_0040_msk_2.map")
		EmdbMaps.relativePath(several, "emd_0040.map.gz") shouldBe "map/emd_0040.map.gz"
		EmdbMaps.relativePath(several, "emd_0040_msk_2.map") shouldBe "masks/emd_0040_msk_2.map"
		shouldThrow<EmdbException> {
			EmdbMaps.relativePath(several, "emd_0040_half_map_1.map.gz")
		}
	}

	test("parseEntry reads dimensions, pixel size, and intensity limits") {
		val id = EmdbMaps.parseCode("0040")!!
		val entry = EmdbMaps.parseEntry(id, """
			{"admin":{"title":"Meta"},"map":{
			  "file":"emd_0040.map.gz",
			  "dimensions":{"col":64,"row":32,"sec":16},
			  "pixel_spacing":{
			    "x":{"units":"Å","valueOf_":"1.50"},
			    "y":{"units":"Å","valueOf_":"1.50"},
			    "z":{"units":"Å","valueOf_":"1.50"}
			  },
			  "statistics":{"minimum":-0.25,"maximum":1.5},
			  "symmetry":{"space_group":1}
			},
			"structure_determination_list":{"structure_determination":{"image_processing":{"final_reconstruction":{
			  "resolution":[
			    {"res_type":"OTHER","units":"Å","valueOf_":"9.9"},
			    {"res_type":"BY AUTHOR","units":"Å","valueOf_":"3.4"}
			  ],
			  "applied_symmetry":{"point_group":"C1"}
			}}}},"interpretation":{"segmentation_list":{"segmentation":[
			  {"file":"emd_0040_msk_1.map"},
			  {"file":"emd_0040_msk_2.map","dimensions":{"col":"8","row":"8","sec":"8"},
			   "pixel_spacing":{"x":{"units":"Å","valueOf_":"1.1"},"y":{"units":"Å","valueOf_":"1.2"},"z":{"units":"Å","valueOf_":"1.3"}},
			   "statistics":{"minimum":0}}
			]}}}
		""".trimIndent())
		val primary = entry.maps.first { it.file == "emd_0040.map.gz" }
		primary.dimensions shouldBe "64 × 32 × 16"
		primary.pixelSize shouldBe "1.50 Å"
		primary.resolution shouldBe "3.4 Å"
		primary.symmetry shouldBe "C1"
		primary.intensity shouldBe "-0.25 to 1.5"
		val plain = entry.maps.first { it.file == "emd_0040_msk_1.map" }
		plain.dimensions.shouldBeNull()
		plain.pixelSize.shouldBeNull()
		plain.resolution shouldBe "3.4 Å"
		plain.symmetry shouldBe "C1"
		plain.intensity.shouldBeNull()
		val detailed = entry.maps.first { it.file == "emd_0040_msk_2.map" }
		detailed.dimensions shouldBe "8 × 8 × 8"
		detailed.pixelSize shouldBe "1.1 × 1.2 × 1.3 Å"
		detailed.intensity shouldBe "0"
	}

	test("symmetry prefers helical parameters, then a non-P1 space group") {
		val id = EmdbMaps.parseCode("0078")!!
		val helical = EmdbMaps.parseEntry(id, """
			{"map":{"file":"emd_0078.map.gz"},
			 "structure_determination_list":{"structure_determination":{"image_processing":{"final_reconstruction":{
			   "applied_symmetry":{"helical_parameters":{
			     "axial_symmetry":"C2",
			     "delta_z":{"units":"Å","valueOf_":"4.7"},
			     "delta_phi":{"units":"deg","valueOf_":"-0.6"}
			   }}
			 }}}}}
		""".trimIndent())
		helical.maps.first().symmetry shouldBe "C2, rise 4.7 Å, twist -0.6°"
		helical.maps.first().resolution.shouldBeNull()

		val crystal = EmdbMaps.parseEntry(id, """
			{"map":{"file":"emd_0078.map.gz","symmetry":{"space_group":"19"}}}
		""".trimIndent())
		crystal.maps.first().symmetry shouldBe "space group 19"
	}

	test("thumbnail url follows the EMDB image path") {
		fun url(code: String) = EmdbMaps.thumbnailUrl(EmdbMaps.parseCode(code)!!)
		url("0040") shouldBe "https://www.ebi.ac.uk/emdb/static/em/00/0040/images/400_0040.gif"
		url("1234") shouldBe "https://www.ebi.ac.uk/emdb/static/em/12/1234/images/400_1234.gif"
		url("11638") shouldBe "https://www.ebi.ac.uk/emdb/static/em/11/6/11638/images/400_11638.gif"
		url("40") shouldBe "https://www.ebi.ac.uk/emdb/static/em/00/0040/images/400_0040.gif"
	}

	test("openDecoded inflates gzip and accepts a plain MRC map") {
		val header = littleEndianHeader()
		val gzipped = ByteArrayOutputStream().use { out ->
			GZIPOutputStream(out).use { gzip -> gzip.write(header) }
			out.toByteArray()
		}
		EmdbMaps.openDecoded(ByteArrayInputStream(gzipped)).use { decoded ->
			decoded.readNBytes(4) shouldBe header.copyOfRange(0, 4)
		}
		EmdbMaps.openDecoded(ByteArrayInputStream(header)).use { decoded ->
			decoded.readNBytes(4) shouldBe header.copyOfRange(0, 4)
		}
	}

	test("openDecoded rejects a gzip payload that is not an MRC map") {
		val gzipped = ByteArrayOutputStream().use { out ->
			GZIPOutputStream(out).use { gzip -> gzip.write("this is not a map".toByteArray()) }
			out.toByteArray()
		}
		shouldThrow<EmdbException> {
			EmdbMaps.openDecoded(ByteArrayInputStream(gzipped)).close()
		}
		val zeros = ByteArray(1024)
		shouldThrow<EmdbException> {
			EmdbMaps.openDecoded(ByteArrayInputStream(zeros)).close()
		}
	}

	test("search query combines author and description") {
		EmdbMaps.searchQuery("  ", "").shouldBeNull()
		EmdbMaps.searchQuery(" Cheng Y ", "") shouldBe """authors:"Cheng Y""""
		EmdbMaps.searchQuery("", "apoferritin") shouldBe
			"""(name:"apoferritin" OR description:"apoferritin")"""
		EmdbMaps.searchQuery("""Nakane " """, "apoferritin") shouldBe
			"""authors:"Nakane" AND (name:"apoferritin" OR description:"apoferritin")"""
	}

	test("search response reads id, title, description, and authors") {
		val json = """
			{"entries":[
				{"id":"EMD-11638","fields":{"name":["Apoferritin"],"description":["Sample"],"authors":["Nakane T"]}},
				{"id":"EMD-1","fields":{}}
			]}
		""".trimIndent()
		val hits = EmdbMaps.parseSearch(json)
		hits.size shouldBe 2
		hits[0].id shouldBe "EMD-11638"
		hits[0].title shouldBe "Apoferritin"
		hits[0].description shouldBe "Sample"
		hits[0].authors shouldBe "Nakane T"
		hits[1].title shouldBe "EMD-1"
	}
})

private fun littleEndianHeader(): ByteArray {
	val header = ByteArray(1024)
	putIntLe(header, 0, 8)
	putIntLe(header, 4, 8)
	putIntLe(header, 8, 8)
	putIntLe(header, 12, 2)
	header[208] = 'M'.code.toByte()
	header[209] = 'A'.code.toByte()
	header[210] = 'P'.code.toByte()
	header[211] = ' '.code.toByte()
	header[212] = 0x44
	header[213] = 0x41
	header[214] = 0
	header[215] = 0
	return header
}

private fun putIntLe(buf: ByteArray, offset: Int, value: Int) {
	buf[offset] = value.toByte()
	buf[offset + 1] = (value shr 8).toByte()
	buf[offset + 2] = (value shr 16).toByte()
	buf[offset + 3] = (value shr 24).toByte()
}
