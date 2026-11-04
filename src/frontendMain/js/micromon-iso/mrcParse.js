/**
 * Parse a little-endian MRC/CCP4 map into a float volume in XYZ order.
 * Values are left in file units (no min/max normalization).
 *
 * @param {ArrayBuffer|Uint8Array} input
 */
export function parseMrc(input) {
	const bytes = input instanceof ArrayBuffer
		? new Uint8Array(input)
		: input;
	if (!(bytes instanceof Uint8Array)) {
		throw new Error("MRC data must be an ArrayBuffer");
	}
	if (bytes.byteLength < 1024) {
		throw new Error("MRC file is shorter than the 1024-byte header (" + bytes.byteLength + " bytes)");
	}

	const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
	const little = detectLittleEndian(view);
	if (!little) {
		throw new Error("Big-endian MRC files are not supported");
	}

	const columns = view.getInt32(0, true);
	const rows = view.getInt32(4, true);
	const sections = view.getInt32(8, true);
	const mode = view.getInt32(12, true);
	const columnStart = view.getInt32(16, true);
	const rowStart = view.getInt32(20, true);
	const sectionStart = view.getInt32(24, true);
	const mx = view.getInt32(28, true);
	const my = view.getInt32(32, true);
	const mz = view.getInt32(36, true);
	const xlen = view.getFloat32(40, true);
	const ylen = view.getFloat32(44, true);
	const zlen = view.getFloat32(48, true);
	let mapc = view.getInt32(64, true);
	let mapr = view.getInt32(68, true);
	let maps = view.getInt32(72, true);
	const nsymbt = view.getInt32(92, true);
	const xorigin = view.getFloat32(196, true);
	const yorigin = view.getFloat32(200, true);
	const zorigin = view.getFloat32(204, true);

	if (mode === 3 || mode === 4) {
		throw new Error("Complex MRC data (mode " + mode + ") is not supported");
	}
	const bytesPerVoxel = bytesForMode(mode);
	if (bytesPerVoxel === 0) {
		throw new Error("Unsupported MRC mode " + mode);
	}
	if (nsymbt < 0) {
		throw new Error("MRC extended header size is negative (" + nsymbt + ")");
	}

	if (mapc === 0 && mapr === 0 && maps === 0) {
		mapc = 1;
		mapr = 2;
		maps = 3;
	}
	const axes = [mapc, mapr, maps];
	if (axes[0] === axes[1] || axes[1] === axes[2] || axes[0] === axes[2]
		|| axes.some(function (axis) { return axis < 1 || axis > 3; })) {
		throw new Error("MRC axis order (mapc, mapr, maps) = (" + mapc + ", " + mapr + ", " + maps + ") is not a permutation of XYZ");
	}

	if (columns < 1 || rows < 1 || sections < 1
		|| columns > 4096 || rows > 4096 || sections > 4096) {
		throw new Error("MRC dimensions " + columns + "x" + rows + "x" + sections + " are outside the supported range");
	}

	const voxelCount = columns * rows * sections;
	const dataStart = 1024 + nsymbt;
	const dataBytes = voxelCount * bytesPerVoxel;
	if (dataStart + dataBytes > bytes.byteLength) {
		throw new Error(
			"MRC file is truncated: need " + (dataStart + dataBytes)
			+ " bytes for mode " + mode + " and " + columns + "x" + rows + "x" + sections
			+ ", have " + bytes.byteLength
		);
	}

	const counts = [columns, rows, sections];
	const starts = [columnStart, rowStart, sectionStart];
	function along(axis) {
		return counts[axes.indexOf(axis)];
	}
	function startAlong(axis) {
		return starts[axes.indexOf(axis)];
	}

	const nx = along(1);
	const ny = along(2);
	const nz = along(3);
	const data = new Float32Array(voxelCount);
	const identity = mapc === 1 && mapr === 2 && maps === 3;

	if (identity && mode === 2 && (bytes.byteOffset + dataStart) % 4 === 0) {
		data.set(new Float32Array(bytes.buffer, bytes.byteOffset + dataStart, voxelCount));
	} else if (identity) {
		readIdentity(view, dataStart, mode, data);
	} else {
		readReordered(view, dataStart, mode, data, columns, rows, mapc, mapr, maps, nx, ny);
	}

	let min = Infinity;
	let max = -Infinity;
	let sum = 0;
	let sumSq = 0;
	for (let i = 0; i < data.length; i++) {
		const value = data[i];
		if (value < min) min = value;
		if (value > max) max = value;
		sum += value;
		sumSq += value * value;
	}
	if (data.length === 0) {
		min = 0;
		max = 0;
	}
	const mean = sum / data.length;
	const variance = Math.max(0, sumSq / data.length - mean * mean);
	const rms = Math.sqrt(variance);

	const sampling = [mx, my, mz];
	const lengths = [xlen, ylen, zlen];
	const sizes = [nx, ny, nz];
	const voxel = [1, 1, 1];
	for (let axis = 0; axis < 3; axis++) {
		const samples = sampling[axis] > 0 ? sampling[axis] : sizes[axis];
		if (lengths[axis] > 0 && samples > 0) {
			voxel[axis] = lengths[axis] / samples;
		}
	}

	const headerOrigin = [xorigin, yorigin, zorigin];
	const originSet = headerOrigin[0] !== 0 || headerOrigin[1] !== 0 || headerOrigin[2] !== 0;
	const origin = [0, 0, 0];
	for (let axis = 0; axis < 3; axis++) {
		origin[axis] = originSet ? headerOrigin[axis] : startAlong(axis + 1) * voxel[axis];
	}

	return {
		data: data,
		nx: nx,
		ny: ny,
		nz: nz,
		voxelX: voxel[0],
		voxelY: voxel[1],
		voxelZ: voxel[2],
		originX: origin[0],
		originY: origin[1],
		originZ: origin[2],
		min: min,
		max: max,
		mean: mean,
		rms: rms,
		mode: mode
	};
}

/**
 * Bin densities into `bins` counts spanning [min, max]. Large volumes are
 * subsampled so building the histogram does not hitch the page.
 * @param {Float32Array} data
 * @param {number} min
 * @param {number} max
 * @param {number} bins
 * @returns {Uint32Array}
 */
export function densityHistogram(data, min, max, bins) {
	const counts = new Uint32Array(bins);
	const span = max - min;
	if (!(bins > 0)) return counts;
	if (!(span > 0)) {
		if (data.length > 0) counts[0] = data.length;
		return counts;
	}
	const step = Math.max(1, Math.floor(data.length / 300000));
	for (let i = 0; i < data.length; i += step) {
		const value = data[i];
		if (value !== value) continue;
		let bin = ((value - min) / span * bins) | 0;
		if (bin < 0) bin = 0;
		else if (bin >= bins) bin = bins - 1;
		counts[bin]++;
	}
	return counts;
}

/**
 * Contour level used the first time a map is shown: mean + 3 standard deviations.
 */
export function defaultLevel(volume) {
	if (!(volume.rms > 0) || !isFinite(volume.mean)) {
		return (volume.min + volume.max) / 2;
	}
	const level = volume.mean + 3 * volume.rms;
	if (level < volume.min) return volume.min;
	if (level > volume.max) return volume.max;
	return level;
}

function isSupportedMode(mode) {
	return mode === 0 || mode === 1 || mode === 2 || mode === 6 || mode === 12;
}

function bytesForMode(mode) {
	if (mode === 0) return 1;
	if (mode === 1 || mode === 6 || mode === 12) return 2;
	if (mode === 2) return 4;
	return 0;
}

function detectLittleEndian(view) {
	const b0 = view.getUint8(212);
	const b1 = view.getUint8(213);
	const b2 = view.getUint8(214);
	const b3 = view.getUint8(215);
	if (b0 === 0x44 && (b1 === 0x44 || b1 === 0x41) && b2 === 0x00 && b3 === 0x00) {
		return true;
	}
	if ((b0 === 0x11 && b1 === 0x11 && b2 === 0x00 && b3 === 0x00)
		|| (b0 === 0x00 && b1 === 0x00 && b2 === 0x11 && b3 === 0x11)) {
		return false;
	}
	const modeLittle = view.getInt32(12, true);
	if (isSupportedMode(modeLittle) || modeLittle === 3 || modeLittle === 4) {
		return true;
	}
	const modeBig = view.getInt32(12, false);
	if (isSupportedMode(modeBig) || modeBig === 3 || modeBig === 4) {
		return false;
	}
	return true;
}

function readVoxel(view, offset, mode) {
	if (mode === 0) return view.getInt8(offset);
	if (mode === 1) return view.getInt16(offset, true);
	if (mode === 2) return view.getFloat32(offset, true);
	if (mode === 6) return view.getUint16(offset, true);
	return float16ToFloat32(view.getUint16(offset, true));
}

function readIdentity(view, dataStart, mode, data) {
	const step = bytesForMode(mode);
	for (let i = 0; i < data.length; i++) {
		data[i] = readVoxel(view, dataStart + i * step, mode);
	}
}

function readReordered(view, dataStart, mode, data, columns, rows, mapc, mapr, maps, nx, ny) {
	const step = bytesForMode(mode);
	const axes = [mapc, mapr, maps];
	const sectionCount = data.length / (columns * rows);
	let source = 0;
	for (let section = 0; section < sectionCount; section++) {
		for (let row = 0; row < rows; row++) {
			for (let column = 0; column < columns; column++) {
				const coord = [0, 0, 0];
				coord[axes[0] - 1] = column;
				coord[axes[1] - 1] = row;
				coord[axes[2] - 1] = section;
				const dest = coord[0] + nx * (coord[1] + ny * coord[2]);
				data[dest] = readVoxel(view, dataStart + source * step, mode);
				source++;
			}
		}
	}
}

function float16ToFloat32(half) {
	const sign = (half & 0x8000) >> 15;
	const exponent = (half & 0x7c00) >> 10;
	const fraction = half & 0x03ff;
	const signed = sign ? -1 : 1;
	if (exponent === 0) {
		return signed * Math.pow(2, -14) * (fraction / 1024);
	}
	if (exponent === 31) {
		return fraction ? NaN : signed * Infinity;
	}
	return signed * Math.pow(2, exponent - 15) * (1 + fraction / 1024);
}
