import { parseMrc, defaultLevel, densityHistogram } from '../mrcParse.js';
import { extractIsosurface } from '../marchingCubes.js';
import { edgeTable as localEdge, triTable as localTri } from '../mcTables.js';
import { edgeTable, triTable } from 'three/examples/jsm/objects/MarchingCubes.js';

let failed = 0;

function assert(name, condition) {
	if (!condition) {
		failed++;
		console.error('FAIL ' + name);
	} else {
		console.log('ok   ' + name);
	}
}

function writeMrc(options) {
	const columns = options.columns;
	const rows = options.rows;
	const sections = options.sections;
	const mode = options.mode;
	const values = options.values;
	const nsymbt = options.nsymbt || 0;
	const bytesPer = mode === 2 ? 4 : mode === 0 ? 1 : 2;
	const buffer = new ArrayBuffer(1024 + nsymbt + values.length * bytesPer);
	const view = new DataView(buffer);
	view.setInt32(0, columns, true);
	view.setInt32(4, rows, true);
	view.setInt32(8, sections, true);
	view.setInt32(12, mode, true);
	view.setInt32(16, options.columnStart || 0, true);
	view.setInt32(20, options.rowStart || 0, true);
	view.setInt32(24, options.sectionStart || 0, true);
	view.setInt32(28, options.mx == null ? columns : options.mx, true);
	view.setInt32(32, options.my == null ? rows : options.my, true);
	view.setInt32(36, options.mz == null ? sections : options.mz, true);
	view.setFloat32(40, options.xlen == null ? columns : options.xlen, true);
	view.setFloat32(44, options.ylen == null ? rows : options.ylen, true);
	view.setFloat32(48, options.zlen == null ? sections : options.zlen, true);
	view.setInt32(64, options.mapc == null ? 1 : options.mapc, true);
	view.setInt32(68, options.mapr == null ? 2 : options.mapr, true);
	view.setInt32(72, options.maps == null ? 3 : options.maps, true);
	view.setInt32(92, nsymbt, true);
	view.setFloat32(196, options.xorigin || 0, true);
	view.setFloat32(200, options.yorigin || 0, true);
	view.setFloat32(204, options.zorigin || 0, true);
	view.setUint8(208, 77); // M
	view.setUint8(209, 65); // A
	view.setUint8(210, 80); // P
	view.setUint8(211, 32);
	view.setUint8(212, 0x44);
	view.setUint8(213, 0x44);
	view.setUint8(214, 0x00);
	view.setUint8(215, 0x00);
	let offset = 1024 + nsymbt;
	for (let i = 0; i < values.length; i++) {
		const value = values[i];
		if (mode === 2) {
			view.setFloat32(offset, value, true);
			offset += 4;
		} else if (mode === 1) {
			view.setInt16(offset, value, true);
			offset += 2;
		} else if (mode === 6) {
			view.setUint16(offset, value, true);
			offset += 2;
		} else if (mode === 12) {
			view.setUint16(offset, value, true);
			offset += 2;
		} else if (mode === 0) {
			view.setInt8(offset, value);
			offset += 1;
		}
	}
	return buffer;
}

function throws(name, fn, text) {
	try {
		fn();
		failed++;
		console.error('FAIL ' + name + ' (did not throw)');
	} catch (error) {
		const message = String(error && error.message || error);
		if (text && message.indexOf(text) === -1) {
			failed++;
			console.error('FAIL ' + name + ' message was: ' + message);
		} else {
			console.log('ok   ' + name);
		}
	}
}

// --- parser ---

{
	const values = [];
	for (let i = 0; i < 24; i++) values.push(i - 4);
	const volume = parseMrc(writeMrc({
		columns: 4, rows: 3, sections: 2, mode: 2, values: values,
		xlen: 8, ylen: 3, zlen: 4, mx: 4, my: 3, mz: 2,
		xorigin: 10, yorigin: 0, zorigin: 0
	}));
	assert('float32 voxel count', volume.data.length === 24);
	assert('float32 first voxel', volume.data[0] === -4);
	assert('float32 last voxel', volume.data[23] === 19);
	assert('float32 min/max', volume.min === -4 && volume.max === 19);
	assert('voxel size from cell', Math.abs(volume.voxelX - 2) < 1e-6 && Math.abs(volume.voxelZ - 2) < 1e-6);
	assert('explicit origin wins', volume.originX === 10 && volume.originY === 0);
	assert('rms is positive', volume.rms > 0);
}

{
	const volume = parseMrc(writeMrc({
		columns: 2, rows: 2, sections: 2, mode: 2,
		values: [1, 1, 1, 1, 1, 1, 1, 1],
		columnStart: 3, rowStart: 0, sectionStart: -2,
		xorigin: 0, yorigin: 0, zorigin: 0,
		xlen: 2, ylen: 2, zlen: 2
	}));
	assert('nstart used when origin is zero', volume.originX === 3 && volume.originZ === -2);
}

{
	// columns = Y, rows = Z, sections = X. Voxel (column 1, row 0, section 2) is (x=2, y=1, z=0).
	const columns = 3;
	const rows = 4;
	const sections = 3;
	const values = new Array(columns * rows * sections).fill(0);
	values[1 + columns * (0 + rows * 2)] = 5;
	const volume = parseMrc(writeMrc({
		columns: columns, rows: rows, sections: sections, mode: 2, values: values,
		mapc: 2, mapr: 3, maps: 1
	}));
	assert('reordered dimensions follow XYZ', volume.nx === 3 && volume.ny === 3 && volume.nz === 4);
	const x = 2;
	const y = 1;
	const z = 0;
	assert('axis order lands on XYZ', volume.data[x + volume.nx * (y + volume.ny * z)] === 5);
}

{
	const volume = parseMrc(writeMrc({
		columns: 2, rows: 1, sections: 1, mode: 1, values: [-300, 40]
	}));
	assert('int16 signed', volume.data[0] === -300 && volume.data[1] === 40);
}

{
	const volume = parseMrc(writeMrc({
		columns: 2, rows: 1, sections: 1, mode: 6, values: [0, 65535]
	}));
	assert('uint16', volume.data[0] === 0 && volume.data[1] === 65535);
}

{
	const volume = parseMrc(writeMrc({
		columns: 2, rows: 1, sections: 1, mode: 0, values: [-5, 7]
	}));
	assert('int8', volume.data[0] === -5 && volume.data[1] === 7);
}

{
	// float16 1.0 is 0x3c00, float16 -2 is 0xc000
	const volume = parseMrc(writeMrc({
		columns: 2, rows: 1, sections: 1, mode: 12, values: [0x3c00, 0xc000]
	}));
	assert('float16', volume.data[0] === 1 && volume.data[1] === -2);
}

{
	const values = [1, 2, 3, 4];
	const volume = parseMrc(writeMrc({
		columns: 2, rows: 2, sections: 1, mode: 2, values: values, nsymbt: 20
	}));
	assert('extended header skipped', volume.data[0] === 1 && volume.data[3] === 4);
}

{
	const volume = parseMrc(writeMrc({
		columns: 1, rows: 1, sections: 1, mode: 2, values: [0], mapc: 0, mapr: 0, maps: 0
	}));
	assert('missing axis order defaults to XYZ', volume.nx === 1 && volume.data[0] === 0);
}

throws('big-endian rejected', function () {
	const buffer = writeMrc({ columns: 1, rows: 1, sections: 1, mode: 2, values: [1] });
	const view = new DataView(buffer);
	view.setUint8(212, 0x11);
	view.setUint8(213, 0x11);
	parseMrc(buffer);
}, 'Big-endian');

throws('complex mode rejected', function () {
	parseMrc(writeMrc({ columns: 1, rows: 1, sections: 1, mode: 4, values: [1, 2] }));
}, 'Complex');

throws('truncated file rejected', function () {
	const buffer = writeMrc({ columns: 4, rows: 4, sections: 4, mode: 2, values: [1] });
	parseMrc(buffer.slice(0, 1100));
}, 'truncated');

{
	const flat = parseMrc(writeMrc({
		columns: 4, rows: 1, sections: 1, mode: 2, values: [1, 1, 1, 1]
	}));
	assert('default level of a constant map is that constant', defaultLevel(flat) === 1);
	const spread = parseMrc(writeMrc({
		columns: 5, rows: 1, sections: 1, mode: 2, values: [0, 0, 0, 0, 10]
	}));
	const level = defaultLevel(spread);
	assert('default level is mean + 3 rms, clamped', level > spread.mean && level <= spread.max);
}

function sameTable(a, b) {
	if (a.length !== b.length) return false;
	for (let i = 0; i < a.length; i++) {
		if (a[i] !== b[i]) return false;
	}
	return true;
}
assert('tables match three.js', sameTable(localEdge, edgeTable) && sameTable(localTri, triTable) && edgeTable[1] === 0x109);

{
	const counts = densityHistogram(new Float32Array([0, 0, 0, 1, 0.5]), 0, 1, 2);
	assert('histogram bins', counts.length === 2 && counts[0] === 3 && counts[1] === 2);
	const flat = densityHistogram(new Float32Array([4, 4, 4]), 4, 4, 8);
	assert('histogram of a constant map', flat[0] === 3);
}

// --- marching cubes: analytic sphere ---

function sphereVolume(n, radius, center, voxelZ) {
	const data = new Float32Array(n * n * n);
	for (let z = 0; z < n; z++) {
		for (let y = 0; y < n; y++) {
			for (let x = 0; x < n; x++) {
				const dx = x - center;
				const dy = y - center;
				const dz = z - center;
				data[x + n * (y + n * z)] = radius - Math.sqrt(dx * dx + dy * dy + dz * dz);
			}
		}
	}
	return {
		data: data,
		nx: n, ny: n, nz: n,
		voxelX: 1, voxelY: 1, voxelZ: voxelZ || 1,
		originX: 0, originY: 0, originZ: 0
	};
}

function boundaryEdges(indices) {
	const counts = new Map();
	function bump(a, b) {
		const key = a < b ? a + ',' + b : b + ',' + a;
		counts.set(key, (counts.get(key) || 0) + 1);
	}
	for (let i = 0; i < indices.length; i += 3) {
		bump(indices[i], indices[i + 1]);
		bump(indices[i + 1], indices[i + 2]);
		bump(indices[i + 2], indices[i]);
	}
	let bad = 0;
	for (const count of counts.values()) {
		if (count !== 2) bad++;
	}
	return bad;
}

function meshStats(mesh, center, voxelZ) {
	const indexCount = mesh.indices.length;
	let area = 0;
	let radiusSum = 0;
	let outward = 0;
	let winding = 0;
	let windingSamples = 0;
	let degenerate = 0;
	let nan = 0;
	const vz = voxelZ || 1;
	for (let v = 0; v < mesh.positions.length; v++) {
		if (mesh.positions[v] !== mesh.positions[v]) nan++;
	}
	for (let i = 0; i < indexCount; i += 3) {
		const i0 = mesh.indices[i];
		const i1 = mesh.indices[i + 1];
		const i2 = mesh.indices[i + 2];
		const ax = mesh.positions[i0 * 3] - center;
		const ay = mesh.positions[i0 * 3 + 1] - center;
		const az = (mesh.positions[i0 * 3 + 2] - center * vz) / vz;
		radiusSum += Math.sqrt(ax * ax + ay * ay + az * az);
		const b0x = mesh.positions[i1 * 3] - mesh.positions[i0 * 3];
		const b0y = mesh.positions[i1 * 3 + 1] - mesh.positions[i0 * 3 + 1];
		const b0z = mesh.positions[i1 * 3 + 2] - mesh.positions[i0 * 3 + 2];
		const b1x = mesh.positions[i2 * 3] - mesh.positions[i0 * 3];
		const b1y = mesh.positions[i2 * 3 + 1] - mesh.positions[i0 * 3 + 1];
		const b1z = mesh.positions[i2 * 3 + 2] - mesh.positions[i0 * 3 + 2];
		const cx = b0y * b1z - b0z * b1y;
		const cy = b0z * b1x - b0x * b1z;
		const cz = b0x * b1y - b0y * b1x;
		const face = Math.sqrt(cx * cx + cy * cy + cz * cz);
		if (face < 1e-8) degenerate++;
		area += 0.5 * face;
		const nx = mesh.normals[i0 * 3] + mesh.normals[i1 * 3] + mesh.normals[i2 * 3];
		const ny = mesh.normals[i0 * 3 + 1] + mesh.normals[i1 * 3 + 1] + mesh.normals[i2 * 3 + 1];
		const nz = mesh.normals[i0 * 3 + 2] + mesh.normals[i1 * 3 + 2] + mesh.normals[i2 * 3 + 2];
		if (windingSamples < 400) {
			winding += cx * nx + cy * ny + cz * nz;
			windingSamples++;
		}
		outward += mesh.normals[i0 * 3] * ax + mesh.normals[i0 * 3 + 1] * ay + mesh.normals[i0 * 3 + 2] * (az * vz);
	}
	return {
		triangles: indexCount / 3,
		area: area,
		meanRadius: radiusSum / (indexCount / 3),
		outward: outward,
		winding: winding,
		degenerate: degenerate,
		nan: nan,
		boundary: boundaryEdges(mesh.indices)
	};
}

{
	const n = 32;
	const radius = 8;
	const center = 16;
	const volume = sphereVolume(n, radius, center, 1);
	const mesh = extractIsosurface(volume, 0, 1);
	const stats = meshStats(mesh, center, 1);
	const expectedArea = 4 * Math.PI * radius * radius;
	console.log('sphere', JSON.stringify({
		triangles: stats.triangles,
		area: stats.area,
		expectedArea: expectedArea,
		meanRadius: stats.meanRadius,
		outward: stats.outward,
		winding: stats.winding,
		boundary: stats.boundary,
		degenerate: stats.degenerate
	}));
	assert('sphere has triangles', stats.triangles > 100);
	assert('sphere area within 8%', Math.abs(stats.area - expectedArea) / expectedArea < 0.08);
	assert('sphere radius within 0.35 voxels', Math.abs(stats.meanRadius - radius) < 0.35);
	assert('sphere is closed', stats.boundary === 0);
	assert('sphere has no degenerate triangles', stats.degenerate === 0);
	assert('sphere has no NaN vertices', stats.nan === 0);
	assert('normals point outward', stats.outward > 0);
	assert('winding matches normals', stats.winding > 0);
}

{
	const n = 32;
	const volume = sphereVolume(n, 8, 16, 1);
	const preview = extractIsosurface(volume, 0, 2);
	const stats = meshStats(preview, 16, 1);
	assert('stride-2 preview is a closed sphere', stats.boundary === 0 && Math.abs(stats.meanRadius - 8) < 0.75);
}

{
	const n = 32;
	const volume = sphereVolume(n, 8, 16, 2);
	const mesh = extractIsosurface(volume, 0, 1);
	let maxEllipsoid = 0;
	for (let i = 0; i < mesh.indices.length; i += 3) {
		const v = mesh.indices[i];
		const x = mesh.positions[v * 3] - 16;
		const y = mesh.positions[v * 3 + 1] - 16;
		const z = (mesh.positions[v * 3 + 2] - 32) / 2;
		maxEllipsoid = Math.max(maxEllipsoid, Math.abs(Math.sqrt(x * x + y * y + z * z) - 8));
	}
	assert('anisotropic voxels stretch Z', maxEllipsoid < 0.6);
}

{
	// A solid block of high density must close through the padded border.
	const n = 6;
	const data = new Float32Array(n * n * n);
	data.fill(-1);
	for (let z = 2; z <= 3; z++) {
		for (let y = 2; y <= 3; y++) {
			for (let x = 2; x <= 3; x++) data[x + n * (y + n * z)] = 2;
		}
	}
	const mesh = extractIsosurface({
		data: data, nx: n, ny: n, nz: n,
		voxelX: 1, voxelY: 1, voxelZ: 1,
		originX: 0, originY: 0, originZ: 0
	}, 0, 1);
	assert('block touching interior is closed', mesh.indices.length > 0 && boundaryEdges(mesh.indices) === 0);
}

if (failed) {
	console.error(failed + ' test(s) failed');
	process.exit(1);
}
console.log('all tests passed');
