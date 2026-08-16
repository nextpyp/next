package edu.duke.bartesaghi.micromon.pyp

import org.apache.parquet.column.values.rle.RunLengthBitPackingHybridDecoder
import org.apache.parquet.format.CompressionCodec
import org.apache.parquet.format.Encoding
import org.apache.parquet.format.PageType
import org.apache.parquet.format.Util
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.readText


/** Particle counts per MiLoPYP cluster, from PYP sidecar text or the interactive parquet. */
object MiloClusterCounts {

	fun read(jobDir: Path, n: Int): List<Int> {
		if (n <= 0) {
			return emptyList()
		}
		val fromTxt = readTxt(jobDir / "train" / "cluster_counts.txt", n)
		if (fromTxt != null && fromTxt.any { it > 0 }) {
			return fromTxt
		}
		val fromParquet = readParquetLabels(jobDir / "train" / "interactive_info_parquet.gzip")
			?: return fromTxt ?: List(n) { 0 }
		return countsFromLabels(fromParquet, n)
	}

	internal fun countsFromLabels(labels: IntArray, n: Int): List<Int> {
		if (n <= 0) {
			return emptyList()
		}
		val hist = HashMap<Int, Int>()
		var minL = Int.MAX_VALUE
		var maxL = Int.MIN_VALUE
		for (label in labels) {
			hist[label] = (hist[label] ?: 0) + 1
			if (label < minL) minL = label
			if (label > maxL) maxL = label
		}
		if (hist.isEmpty()) {
			return List(n) { 0 }
		}
		// plot_2d.py iterates i in range(n_cluster) and labels are assign+1 with 0=outlier,
		// so the matrix rows are 0..n-1. Our cluster numbers are 1..n.
		val zeroBased = minL == 0 && maxL <= n - 1
		return (1..n).map { clusterNum ->
			val key = if (zeroBased) clusterNum - 1 else clusterNum
			hist[key] ?: 0
		}
	}

	private fun readTxt(path: Path, n: Int): List<Int>? {
		val text = try {
			if (!path.exists()) {
				return null
			}
			path.readText()
		} catch (_: Throwable) {
			return null
		}
		val nums = text.split(Regex("[,\\s]+")).mapNotNull { it.toIntOrNull() }
		if (nums.isEmpty()) {
			return null
		}
		return (0 until n).map { nums.getOrElse(it) { 0 } }
	}

	private fun readParquetLabels(path: Path): IntArray? {
		if (!path.exists()) {
			return null
		}
		return try {
			RandomAccessFile(path.toFile(), "r").use { file ->
				readParquetLabels(file)
			}
		} catch (_: Throwable) {
			null
		}
	}

	private fun readParquetLabels(file: RandomAccessFile): IntArray {
		val len = file.length()
		if (len < 8) {
			throw EOFException("parquet file too small")
		}
		file.seek(len - 8)
		val footerLen = file.readUnsignedIntLE()
		val magic = ByteArray(4)
		file.readFully(magic)
		if (String(magic) != "PAR1") {
			throw IllegalArgumentException("not a parquet file")
		}
		file.seek(len - 8 - footerLen)
		val footerBytes = ByteArray(footerLen.toInt())
		file.readFully(footerBytes)
		val meta = Util.readFileMetaData(ByteArrayInputStream(footerBytes))
		val labels = ArrayList<Int>()
		for (rowGroup in meta.row_groups) {
			val col = rowGroup.columns.firstOrNull { chunk ->
				chunk.meta_data.path_in_schema.lastOrNull() == "label"
			} ?: continue
			val md = col.meta_data
			val start = if (md.isSetDictionary_page_offset && md.dictionary_page_offset > 0) {
				md.dictionary_page_offset
			} else {
				md.data_page_offset
			}
			file.seek(start)
			val chunk = ByteArray(md.total_compressed_size.toInt())
			file.readFully(chunk)
			labels.addAll(readLabelChunk(chunk, md.codec))
		}
		return labels.toIntArray()
	}

	private fun readLabelChunk(chunk: ByteArray, codec: CompressionCodec): List<Int> {
		val input = ByteArrayInputStream(chunk)
		var dictionary: IntArray? = null
		val values = ArrayList<Int>()
		while (input.available() > 0) {
			val header = Util.readPageHeader(input)
			val raw = ByteArray(header.compressed_page_size)
			var read = 0
			while (read < raw.size) {
				val n = input.read(raw, read, raw.size - read)
				if (n < 0) {
					throw EOFException("truncated parquet page")
				}
				read += n
			}
			when (header.type) {
				PageType.DICTIONARY_PAGE -> {
					val page = decompress(raw, header.uncompressed_page_size, codec)
					dictionary = readPlainInt32(page, header.dictionary_page_header.num_values)
				}
				PageType.DATA_PAGE -> {
					val page = decompress(raw, header.uncompressed_page_size, codec)
					val num = header.data_page_header.num_values
					values.addAll(readDataPageV1(page, num, header.data_page_header.encoding, dictionary))
				}
				PageType.DATA_PAGE_V2 -> {
					values.addAll(readDataPageV2(raw, header, codec, dictionary))
				}
				else -> {
					// skip index pages
				}
			}
		}
		return values
	}

	private fun readDataPageV1(page: ByteArray, numValues: Int, encoding: Encoding, dictionary: IntArray?): List<Int> {
		val buf = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN)
		// optional INT32: skip definition levels (4-byte length + payload)
		if (buf.remaining() >= 4) {
			val levelsLen = buf.int
			if (levelsLen < 0 || levelsLen > buf.remaining()) {
				throw IllegalArgumentException("invalid definition-level length")
			}
			buf.position(buf.position() + levelsLen)
		}
		return readValues(buf, numValues, encoding, dictionary)
	}

	private fun readDataPageV2(raw: ByteArray, header: org.apache.parquet.format.PageHeader, codec: CompressionCodec, dictionary: IntArray?): List<Int> {
		val v2 = header.data_page_header_v2
		val levels = v2.repetition_levels_byte_length + v2.definition_levels_byte_length
		val valueBytes = raw.copyOfRange(levels, raw.size)
		val uncompressedValues = if (v2.isIs_compressed) {
			decompress(valueBytes, header.uncompressed_page_size - levels, codec)
		} else {
			valueBytes
		}
		val buf = ByteBuffer.wrap(uncompressedValues).order(ByteOrder.LITTLE_ENDIAN)
		return readValues(buf, v2.num_values, v2.encoding, dictionary)
	}

	private fun readValues(buf: ByteBuffer, numValues: Int, encoding: Encoding, dictionary: IntArray?): List<Int> {
		val bytes = ByteArray(buf.remaining())
		buf.get(bytes)
		return when (encoding) {
			Encoding.PLAIN -> readPlainInt32(bytes, numValues).toList()
			Encoding.RLE_DICTIONARY, Encoding.PLAIN_DICTIONARY -> {
				val dict = dictionary ?: throw IllegalArgumentException("dictionary page missing")
				readDictionaryInts(bytes, numValues, dict)
			}
			else -> throw IllegalArgumentException("unsupported parquet encoding: $encoding")
		}
	}

	private fun readPlainInt32(bytes: ByteArray, count: Int): IntArray {
		val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
		return IntArray(count) { buf.int }
	}

	private fun readDictionaryInts(bytes: ByteArray, count: Int, dictionary: IntArray): List<Int> {
		if (bytes.isEmpty() || count == 0) {
			return emptyList()
		}
		val bitWidth = bytes[0].toInt() and 0xff
		val decoder = RunLengthBitPackingHybridDecoder(
			bitWidth,
			ByteArrayInputStream(bytes, 1, bytes.size - 1)
		)
		return List(count) { dictionary[decoder.readInt()] }
	}

	private fun decompress(bytes: ByteArray, uncompressedSize: Int, codec: CompressionCodec): ByteArray {
		return when (codec) {
			CompressionCodec.UNCOMPRESSED -> bytes
			CompressionCodec.GZIP -> {
				GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
					val out = ByteArray(uncompressedSize)
					var off = 0
					while (off < out.size) {
						val n = gzip.read(out, off, out.size - off)
						if (n < 0) break
						off += n
					}
					out
				}
			}
			else -> throw IllegalArgumentException("unsupported parquet compression: $codec")
		}
	}

	private fun RandomAccessFile.readUnsignedIntLE(): Long {
		val b0 = readUnsignedByte()
		val b1 = readUnsignedByte()
		val b2 = readUnsignedByte()
		val b3 = readUnsignedByte()
		return b0.toLong() or (b1.toLong() shl 8) or (b2.toLong() shl 16) or (b3.toLong() shl 24)
	}
}
