import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls'

import { parseBild } from './bild_parse'


const Y_AXIS = new THREE.Vector3(0, 1, 0);

/**
 * Interactive view of an orientation-distribution BILD file.
 * Cylinders are one instanced mesh; orbit, zoom, and pan use Z-up.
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

		this.#scene.add(mesh);
		this.#mesh = mesh;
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
