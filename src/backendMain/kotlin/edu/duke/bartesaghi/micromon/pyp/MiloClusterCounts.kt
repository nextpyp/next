package edu.duke.bartesaghi.micromon.pyp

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

	/**
	 * Number of clusters pyp actually produced: cluster_counts.txt has one entry per cluster
	 * (range(n_cluster)), so this is the ground truth once the block has run.
	 */
	fun numClusters(jobDir: Path): Int? {
		val path = jobDir / "train" / "cluster_counts.txt"
		val text = try {
			if (!path.exists()) {
				return null
			}
			path.readText()
		} catch (_: Throwable) {
			return null
		}
		return text.split(Regex("[,\\s]+"))
			.count { it.toIntOrNull() != null }
			.takeIf { it > 0 }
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
		val columns = Compact.fileLabelColumns(footerBytes)
		if (columns.isEmpty()) {
			throw IllegalArgumentException("label column not found")
		}
		val labels = ArrayList<Int>()
		for (col in columns) {
			val start = if (col.dictionaryOffset > 0) col.dictionaryOffset else col.dataOffset
			file.seek(start)
			val chunk = ByteArray(col.compressedSize.toInt())
			file.readFully(chunk)
			labels.addAll(readLabelChunk(chunk, col.codec))
		}
		return labels.toIntArray()
	}

	private fun readLabelChunk(chunk: ByteArray, codec: Int): List<Int> {
		val buf = ByteBuffer.wrap(chunk)
		var dictionary: IntArray? = null
		val values = ArrayList<Int>()
		while (buf.hasRemaining()) {
			val header = Compact.readPageHeader(buf)
			if (header.compressedSize < 0 || header.compressedSize > buf.remaining()) {
				throw EOFException("truncated parquet page")
			}
			val raw = ByteArray(header.compressedSize)
			buf.get(raw)
			when (header.type) {
				PAGE_DICTIONARY -> {
					val page = decompress(raw, header.uncompressedSize, codec)
					dictionary = readPlainInt32(page, header.dictValues)
				}
				PAGE_DATA -> {
					val page = decompress(raw, header.uncompressedSize, codec)
					values.addAll(readDataPageV1(page, header.numValues, header.encoding, dictionary))
				}
				PAGE_DATA_V2 -> {
					values.addAll(readDataPageV2(raw, header, codec, dictionary))
				}
			}
		}
		return values
	}

	private fun readDataPageV1(page: ByteArray, numValues: Int, encoding: Int, dictionary: IntArray?): List<Int> {
		val buf = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN)
		if (buf.remaining() >= 4) {
			val levelsLen = buf.int
			if (levelsLen < 0 || levelsLen > buf.remaining()) {
				throw IllegalArgumentException("invalid definition-level length")
			}
			buf.position(buf.position() + levelsLen)
		}
		return readValues(buf, numValues, encoding, dictionary)
	}

	private fun readDataPageV2(raw: ByteArray, header: Compact.PageHeader, codec: Int, dictionary: IntArray?): List<Int> {
		val levels = header.repLevelsLen + header.defLevelsLen
		val valueBytes = raw.copyOfRange(levels, raw.size)
		val uncompressedValues = if (header.v2Compressed) {
			decompress(valueBytes, header.uncompressedSize - levels, codec)
		} else {
			valueBytes
		}
		val buf = ByteBuffer.wrap(uncompressedValues).order(ByteOrder.LITTLE_ENDIAN)
		return readValues(buf, header.numValues, header.encoding, dictionary)
	}

	private fun readValues(buf: ByteBuffer, numValues: Int, encoding: Int, dictionary: IntArray?): List<Int> {
		val bytes = ByteArray(buf.remaining())
		buf.get(bytes)
		return when (encoding) {
			ENC_PLAIN -> readPlainInt32(bytes, numValues).toList()
			ENC_RLE_DICTIONARY, ENC_PLAIN_DICTIONARY -> {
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
		val decoder = RleBitPackingDecoder(bitWidth, bytes, 1)
		return List(count) { dictionary[decoder.readInt()] }
	}

	private fun decompress(bytes: ByteArray, uncompressedSize: Int, codec: Int): ByteArray {
		return when (codec) {
			CODEC_UNCOMPRESSED -> bytes
			CODEC_GZIP -> {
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

	private const val PAGE_DATA = 0
	private const val PAGE_DICTIONARY = 2
	private const val PAGE_DATA_V2 = 3
	private const val ENC_PLAIN = 0
	private const val ENC_PLAIN_DICTIONARY = 2
	private const val ENC_RLE_DICTIONARY = 8
	private const val CODEC_UNCOMPRESSED = 0
	private const val CODEC_GZIP = 2

	private class RleBitPackingDecoder(private val bitWidth: Int, bytes: ByteArray, offset: Int) {
		private val buf = ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(ByteOrder.LITTLE_ENDIAN)
		private val valueBytes = ((bitWidth + 7) / 8).coerceAtLeast(0)
		private var remaining = 0
		private var current = 0
		private var packed = IntArray(0)
		private var packedPos = 0

		fun readInt(): Int {
			while (remaining == 0) {
				nextRun()
			}
			remaining -= 1
			return if (packed.isNotEmpty()) {
				packed[packedPos++]
			} else {
				current
			}
		}

		private fun nextRun() {
			packed = IntArray(0)
			packedPos = 0
			val header = readUnsignedVarInt()
			if (header and 1 == 0) {
				remaining = header ushr 1
				current = readPaddedInt()
			} else {
				val groups = header ushr 1
				remaining = groups * 8
				packed = readPacked(remaining)
			}
		}

		private fun readUnsignedVarInt(): Int {
			var result = 0
			var shift = 0
			while (true) {
				val b = buf.get().toInt() and 0xff
				result = result or ((b and 0x7f) shl shift)
				if (b and 0x80 == 0) {
					return result
				}
				shift += 7
			}
		}

		private fun readPaddedInt(): Int {
			var value = 0
			for (i in 0 until valueBytes) {
				value = value or ((buf.get().toInt() and 0xff) shl (8 * i))
			}
			return value
		}

		private fun readPacked(count: Int): IntArray {
			val out = IntArray(count)
			var buffer = 0
			var bits = 0
			for (i in 0 until count) {
				while (bits < bitWidth) {
					buffer = buffer or ((buf.get().toInt() and 0xff) shl bits)
					bits += 8
				}
				out[i] = buffer and ((1 shl bitWidth) - 1)
				buffer = buffer ushr bitWidth
				bits -= bitWidth
			}
			return out
		}
	}

	/** Minimal Thrift compact reader for the parquet footer and page headers. */
	private object Compact {
		const val STOP = 0
		const val BOOL_TRUE = 1
		const val BOOL_FALSE = 2
		const val BYTE = 3
		const val I16 = 4
		const val I32 = 5
		const val I64 = 6
		const val DOUBLE = 7
		const val BINARY = 8
		const val LIST = 9
		const val SET = 10
		const val MAP = 11
		const val STRUCT = 12

		data class LabelColumn(
			val codec: Int,
			val compressedSize: Long,
			val dataOffset: Long,
			val dictionaryOffset: Long
		)

		data class PageHeader(
			val type: Int,
			val uncompressedSize: Int,
			val compressedSize: Int,
			val numValues: Int,
			val encoding: Int,
			val dictValues: Int,
			val repLevelsLen: Int,
			val defLevelsLen: Int,
			val v2Compressed: Boolean
		)

		fun fileLabelColumns(footer: ByteArray): List<LabelColumn> {
			// path_in_schema = ["label"] is encoded as a 1-element binary list:
			// list header 0x18 (size 1, binary) + varint 5 + "label".
			val needle = byteArrayOf(0x18, 0x05, 'l'.code.toByte(), 'a'.code.toByte(), 'b'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte())
			val out = ArrayList<LabelColumn>()
			var from = 0
			while (true) {
				val at = indexOf(footer, needle, from)
				if (at < 0) {
					break
				}
				val buf = ByteBuffer.wrap(footer, at + needle.size, footer.size - at - needle.size)
				val p = Parser(buf)
				var codec = 0
				var compressed = 0L
				var dataOff = 0L
				var dictOff = 0L
				try {
					p.readStruct(startId = 3) { id, type ->
						when (id) {
							4 -> codec = p.readInt(type)
							7 -> compressed = p.readLong(type)
							9 -> dataOff = p.readLong(type)
							11 -> dictOff = p.readLong(type)
							else -> p.skip(type)
						}
					}
					if (compressed > 0 && dataOff > 0) {
						out.add(LabelColumn(codec, compressed, dataOff, dictOff))
					}
				} catch (_: Throwable) {
					// schema field named "label" is not a column chunk
				}
				from = at + 1
			}
			return out
		}

		private fun indexOf(hay: ByteArray, needle: ByteArray, from: Int): Int {
			val last = hay.size - needle.size
			var i = from
			while (i <= last) {
				var ok = true
				for (j in needle.indices) {
					if (hay[i + j] != needle[j]) {
						ok = false
						break
					}
				}
				if (ok) {
					return i
				}
				i += 1
			}
			return -1
		}

		fun readPageHeader(buf: ByteBuffer): PageHeader {
			val p = Parser(buf)
			var type = 0
			var uncompressed = 0
			var compressed = 0
			var numValues = 0
			var encoding = 0
			var dictValues = 0
			var repLevels = 0
			var defLevels = 0
			var v2Compressed = true
			p.readStruct { id, t ->
				when (id) {
					1 -> type = p.readInt(t)
					2 -> uncompressed = p.readInt(t)
					3 -> compressed = p.readInt(t)
					5 -> p.readStruct { hid, ht ->
						when (hid) {
							1 -> numValues = p.readInt(ht)
							2 -> encoding = p.readInt(ht)
							else -> p.skip(ht)
						}
					}
					7 -> p.readStruct { hid, ht ->
						when (hid) {
							1 -> dictValues = p.readInt(ht)
							else -> p.skip(ht)
						}
					}
					8 -> p.readStruct { hid, ht ->
						when (hid) {
							1 -> numValues = p.readInt(ht)
							4 -> encoding = p.readInt(ht)
							5 -> defLevels = p.readInt(ht)
							6 -> repLevels = p.readInt(ht)
							7 -> v2Compressed = p.readBool(ht)
							else -> p.skip(ht)
						}
					}
					else -> p.skip(t)
				}
			}
			return PageHeader(
				type, uncompressed, compressed, numValues, encoding, dictValues,
				repLevels, defLevels, v2Compressed
			)
		}

		class Parser(private val buf: ByteBuffer) {
			var lastFieldId = 0

			fun readStruct(startId: Int = 0, handler: (Int, Int) -> Unit) {
				val prev = lastFieldId
				lastFieldId = startId
				while (true) {
					val b = u8()
					if (b == STOP) {
						break
					}
					val type = b and 0x0f
					val delta = b ushr 4
					val id = if (delta == 0) {
						readZigzagI32()
					} else {
						lastFieldId + delta
					}
					lastFieldId = id
					handler(id, type)
				}
				lastFieldId = prev
			}

			fun readList(elem: (Int) -> Unit) {
				val b = u8()
				val type = b and 0x0f
				var size = b ushr 4
				if (size == 15) {
					size = readVarInt()
				}
				repeat(size) { elem(type) }
			}

			fun readInt(type: Int): Int =
				when (type) {
					BYTE -> u8().toByte().toInt()
					I16, I32 -> readZigzagI32()
					I64 -> readZigzagI64().toInt()
					BOOL_TRUE -> 1
					BOOL_FALSE -> 0
					else -> throw IllegalArgumentException("not an int field: $type")
				}

			fun readLong(type: Int): Long =
				when (type) {
					BYTE -> u8().toLong()
					I16, I32 -> readZigzagI32().toLong()
					I64 -> readZigzagI64()
					else -> throw IllegalArgumentException("not a long field: $type")
				}

			fun readBool(type: Int): Boolean =
				when (type) {
					BOOL_TRUE -> true
					BOOL_FALSE -> false
					else -> readInt(type) != 0
				}

			fun readBinary(): ByteArray {
				val n = readVarInt()
				val out = ByteArray(n)
				buf.get(out)
				return out
			}

			fun skip(type: Int) {
				when (type) {
					STOP, BOOL_TRUE, BOOL_FALSE -> {}
					BYTE -> u8()
					I16, I32 -> readZigzagI32()
					I64 -> readZigzagI64()
					DOUBLE -> buf.position(buf.position() + 8)
					13 -> buf.position(buf.position() + 16) // Thrift UUID
					BINARY -> {
						val n = readVarInt()
						buf.position(buf.position() + n)
					}
					LIST, SET -> readList { skip(it) }
					MAP -> {
						val b = u8()
						val k = b ushr 4
						val v = b and 0x0f
						var size = 0
						if (k != 0 || v != 0) {
							size = readVarInt()
						}
						repeat(size) {
							skip(k)
							skip(v)
						}
					}
					STRUCT -> readStruct { _, t -> skip(t) }
					else -> throw IllegalArgumentException("unknown thrift type $type")
				}
			}

			private fun u8(): Int {
				if (!buf.hasRemaining()) {
					throw EOFException("truncated thrift")
				}
				return buf.get().toInt() and 0xff
			}

			private fun readVarInt(): Int {
				var result = 0
				var shift = 0
				while (true) {
					val b = u8()
					result = result or ((b and 0x7f) shl shift)
					if (b and 0x80 == 0) {
						return result
					}
					shift += 7
				}
			}

			private fun readZigzagI32(): Int {
				val n = readVarInt()
				return (n ushr 1) xor -(n and 1)
			}

			private fun readZigzagI64(): Long {
				var result = 0L
				var shift = 0
				while (true) {
					val b = u8()
					result = result or ((b.toLong() and 0x7f) shl shift)
					if (b and 0x80 == 0) {
						return (result ushr 1) xor -(result and 1L)
					}
					shift += 7
				}
			}
		}
	}
}
