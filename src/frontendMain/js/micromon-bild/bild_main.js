import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls'

import { parseBild } from './bild_parse'


const Y_AXIS = new THREE.Vector3(0, 1, 0);

/** Positive reference triad: X red, Y green, Z blue. Shafts are thin so they read as a frame. */
const AXIS_DEFS = [
	{ x: 1, y: 0, z: 0, color: 0xc62828, label: 'X' },
	{ x: 0, y: 1, z: 0, color: 0x2e7d32, label: 'Y' },
	{ x: 0, y: 0, z: 1, color: 0x1565c0, label: 'Z' }
];
/** Label sprite size as a fraction of the axis length. */
const AXIS_LABEL_SCALE = 0.16;

/**
 * Interactive view of an orientation-distribution BILD file.
 * Cylinders are one instanced mesh; orbit, zoom, and pan use Z-up.
 * A positive X/Y/Z triad sits at the particle center the cylinders share.
 */
export class Viewer {

	/** @type {HTMLElement | null} */
	#host = null;
	/** @type {THREE.WebGLRenderer | null} */
	#renderer = null;
	/** @type {THREE.Scene | null} */
	#scene = null;
	/** @type {THREE.PerspectiveCamera | null} */
	#camera = null;
	/** @type {OrbitControls | null} */
	#controls = null;
	/** @type {THREE.InstancedMesh | null} */
	#mesh = null;
	/** @type {THREE.Group | null} */
	#axes = null;
	/** Kept across reloads so hiding the triad survives a new file. */
	#axesVisible = true;
	/**
	 * Share of particles in the shortest and longest rods.
	 * Rod length is proportional to orientation probability, and those probabilities sum to 1.
	 * @type {{ min: number, max: number } | null}
	 */
	#occupancy = null;
	/** Sphere the default camera is fitted to, so Reset can restore that view. */
	/** @type {{ center: THREE.Vector3, radius: number } | null} */
	#home = null;
	/** @type {THREE.Object3D} */
	#dummy = new THREE.Object3D();
	/** @type {THREE.Vector3} */
	#dir = new THREE.Vector3();
	/** @type {THREE.Quaternion} */
	#quat = new THREE.Quaternion();
	/** @type {THREE.Color} */
	#color = new THREE.Color();
	/** @type {() => void} */
	#onChange = () => {};

	/**
	 * @param {HTMLElement} element
	 */
	init(element) {
		if (this.#renderer) return;

		const renderer = new THREE.WebGLRenderer({ antialias: true });
		renderer.setClearColor(0xffffff, 1);
		renderer.outputEncoding = THREE.sRGBEncoding;
		renderer.setPixelRatio(pixelRatio());
		renderer.domElement.className = 'reconstruction-bild-canvas';

		const scene = new THREE.Scene();
		const camera = new THREE.PerspectiveCamera(45, 1, 0.1, 10000);
		camera.up.set(0, 0, 1);

		const controls = new OrbitControls(camera, renderer.domElement);
		controls.enableDamping = false;
		controls.screenSpacePanning = true;
		this.#onChange = () => {
			if (this.#renderer && this.#scene && this.#camera) {
				this.#renderer.render(this.#scene, this.#camera);
			}
		};
		controls.addEventListener('change', this.#onChange);

		element.appendChild(renderer.domElement);

		this.#host = element;
		this.#renderer = renderer;
		this.#scene = scene;
		this.#camera = camera;
		this.#controls = controls;
	}

	/**
	 * Replace the current cylinders. Returns how many were drawn.
	 * @param {string} text
	 * @returns {number}
	 */
	load(text) {
		if (!this.#scene || !this.#camera || !this.#controls) return 0;

		this.#clearMesh();
		const cylinders = parseBild(text);
		if (cylinders.length === 0) {
			this.#occupancy = null;
			this.#render();
			return 0;
		}

		const geometry = new THREE.CylinderGeometry(1, 1, 1, 10, 1);
		const material = new THREE.MeshBasicMaterial({ color: 0xffffff });
		const mesh = new THREE.InstancedMesh(geometry, material, cylinders.length);
		mesh.frustumCulled = false;

		const box = new THREE.Box3();
		let maxRadius = 0;
		const point = new THREE.Vector3();

		for (let i = 0; i < cylinders.length; i++) {
			const cyl = cylinders[i];
			this.#dir.set(cyl.x2 - cyl.x1, cyl.y2 - cyl.y1, cyl.z2 - cyl.z1);
			const length = this.#dir.length();
			this.#dir.multiplyScalar(1 / length);
			this.#quat.setFromUnitVectors(Y_AXIS, this.#dir);

			this.#dummy.position.set(
				(cyl.x1 + cyl.x2) / 2,
				(cyl.y1 + cyl.y2) / 2,
				(cyl.z1 + cyl.z2) / 2
			);
			this.#dummy.quaternion.copy(this.#quat);
			this.#dummy.scale.set(cyl.radius, length, cyl.radius);
			this.#dummy.updateMatrix();
			mesh.setMatrixAt(i, this.#dummy.matrix);
			mesh.setColorAt(i, this.#color.setRGB(cyl.r, cyl.g, cyl.b));

			box.expandByPoint(point.set(cyl.x1, cyl.y1, cyl.z1));
			box.expandByPoint(point.set(cyl.x2, cyl.y2, cyl.z2));
			if (cyl.radius > maxRadius) maxRadius = cyl.radius;
		}

		mesh.instanceMatrix.needsUpdate = true;
		if (mesh.instanceColor) mesh.instanceColor.needsUpdate = true;
		box.expandByScalar(maxRadius);

		const frame = orientationFrame(cylinders);
		const axisLength = frame.radius * 1.08;
		const axisOrigin = new THREE.Vector3(frame.origin[0], frame.origin[1], frame.origin[2]);
		this.#setReferenceAxes(axisLength, axisOrigin);
		includeAxesInBox(box, axisOrigin, axisLength, point);

		this.#scene.add(mesh);
		this.#mesh = mesh;
		this.#occupancy = occupancyRange(cylinders);
		const sphere = box.getBoundingSphere(new THREE.Sphere());
		this.#home = {
			center: sphere.center.clone(),
			radius: Math.max(sphere.radius, 1e-3)
		};
		this.reset();
		return cylinders.length;
	}

	/** Restore the default camera: whole distribution, Z up. */
	reset() {
		this.#applyHome();
	}

	/**
	 * Show or hide the reference triad without moving the camera.
	 * @param {boolean} visible
	 */
	setAxesVisible(visible) {
		this.#axesVisible = !!visible;
		if (this.#axes) this.#axes.visible = this.#axesVisible;
		this.#render();
	}

	/** @returns {{ min: number, max: number } | null} */
	occupancyRange() {
		return this.#occupancy;
	}

	/**
	 * @param {number} width
	 * @param {number} height
	 */
	resize(width, height) {
		if (!this.#renderer || !this.#camera) return;
		if (!(width > 0) || !(height > 0)) return;

		this.#camera.aspect = width / height;
		this.#camera.updateProjectionMatrix();
		this.#renderer.setPixelRatio(pixelRatio());
		this.#renderer.setSize(width, height, false);
		this.#render();
	}

	dispose() {
		this.#clearMesh();

		if (this.#controls) {
			this.#controls.removeEventListener('change', this.#onChange);
			this.#controls.dispose();
			this.#controls = null;
		}

		if (this.#renderer) {
			const canvas = this.#renderer.domElement;
			this.#renderer.dispose();
			this.#renderer.forceContextLoss();
			if (canvas.parentNode) canvas.parentNode.removeChild(canvas);
			this.#renderer = null;
		}

		this.#scene = null;
		this.#camera = null;
		this.#host = null;
		this.#home = null;
	}

	#clearMesh() {
		this.#occupancy = null;
		this.#clearAxes();
		if (!this.#mesh || !this.#scene) {
			this.#mesh = null;
			return;
		}
		this.#scene.remove(this.#mesh);
		this.#mesh.geometry.dispose();
		this.#mesh.material.dispose();
		this.#mesh = null;
		this.#home = null;
	}

	/**
	 * @param {number} length
	 * @param {THREE.Vector3} origin
	 */
	#setReferenceAxes(length, origin) {
		this.#clearAxes();
		if (!this.#scene) return;
		const axes = buildReferenceAxes(length, origin);
		axes.visible = this.#axesVisible;
		this.#scene.add(axes);
		this.#axes = axes;
	}

	#clearAxes() {
		if (!this.#axes) return;
		if (this.#scene) this.#scene.remove(this.#axes);
		disposeObject(this.#axes);
		this.#axes = null;
	}

	/**
	 * Fit the camera to the saved sphere. Z is up, matching ChimeraX.
	 */
	#applyHome() {
		const camera = this.#camera;
		const controls = this.#controls;
		const home = this.#home;
		if (!camera || !controls || !home) return;

		const center = home.center;
		const radius = home.radius;
		const aspect = camera.aspect > 0 ? camera.aspect : 1;
		const vFov = camera.fov * Math.PI / 180;
		const hFov = 2 * Math.atan(Math.tan(vFov / 2) * aspect);
		const dist = Math.max(radius / Math.sin(vFov / 2), radius / Math.sin(hFov / 2)) * 1.2;

		camera.near = Math.max(radius / 1000, 0.01);
		camera.far = dist + radius * 10;
		camera.up.set(0, 0, 1);
		camera.position.set(center.x + dist * 0.15, center.y - dist, center.z + dist * 0.35);
		camera.lookAt(center);
		camera.updateProjectionMatrix();

		controls.target.copy(center);
		controls.update();
		this.#render();
	}

	#render() {
		if (!this.#renderer || !this.#scene || !this.#camera) return;
		this.#renderer.render(this.#scene, this.#camera);
	}
}

function pixelRatio() {
	return Math.min(window.devicePixelRatio || 1, 2);
}

/**
 * Share of particles in the shortest and longest rods.
 * Rod length is proportional to that share when the segment is only the
 * stick past the sphere. When every segment is about the same length, the
 * sphere radius dominates and the count is the small extra past the shortest rod.
 * @param {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number }[]} cylinders
 * @returns {{ min: number, max: number } | null}
 */
function occupancyRange(cylinders) {
	const lengths = [];
	for (let i = 0; i < cylinders.length; i++) {
		const cyl = cylinders[i];
		const len = Math.hypot(cyl.x2 - cyl.x1, cyl.y2 - cyl.y1, cyl.z2 - cyl.z1);
		if (len > 0) lengths.push(len);
	}
	if (lengths.length === 0) return null;

	let min = lengths[0];
	let max = lengths[0];
	let sum = 0;
	for (let i = 0; i < lengths.length; i++) {
		const len = lengths[i];
		sum += len;
		if (len < min) min = len;
		if (len > max) max = len;
	}
	if (!(sum > 0)) return null;

	// Similar lengths mean a shared radius is inside the segment. The particle
	// count is the part that sticks out past the shortest rod.
	if (min > 0 && max / min < 1.5) {
		let extraSum = 0;
		let extraMax = 0;
		for (let i = 0; i < lengths.length; i++) {
			const extra = lengths[i] - min;
			if (!(extra > 0)) continue;
			extraSum += extra;
			if (extra > extraMax) extraMax = extra;
		}
		if (extraSum > 0) {
			return { min: 0, max: extraMax / extraSum };
		}
		const even = 1 / lengths.length;
		return { min: even, max: even };
	}

	return { min: min / sum, max: max / sum };
}

/**
 * Orientation rods are rays through the particle center. RELION writes that
 * center at half the reconstruction box, not at the coordinate origin.
 * @param {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number, radius: number }[]} cylinders
 * @returns {{ origin: number[], radius: number }}
 */
function orientationFrame(cylinders) {
	const centroid = midpointCentroid(cylinders);
	let origin = fitCylinderCenter(cylinders);
	if (!origin) {
		origin = centroid;
	} else {
		const radial = maxRadialExtent(cylinders, origin);
		const drift = Math.hypot(
			origin[0] - centroid[0],
			origin[1] - centroid[1],
			origin[2] - centroid[2]
		);
		const miss = medianLineDistance(cylinders, origin);
		if (!(radial > 0) || miss > radial * 0.25 || drift > radial * 4) {
			origin = centroid;
		}
	}
	return {
		origin: origin,
		radius: Math.max(maxRadialExtent(cylinders, origin), 1e-3)
	};
}

/**
 * Least-squares point closest to every cylinder axis.
 * @param {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number }[]} cylinders
 * @returns {number[] | null}
 */
function fitCylinderCenter(cylinders) {
	const A = [0, 0, 0, 0, 0, 0, 0, 0, 0];
	const b = [0, 0, 0];
	for (let n = 0; n < cylinders.length; n++) {
		const cyl = cylinders[n];
		let dx = cyl.x2 - cyl.x1;
		let dy = cyl.y2 - cyl.y1;
		let dz = cyl.z2 - cyl.z1;
		const len = Math.hypot(dx, dy, dz);
		if (!(len > 0)) continue;
		dx /= len;
		dy /= len;
		dz /= len;
		const u = [dx, dy, dz];
		const p = [cyl.x1, cyl.y1, cyl.z1];
		for (let row = 0; row < 3; row++) {
			for (let col = 0; col < 3; col++) {
				const proj = (row === col ? 1 : 0) - u[row] * u[col];
				A[row * 3 + col] += proj;
				b[row] += proj * p[col];
			}
		}
	}
	return solve3(A, b);
}

/**
 * @param {number[]} A row-major 3x3
 * @param {number[]} b
 * @returns {number[] | null}
 */
function solve3(A, b) {
	let scale = 0;
	for (let i = 0; i < 9; i++) scale = Math.max(scale, Math.abs(A[i]));
	if (!(scale > 0)) return null;

	const m = [
		[A[0], A[1], A[2], b[0]],
		[A[3], A[4], A[5], b[1]],
		[A[6], A[7], A[8], b[2]]
	];
	for (let col = 0; col < 3; col++) {
		let pivot = col;
		let best = Math.abs(m[col][col]);
		for (let row = col + 1; row < 3; row++) {
			const value = Math.abs(m[row][col]);
			if (value > best) {
				best = value;
				pivot = row;
			}
		}
		if (!(best > scale * 1e-8)) return null;
		if (pivot !== col) {
			const swap = m[col];
			m[col] = m[pivot];
			m[pivot] = swap;
		}
		const div = m[col][col];
		for (let row = col + 1; row < 3; row++) {
			const factor = m[row][col] / div;
			for (let k = col; k < 4; k++) m[row][k] -= factor * m[col][k];
		}
	}

	const x = [0, 0, 0];
	for (let row = 2; row >= 0; row--) {
		let sum = m[row][3];
		for (let k = row + 1; k < 3; k++) sum -= m[row][k] * x[k];
		const div = m[row][row];
		if (!(Math.abs(div) > scale * 1e-8)) return null;
		x[row] = sum / div;
	}
	if (!x.every(Number.isFinite)) return null;
	return x;
}

/** @param {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number }[]} cylinders */
function midpointCentroid(cylinders) {
	let x = 0;
	let y = 0;
	let z = 0;
	for (let i = 0; i < cylinders.length; i++) {
		const cyl = cylinders[i];
		x += (cyl.x1 + cyl.x2) / 2;
		y += (cyl.y1 + cyl.y2) / 2;
		z += (cyl.z1 + cyl.z2) / 2;
	}
	const n = cylinders.length || 1;
	return [x / n, y / n, z / n];
}

/**
 * @param {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number, radius: number }[]} cylinders
 * @param {number[]} origin
 */
function maxRadialExtent(cylinders, origin) {
	let radius = 0;
	const ox = origin[0];
	const oy = origin[1];
	const oz = origin[2];
	for (let i = 0; i < cylinders.length; i++) {
		const cyl = cylinders[i];
		const extra = cyl.radius > 0 ? cyl.radius : 0;
		const d1 = Math.hypot(cyl.x1 - ox, cyl.y1 - oy, cyl.z1 - oz) + extra;
		const d2 = Math.hypot(cyl.x2 - ox, cyl.y2 - oy, cyl.z2 - oz) + extra;
		if (d1 > radius) radius = d1;
		if (d2 > radius) radius = d2;
	}
	return radius;
}

/**
 * @param {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number }[]} cylinders
 * @param {number[]} origin
 */
function medianLineDistance(cylinders, origin) {
	const distances = [];
	for (let i = 0; i < cylinders.length; i++) {
		const cyl = cylinders[i];
		let dx = cyl.x2 - cyl.x1;
		let dy = cyl.y2 - cyl.y1;
		let dz = cyl.z2 - cyl.z1;
		const len = Math.hypot(dx, dy, dz);
		if (!(len > 0)) continue;
		dx /= len;
		dy /= len;
		dz /= len;
		const wx = origin[0] - cyl.x1;
		const wy = origin[1] - cyl.y1;
		const wz = origin[2] - cyl.z1;
		const proj = wx * dx + wy * dy + wz * dz;
		distances.push(Math.hypot(
			origin[0] - (cyl.x1 + proj * dx),
			origin[1] - (cyl.y1 + proj * dy),
			origin[2] - (cyl.z1 + proj * dz)
		));
	}
	if (distances.length === 0) return Infinity;
	distances.sort((a, b) => a - b);
	return distances[distances.length >> 1];
}

/**
 * Keep the triad origin and the axis labels inside the camera fit.
 * @param {THREE.Box3} box
 * @param {THREE.Vector3} origin
 * @param {number} length
 * @param {THREE.Vector3} point
 */
function includeAxesInBox(box, origin, length, point) {
	const reach = length * (1 + AXIS_LABEL_SCALE);
	box.expandByPoint(point.copy(origin));
	box.expandByPoint(point.set(origin.x + reach, origin.y, origin.z));
	box.expandByPoint(point.set(origin.x, origin.y + reach, origin.z));
	box.expandByPoint(point.set(origin.x, origin.y, origin.z + reach));
}

/**
 * Positive X/Y/Z arrows rooted at the orientation center.
 * Shafts share one material per axis; labels stay readable on the white background.
 * @param {number} length
 * @param {THREE.Vector3} origin
 * @returns {THREE.Group}
 */
function buildReferenceAxes(length, origin) {
	const group = new THREE.Group();
	group.name = 'reference-axes';
	const headLength = length * 0.08;
	const shaftLength = Math.max(length - headLength, length * 0.5);
	const shaftRadius = length * 0.012;
	const headRadius = length * 0.032;
	const labelSize = length * AXIS_LABEL_SCALE;

	for (let i = 0; i < AXIS_DEFS.length; i++) {
		const def = AXIS_DEFS[i];
		const dir = new THREE.Vector3(def.x, def.y, def.z);
		const material = new THREE.MeshBasicMaterial({ color: def.color });
		const quat = new THREE.Quaternion().setFromUnitVectors(Y_AXIS, dir);

		const shaft = new THREE.Mesh(
			new THREE.CylinderGeometry(shaftRadius, shaftRadius, shaftLength, 8),
			material
		);
		shaft.quaternion.copy(quat);
		shaft.position.copy(origin).addScaledVector(dir, shaftLength / 2);
		shaft.frustumCulled = false;
		group.add(shaft);

		const head = new THREE.Mesh(
			new THREE.ConeGeometry(headRadius, headLength, 12),
			material
		);
		head.quaternion.copy(quat);
		head.position.copy(origin).addScaledVector(dir, shaftLength + headLength / 2);
		head.frustumCulled = false;
		group.add(head);

		const label = makeAxisLabel(def.label, def.color);
		label.position.copy(origin).addScaledVector(dir, length + labelSize * 0.45);
		label.scale.set(labelSize, labelSize, 1);
		label.frustumCulled = false;
		group.add(label);
	}

	return group;
}

/**
 * @param {string} text
 * @param {number} hex
 * @returns {THREE.Sprite}
 */
function makeAxisLabel(text, hex) {
	const size = 256;
	const canvas = document.createElement('canvas');
	canvas.width = size;
	canvas.height = size;
	const ctx = canvas.getContext('2d');
	const css = '#' + hex.toString(16).padStart(6, '0');
	ctx.font = 'bold 180px sans-serif';
	ctx.textAlign = 'center';
	ctx.textBaseline = 'middle';
	ctx.lineWidth = 18;
	ctx.strokeStyle = '#ffffff';
	ctx.strokeText(text, size / 2, size / 2);
	ctx.fillStyle = css;
	ctx.fillText(text, size / 2, size / 2);

	const texture = new THREE.CanvasTexture(canvas);
	const material = new THREE.SpriteMaterial({
		map: texture,
		transparent: true,
		depthTest: false
	});
	const sprite = new THREE.Sprite(material);
	sprite.renderOrder = 2;
	return sprite;
}

/** @param {THREE.Object3D} object */
function disposeObject(object) {
	const materials = new Set();
	object.traverse((child) => {
		// Sprites share one geometry; disposing it would break later labels.
		if (child.isMesh && child.geometry) child.geometry.dispose();
		const material = child.material;
		if (!material) return;
		const list = Array.isArray(material) ? material : [material];
		for (let i = 0; i < list.length; i++) {
			materials.add(list[i]);
		}
	});
	materials.forEach((material) => {
		if (material.map) material.map.dispose();
		material.dispose();
	});
}
