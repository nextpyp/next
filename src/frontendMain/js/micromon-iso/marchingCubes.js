/**
 * Indexed marching-cubes extraction.
 *
 * Lookup tables are the Paul Bourke / Cory Gene Bloyd tables that three.js
 * exports from examples/jsm/objects/MarchingCubes.js. They live in mcTables.js
 * so this file can run in a worker without loading three.js, and they are
 * published on globalThis so a blob worker can run the same function.
 */
import { edgeTable, triTable } from './mcTables.js';

globalThis.__isoMcTables = {
	edgeTable: edgeTable,
	triTable: triTable
};

/**
 * @param {{
 *   data: Float32Array,
 *   nx: number, ny: number, nz: number,
 *   voxelX: number, voxelY: number, voxelZ: number,
 *   originX: number, originY: number, originZ: number
 * }} volume
 * @param {number} level density value, in the same units as the map
 * @param {number} [stride] sample every N voxels (1 = full resolution)
 * @returns {{positions: Float32Array, normals: Float32Array, indices: Uint32Array}}
 */
export function extractIsosurface(volume, level, stride) {
	const tables = globalThis.__isoMcTables;
	const edgeTable = tables.edgeTable;
	const triTable = tables.triTable;
	// Bourke marks the low side as inside, but the triangle order from these
	// tables already agrees with normals that point out of the high-density
	// region (verified on an analytic sphere). Literal so the blob worker
	// source stays self-contained.
	const swapWinding = false;
	const cornerX = [0, 1, 1, 0, 0, 1, 1, 0];
	const cornerY = [0, 0, 1, 1, 0, 0, 1, 1];
	const cornerZ = [0, 0, 0, 0, 1, 1, 1, 1];
	const edgeA = [0, 1, 2, 3, 4, 5, 6, 7, 0, 1, 2, 3];
	const edgeB = [1, 2, 3, 0, 5, 6, 7, 4, 4, 5, 6, 7];

	const empty = {
		positions: new Float32Array(0),
		normals: new Float32Array(0),
		indices: new Uint32Array(0)
	};
	if (!volume || !volume.data || !(level > -Infinity) || !(level < Infinity)) {
		return empty;
	}

	stride = stride | 0;
	if (stride < 1) stride = 1;

	const data = volume.data;
	const nx = volume.nx | 0;
	const ny = volume.ny | 0;
	const nz = volume.nz | 0;
	const voxelX = volume.voxelX || 1;
	const voxelY = volume.voxelY || 1;
	const voxelZ = volume.voxelZ || 1;
	const originX = volume.originX || 0;
	const originY = volume.originY || 0;
	const originZ = volume.originZ || 0;
	const stepX = stride * voxelX;
	const stepY = stride * voxelY;
	const stepZ = stride * voxelZ;

	const sx = ((nx - 1) / stride | 0) + 1;
	const sy = ((ny - 1) / stride | 0) + 1;
	const sz = ((nz - 1) / stride | 0) + 1;
	if (sx < 1 || sy < 1 || sz < 1) return empty;

	const pad = level - 1;
	// A sample that lands exactly on the contour puts the vertex on a grid
	// corner, and every edge into that corner collapses to one point. Nudge
	// those samples just onto the high side so the surface stays non-degenerate.
	const levelBump = (Math.abs(level) + 1) * 1e-5;
	const BRICK = 8;
	// Brick min/max depends only on the sampled grid, not the contour, so it
	// is cached on the volume and reused while the slider moves.
	if (!volume._isoBricks) volume._isoBricks = {};
	let bricks = volume._isoBricks[stride];
	if (!bricks) {
		const bricksX0 = Math.ceil(sx / BRICK);
		const bricksY0 = Math.ceil(sy / BRICK);
		const bricksZ0 = Math.ceil(sz / BRICK);
		const brickMin0 = new Float32Array(bricksX0 * bricksY0 * bricksZ0);
		const brickMax0 = new Float32Array(bricksX0 * bricksY0 * bricksZ0);
		brickMin0.fill(Infinity);
		brickMax0.fill(-Infinity);
		for (let z = 0; z < sz; z++) {
			const bz = (z / BRICK) | 0;
			const gz = z * stride;
			for (let y = 0; y < sy; y++) {
				const by = (y / BRICK) | 0;
				const gy = y * stride;
				const row = nx * (gy + ny * gz);
				const brickRow = bricksX0 * (by + bricksY0 * bz);
				for (let x = 0; x < sx; x++) {
					const value = data[x * stride + row];
					if (value !== value) continue;
					const bi = (x / BRICK | 0) + brickRow;
					if (value < brickMin0[bi]) brickMin0[bi] = value;
					if (value > brickMax0[bi]) brickMax0[bi] = value;
				}
			}
		}
		bricks = volume._isoBricks[stride] = {
			brickMin: brickMin0,
			brickMax: brickMax0,
			bricksX: bricksX0,
			bricksY: bricksY0,
			bricksZ: bricksZ0
		};
	}
	const brickMin = bricks.brickMin;
	const brickMax = bricks.brickMax;
	const bricksX = bricks.bricksX;
	const bricksY = bricks.bricksY;
	const bricksZ = bricks.bricksZ;

	const active = new Uint8Array(brickMin.length);
	for (let bz = 0; bz < bricksZ; bz++) {
		for (let by = 0; by < bricksY; by++) {
			for (let bx = 0; bx < bricksX; bx++) {
				let below = false;
				let above = false;
				for (let dz = -1; dz <= 1 && !(below && above); dz++) {
					for (let dy = -1; dy <= 1 && !(below && above); dy++) {
						for (let dx = -1; dx <= 1 && !(below && above); dx++) {
							const x = bx + dx;
							const y = by + dy;
							const z = bz + dz;
							if (x < 0 || y < 0 || z < 0 || x >= bricksX || y >= bricksY || z >= bricksZ) {
								below = true;
								continue;
							}
							const bi = x + bricksX * (y + bricksY * z);
							const lo = brickMin[bi];
							const hi = brickMax[bi];
							if (lo === Infinity || hi < level) below = true;
							else if (lo >= level) above = true;
							else { below = true; above = true; }
						}
					}
				}
				active[bx + bricksX * (by + bricksY * bz)] = (below && above) ? 1 : 0;
			}
		}
	}

	let positions = new Float32Array(4096);
	let normals = new Float32Array(4096);
	let indices = new Uint32Array(4096);
	let vertexCount = 0;
	let indexCount = 0;
	const edgeVerts = new Map();
	const welded = new Map();
	// Merge vertices that landed on the same grid point (within a tiny
	// fraction of a voxel) so collapsed edges do not leave zero-area cracks.
	const weld = Math.min(stepX, stepY, stepZ) * 1e-3;
	const xSpan = sx + 2;
	const ySpan = sy + 2;

	function grow(array, needed, ArrayType) {
		if (array.length >= needed) return array;
		let size = array.length;
		while (size < needed) size *= 2;
		const next = new ArrayType(size);
		next.set(array);
		return next;
	}

	function lookup(x, y, z) {
		if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) return null;
		let value = data[x * stride + nx * (y * stride + ny * (z * stride))];
		if (value !== value) return null;
		if (value === level) value += levelBump;
		return value;
	}

	function sample(x, y, z) {
		const value = lookup(x, y, z);
		return value === null ? pad : value;
	}

	const gradScratch = new Float64Array(6);
	function diffAt(x, y, z, axis, scale) {
		const xm = axis === 0 ? x - 1 : x;
		const ym = axis === 1 ? y - 1 : y;
		const zm = axis === 2 ? z - 1 : z;
		const xp = axis === 0 ? x + 1 : x;
		const yp = axis === 1 ? y + 1 : y;
		const zp = axis === 2 ? z + 1 : z;
		const left = lookup(xm, ym, zm);
		const right = lookup(xp, yp, zp);
		const here = lookup(x, y, z);
		if (left !== null && right !== null) return 0.5 * (right - left) / scale;
		if (here !== null && right !== null) return (right - here) / scale;
		if (here !== null && left !== null) return (here - left) / scale;
		return 0;
	}
	function writeGradient(x, y, z, offset) {
		// Negate so the normal leaves the high-density side.
		gradScratch[offset] = -diffAt(x, y, z, 0, stepX);
		gradScratch[offset + 1] = -diffAt(x, y, z, 1, stepY);
		gradScratch[offset + 2] = -diffAt(x, y, z, 2, stepZ);
	}

	function edgeKey(ax, ay, az, bx, by, bz) {
		let axis;
		let x;
		let y;
		let z;
		if (ax !== bx) {
			axis = 0;
			x = ax < bx ? ax : bx;
			y = ay;
			z = az;
		} else if (ay !== by) {
			axis = 1;
			x = ax;
			y = ay < by ? ay : by;
			z = az;
		} else {
			axis = 2;
			x = ax;
			y = ay;
			z = az < bz ? az : bz;
		}
		return axis + 3 * (x + xSpan * (y + ySpan * z));
	}

	function addVertex(px, py, pz, nxv, nyv, nzv) {
		const weldKey = Math.round(px / weld) + "," + Math.round(py / weld) + "," + Math.round(pz / weld);
		const weldedId = welded.get(weldKey);
		if (weldedId !== undefined) return weldedId;
		const length = Math.hypot(nxv, nyv, nzv);
		if (length > 1e-12) {
			nxv /= length;
			nyv /= length;
			nzv /= length;
		} else {
			nxv = 0;
			nyv = 0;
			nzv = 1;
		}
		const needed = (vertexCount + 1) * 3;
		positions = grow(positions, needed, Float32Array);
		normals = grow(normals, needed, Float32Array);
		const offset = vertexCount * 3;
		positions[offset] = px;
		positions[offset + 1] = py;
		positions[offset + 2] = pz;
		normals[offset] = nxv;
		normals[offset + 1] = nyv;
		normals[offset + 2] = nzv;
		welded.set(weldKey, vertexCount);
		return vertexCount++;
	}

	const cornerValues = new Float64Array(8);
	const edgeIds = new Int32Array(12);

	function processCell(i, j, k) {
		let cubeIndex = 0;
		for (let corner = 0; corner < 8; corner++) {
			const x = i + cornerX[corner] - 1;
			const y = j + cornerY[corner] - 1;
			const z = k + cornerZ[corner] - 1;
			const value = sample(x, y, z);
			cornerValues[corner] = value;
			if (value < level) cubeIndex |= 1 << corner;
		}
		const edges = edgeTable[cubeIndex];
		if (edges === 0) return;

		for (let edge = 0; edge < 12; edge++) {
			if ((edges & (1 << edge)) === 0) continue;
			const a = edgeA[edge];
			const b = edgeB[edge];
			const ax = i + cornerX[a];
			const ay = j + cornerY[a];
			const az = k + cornerZ[a];
			const bx = i + cornerX[b];
			const by = j + cornerY[b];
			const bz = k + cornerZ[b];
			const key = edgeKey(ax, ay, az, bx, by, bz);
			let id = edgeVerts.get(key);
			if (id === undefined) {
				const va = cornerValues[a];
				const vb = cornerValues[b];
				const denom = vb - va;
				let t = denom === 0 ? 0.5 : (level - va) / denom;
				if (t < 0) t = 0;
				else if (t > 1) t = 1;
				const sax = ax - 1;
				const say = ay - 1;
				const saz = az - 1;
				const sbx = bx - 1;
				const sby = by - 1;
				const sbz = bz - 1;
				writeGradient(sax, say, saz, 0);
				writeGradient(sbx, sby, sbz, 3);
				id = addVertex(
					originX + (sax + (sbx - sax) * t) * stepX,
					originY + (say + (sby - say) * t) * stepY,
					originZ + (saz + (sbz - saz) * t) * stepZ,
					gradScratch[0] + (gradScratch[3] - gradScratch[0]) * t,
					gradScratch[1] + (gradScratch[4] - gradScratch[1]) * t,
					gradScratch[2] + (gradScratch[5] - gradScratch[2]) * t
				);
				edgeVerts.set(key, id);
			}
			edgeIds[edge] = id;
		}

		const row = cubeIndex << 4;
		for (let t = 0; triTable[row + t] !== -1; t += 3) {
			const i0 = edgeIds[triTable[row + t]];
			const i1 = edgeIds[triTable[row + t + 1]];
			const i2 = edgeIds[triTable[row + t + 2]];
			if (i0 === i1 || i1 === i2 || i2 === i0) continue;
			const a0 = i0 * 3;
			const a1 = i1 * 3;
			const a2 = i2 * 3;
			const ux = positions[a1] - positions[a0];
			const uy = positions[a1 + 1] - positions[a0 + 1];
			const uz = positions[a1 + 2] - positions[a0 + 2];
			const vx = positions[a2] - positions[a0];
			const vy = positions[a2 + 1] - positions[a0 + 1];
			const vz = positions[a2 + 2] - positions[a0 + 2];
			const cross = (uy * vz - uz * vy) * (uy * vz - uz * vy)
				+ (uz * vx - ux * vz) * (uz * vx - ux * vz)
				+ (ux * vy - uy * vx) * (ux * vy - uy * vx);
			// Drop triangles collapsed onto a grid point. The threshold is
			// far below a real voxel-sized face, so this only removes degenerates.
			if (cross < 1e-16) continue;
			indices = grow(indices, indexCount + 3, Uint32Array);
			if (swapWinding) {
				indices[indexCount++] = i0;
				indices[indexCount++] = i2;
				indices[indexCount++] = i1;
			} else {
				indices[indexCount++] = i0;
				indices[indexCount++] = i1;
				indices[indexCount++] = i2;
			}
		}
	}

	for (let bz = 0; bz < bricksZ; bz++) {
		for (let by = 0; by < bricksY; by++) {
			for (let bx = 0; bx < bricksX; bx++) {
				if (!active[bx + bricksX * (by + bricksY * bz)]) continue;
				const i0 = bx === 0 ? 0 : bx * BRICK + 1;
				const j0 = by === 0 ? 0 : by * BRICK + 1;
				const k0 = bz === 0 ? 0 : bz * BRICK + 1;
				const i1 = Math.min(sx, (bx + 1) * BRICK);
				const j1 = Math.min(sy, (by + 1) * BRICK);
				const k1 = Math.min(sz, (bz + 1) * BRICK);
				for (let k = k0; k <= k1; k++) {
					for (let j = j0; j <= j1; j++) {
						for (let i = i0; i <= i1; i++) {
							processCell(i, j, k);
						}
					}
				}
			}
		}
	}

	if (vertexCount === 0) return empty;
	return {
		positions: positions.slice(0, vertexCount * 3),
		normals: normals.slice(0, vertexCount * 3),
		indices: indices.slice(0, indexCount)
	};
}
