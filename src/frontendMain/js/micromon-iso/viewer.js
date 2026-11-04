import * as THREE from 'three';
import WEBGL from 'three/examples/jsm/capabilities/WebGL.js';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';
import { VolumeRenderShader1 } from 'three/examples/jsm/shaders/VolumeShader.js';

import { parseMrc, defaultLevel, densityHistogram } from './mrcParse.js';
import { extractIsosurface } from './marchingCubes.js';

const SLOT_COLORS = [
	'#3cc2f8', '#dd43e0', '#e6b325', '#3cba7a', '#e25b45',
	'#8b7cf6', '#2aa7a1', '#e07a3d', '#5b8def', '#c06c84'
];

const SHADE_DEFAULTS = {
	light: 0.85,
	fill: 0.65,
	shine: 28,
	specular: 0.2
};

/**
 * Mesh isosurface viewer. One WebGL canvas, any number of maps, real density units.
 */
export class IsoViewer {

	#alive = false;
	#renderer = null;
	#host = null;
	#scene = null;
	#camera = null;
	#controls = null;
	#size = 0;
	#order = [];
	#needsRender = false;
	#separate = true;
	#mode = 'iso';
	#levelsLocked = false;
	#colormapName = 'viridis';
	#floatLinear = false;
	#worker = null;
	#workerUrl = null;
	#useMainThread = false;
	#mainScheduled = false;
	#workerFailed = false;

	#volumes = {};
	#bounds = {};
	#isoMesh = {};
	#isoMat = {};
	#anchor = {};
	#mipMesh = {};
	#planes = {};
	#planeOn = { x: true, y: true, z: true };
	#planeInterp = 1;
	#planeIndex = { x: 0, y: 0, z: 0 };
	#planeTouched = { x: false, y: false, z: false };
	#planeSlider = {};
	#planeReadout = {};
	#planePanel = null;
	#ready = {};
	#requestSerial = 0;
	#pending = {};
	#strideOf = new Map();
	#latestMain = {};
	#timers = {};
	#rows = {};
	#status = {};
	#sigma = {};
	#extent = {};
	#hist = {};
	#histMarker = {};
	#level = {};
	#dragging = {};
	#refineTimer = {};
	#number = {};
	#panel = null;
	#cards = null;
	#titles = {};
	#pickers = {};
	#close = {};
	#up = {};
	#down = {};
	#onAddMap = null;
	#onCloseMap = null;
	#onReorder = null;
	#modeSelect = null;
	#lockLevels = null;
	#colormapSelect = null;
	#resetButton = null;
	#shadePanel = null;
	#shadeSummary = null;
	#lightRow = null;
	#colormaps = {};
	#hemi = null;
	#headlight = null;
	#shadeInputs = {};
	#visible = {};
	#eye = {};
	#live = {};
	#colorTex = {};
	#orbiting = false;

	/**
	 * @param {HTMLElement} hostElement
	 * @param {HTMLElement} controlsHost
	 * @param {number} size
	 */
	init(hostElement, controlsHost, size) {
		if (this.#renderer) return;
		this.#alive = true;

		if (WEBGL.isWebGL2Available() === false) {
			hostElement.appendChild(WEBGL.getWebGL2ErrorMessage());
			return;
		}

		const scene = new THREE.Scene();
		const camera = new THREE.PerspectiveCamera(30, 1, 0.1, 1000);
		camera.up.set(0, 0, 1);
		camera.position.set(-1, -1, 1);

		const hemi = new THREE.HemisphereLight(0xffffff, 0x4a5560, 0.65);
		scene.add(hemi);
		const headlight = new THREE.DirectionalLight(0xffffff, 0.85);
		headlight.position.set(0.4, 0.2, 1);
		camera.add(headlight);
		scene.add(camera);
		this.#hemi = hemi;
		this.#headlight = headlight;

		const renderer = new THREE.WebGLRenderer({ alpha: true, antialias: true });
		renderer.setClearColor(0x000000, 0);
		renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1));
		renderer.setSize(Math.max(size, 1), Math.max(size, 1));
		renderer.domElement.style.display = 'block';
		renderer.domElement.style.touchAction = 'none';
		hostElement.appendChild(renderer.domElement);

		const gl = renderer.getContext();
		this.#floatLinear = !!(gl && gl.getExtension('OES_texture_float_linear'));

		const controls = new OrbitControls(camera, renderer.domElement);
		controls.enablePan = false;
		controls.enableDamping = false;
		controls.addEventListener('change', () => {
			this.#needsRender = true;
		});
		// The old viewer redrew a single box. A full mesh at retina resolution
		// is heavier, so orbit at screen resolution and restore detail on release.
		controls.addEventListener('start', () => {
			this.#orbiting = true;
			this.#renderer.setPixelRatio(1);
			this.#needsRender = true;
		});
		controls.addEventListener('end', () => {
			this.#orbiting = false;
			this.#applyPixelRatio();
			this.#needsRender = true;
		});

		this.#host = hostElement;
		this.#scene = scene;
		this.#camera = camera;
		this.#renderer = renderer;
		this.#controls = controls;

		const loader = new THREE.TextureLoader();
		this.#colormaps.viridis = loader.load('/textures/cm_viridis.png');
		this.#colormaps.gray = loader.load('/textures/cm_gray.png');

		this.#buildControls(controlsHost);
		this.#startWorker();
		this.resize(size);

		const loop = () => {
			if (!this.#alive) return;
			requestAnimationFrame(loop);
			if (!this.#needsRender) return;
			this.#needsRender = false;
			this.#draw();
		};
		loop();
	}

	/**
	 * @param {number} slot
	 * @param {ArrayBuffer} data
	 */
	setMap(slot, data) {
		if (!this.#renderer) {
			throw new Error('3D viewer is not available (WebGL2 required)');
		}
		this.#ensureSlot(slot);
		const volume = parseMrc(data);
		this.#dropSlot(slot);
		this.#volumes[slot] = volume;
		this.#bounds[slot] = volumeBounds(volume);
		this.#placeAnchor(slot, volume);
		this.#mipMesh[slot] = this.#makeMip(volume);
		this.#anchor[slot].add(this.#mipMesh[slot]);
		const density = this.#mipMesh[slot].userData.mipMaterial.uniforms.u_data.value;
		this.#planes[slot] = this.#makePlanes(volume, density);
		this.#anchor[slot].add(this.#planes[slot].x);
		this.#anchor[slot].add(this.#planes[slot].y);
		this.#anchor[slot].add(this.#planes[slot].z);
		this.#syncPlaneControls();
		this.#rows[slot].hidden = false;
		this.#visible[slot] = true;
		this.#syncEye(slot);
		volume.histogram = densityHistogram(volume.data, volume.min, volume.max, 192);
		this.#configureSlider(slot, volume);
		this.#renderHistogram(slot, volume);
		this.#sendVolume(slot, volume);
		const level = defaultLevel(volume);
		this.#setLevelUi(slot, level);
		this.#armLive(slot);
		this.#syncMaterials();
		this.#request(slot, level, 1);
		this.#fit();
		this.#applyLayout();
	}

	/** @param {number} slot */
	clearMap(slot) {
		if (this.#order.indexOf(slot) < 0) return;
		this.#dropSlot(slot);
		if (this.#renderer) {
			this.#syncMaterials();
			this.#fit();
			this.#applyLayout();
		}
	}

	#dropSlot(slot) {
		clearTimeout(this.#timers[slot]);
		clearTimeout(this.#refineTimer[slot]);
		this.#volumes[slot] = null;
		this.#bounds[slot] = null;
		if (this.#anchor[slot]) this.#anchor[slot].position.set(0, 0, 0);
		this.#ready[slot] = false;
		this.#live[slot] = false;
		this.#pending[slot] = 0;
		this.#latestMain[slot] = null;
		if (this.#isoMesh[slot]) {
			const old = this.#isoMesh[slot].geometry;
			this.#isoMesh[slot].geometry = new THREE.BufferGeometry();
			this.#isoMesh[slot].visible = false;
			old.dispose();
		}
		this.#disposePlanes(slot);
		this.#disposeMip(slot);
		if (this.#worker) {
			this.#worker.postMessage({ type: 'clear', slot: slot });
		}
		if (this.#hist[slot]) {
			const canvas = this.#hist[slot];
			const ctx = canvas.getContext('2d');
			if (ctx) ctx.clearRect(0, 0, canvas.width, canvas.height);
		}
		if (this.#histMarker[slot]) this.#histMarker[slot].style.left = '0%';
		this.#syncPlaneControls();
		if (this.#extent[slot]) this.#extent[slot].textContent = '';
		if (this.#sigma[slot]) this.#sigma[slot].textContent = '';
		if (this.#number[slot]) this.#number[slot].value = '';
		this.#needsRender = true;
	}

	#each(fn) {
		for (let i = 0; i < this.#order.length; i++) fn(this.#order[i]);
	}

	#shownIds() {
		const ids = [];
		this.#each((slot) => {
			if (this.#shown(slot)) ids.push(slot);
		});
		return ids;
	}

	#colorFor(slot) {
		return SLOT_COLORS[(slot - 1) % SLOT_COLORS.length];
	}

	#viewHeight() {
		const count = this.#shownIds().length;
		if (!this.#separate || count <= 1) return this.#size;
		return Math.round(this.#size * Math.ceil(count / 2) / 2);
	}

	#applyLayout() {
		if (!this.#renderer || this.#size < 2) return this.#size || 0;
		const height = this.#viewHeight();
		this.#applyPixelRatio();
		this.#renderer.setSize(this.#size, height);
		if (this.#host) this.#host.style.height = height + 'px';
		this.#needsRender = true;
		return height;
	}

	#ensureSlot(slot) {
		if (this.#order.indexOf(slot) !== -1) return;
		this.#order.push(slot);
		this.#visible[slot] = true;
		this.#ready[slot] = false;
		this.#live[slot] = false;
		this.#pending[slot] = 0;
		this.#level[slot] = 0;
		this.#dragging[slot] = false;
		const material = new THREE.MeshPhongMaterial({
			color: this.#colorFor(slot),
			shininess: SHADE_DEFAULTS.shine,
			specular: new THREE.Color(SHADE_DEFAULTS.specular, SHADE_DEFAULTS.specular, SHADE_DEFAULTS.specular),
			side: THREE.FrontSide
		});
		if (this.#shadeInputs.shine) material.shininess = Number(this.#shadeInputs.shine.value);
		if (this.#shadeInputs.specular) {
			const specular = Number(this.#shadeInputs.specular.value);
			material.specular.setRGB(specular, specular, specular);
		}
		const mesh = new THREE.Mesh(new THREE.BufferGeometry(), material);
		mesh.visible = false;
		mesh.frustumCulled = true;
		const anchor = new THREE.Group();
		anchor.add(mesh);
		this.#scene.add(anchor);
		this.#anchor[slot] = anchor;
		this.#isoMat[slot] = material;
		this.#isoMesh[slot] = mesh;
		if (this.#cards) this.#cards.appendChild(this.#buildRow(slot));
		this.#syncCloseButtons();
		this.#syncMoveButtons();
	}

	/** Create the histogram card for a slot before a volume is chosen. */
	ensureSlot(slot) {
		this.#ensureSlot(slot);
	}

	/** Element inside the histogram card where the volume dropdown is mounted. */
	slotPicker(slot) {
		return this.#pickers[slot] || null;
	}

	/** @param {number} slot @param {string} label */
	setSlotLabel(slot, label) {
		this.#ensureSlot(slot);
		const title = this.#titles[slot];
		if (!title) return;
		const text = label == null ? '' : String(label);
		title.textContent = text.length ? text : ('Map ' + slot);
	}

	/**
	 * @param {function(): void} onAddMap
	 * @param {function(number): void} onCloseMap
	 * @param {function(number, number): void} onReorder
	 */
	setCallbacks(onAddMap, onCloseMap, onReorder) {
		this.#onAddMap = onAddMap;
		this.#onCloseMap = onCloseMap;
		this.#onReorder = onReorder;
	}

	#syncCloseButtons() {
		const hide = this.#order.length <= 1;
		this.#each((slot) => {
			if (this.#close[slot]) this.#close[slot].hidden = hide;
		});
	}

	#syncMoveButtons() {
		const last = this.#order.length - 1;
		this.#each((slot) => {
			const index = this.#order.indexOf(slot);
			if (this.#up[slot]) this.#up[slot].disabled = index <= 0;
			if (this.#down[slot]) this.#down[slot].disabled = index < 0 || index >= last;
		});
	}

	#moveSlot(slot, delta) {
		const index = this.#order.indexOf(slot);
		const next = index + delta;
		if (index < 0 || next < 0 || next >= this.#order.length) return;
		const swapped = this.#order[next];
		this.#order[index] = swapped;
		this.#order[next] = slot;
		const row = this.#rows[slot];
		const other = this.#rows[swapped];
		if (row && other && row.parentNode) {
			if (delta < 0) row.parentNode.insertBefore(row, other);
			else row.parentNode.insertBefore(other, row);
		}
		this.#syncMoveButtons();
		this.#syncMaterials();
		this.#needsRender = true;
		if (this.#onReorder) this.#onReorder(slot, delta);
	}

	/** @param {boolean} separate side-by-side when true, overlaid when false */
	setLayoutSeparate(separate) {
		this.#separate = !!separate;
		this.#syncMaterials();
		this.#applyLayout();
	}

	/** Drop a slot that the page no longer shows. */
	removeSlot(slot) {
		if (this.#order.indexOf(slot) < 0) return;
		this.clearMap(slot);
		if (this.#isoMesh[slot]) {
			this.#isoMesh[slot].geometry.dispose();
			this.#isoMat[slot].dispose();
			this.#isoMesh[slot] = null;
			this.#isoMat[slot] = null;
		}
		if (this.#anchor[slot]) {
			this.#scene.remove(this.#anchor[slot]);
			this.#anchor[slot] = null;
		}
		if (this.#colorTex[slot]) {
			this.#colorTex[slot].dispose();
			this.#colorTex[slot] = null;
		}
		if (this.#rows[slot] && this.#rows[slot].parentNode) {
			this.#rows[slot].parentNode.removeChild(this.#rows[slot]);
		}
		this.#pickers[slot] = null;
		this.#up[slot] = null;
		this.#down[slot] = null;
		if (this.#worker) {
			this.#worker.postMessage({ type: 'remove', slot: slot });
		}
		this.#order.splice(this.#order.indexOf(slot), 1);
		this.#syncCloseButtons();
		this.#syncMoveButtons();
		this.#applyLayout();
	}

	/** @param {number} slot */
	hasMap(slot) {
		return !!this.#volumes[slot];
	}

	/**
	 * @param {number} size CSS width in pixels
	 * @returns {number} canvas height in CSS pixels
	 */
	resize(size) {
		this.#size = size > 0 ? size : 0;
		return this.#applyLayout();
	}

	dispose() {
		this.#alive = false;
		this.#each((slot) => {
			clearTimeout(this.#timers[slot]);
			clearTimeout(this.#refineTimer[slot]);
		});
		if (this.#worker) {
			this.#worker.terminate();
			this.#worker = null;
		}
		if (this.#workerUrl) {
			URL.revokeObjectURL(this.#workerUrl);
			this.#workerUrl = null;
		}
		this.#each((slot) => {
			if (this.#isoMesh[slot]) {
				this.#isoMesh[slot].geometry.dispose();
				this.#isoMat[slot].dispose();
			}
			this.#disposePlanes(slot);
			this.#disposeMip(slot);
			if (this.#colorTex[slot]) this.#colorTex[slot].dispose();
		});
		if (this.#colormaps.viridis) this.#colormaps.viridis.dispose();
		if (this.#colormaps.gray) this.#colormaps.gray.dispose();
		if (this.#controls) this.#controls.dispose();
		if (this.#renderer) {
			const canvas = this.#renderer.domElement;
			this.#renderer.dispose();
			if (canvas.parentNode) canvas.parentNode.removeChild(canvas);
			this.#renderer = null;
		}
		if (this.#panel && this.#panel.parentNode) {
			this.#panel.parentNode.removeChild(this.#panel);
		}
	}

	#startWorker() {
		try {
			this.#worker = new Worker(new URL('./isoWorker.js', import.meta.url));
			this.#bindWorker(this.#worker);
			return;
		} catch (error) {
			console.warn('Module isosurface worker unavailable, trying a blob worker', error);
		}
		try {
			this.#worker = this.#createBlobWorker();
			this.#bindWorker(this.#worker);
		} catch (error) {
			console.warn('Blob isosurface worker unavailable; extracting on the main thread', error);
			this.#useMainThread = true;
		}
	}

	#bindWorker(worker) {
		worker.onmessage = (event) => this.#onWorkerMessage(event.data);
		worker.onerror = (event) => {
			if (!this.#alive || this.#workerFailed) return;
			this.#workerFailed = true;
			console.error('Isosurface worker failed', event.message || event);
			this.#fallbackToMainThread();
		};
	}

	#createBlobWorker() {
		const tables = globalThis.__isoMcTables;
		if (!tables) {
			throw new Error('Marching-cubes tables are not loaded');
		}
		const source = [
			'globalThis.__isoMcTables={edgeTable:new Int32Array(',
			JSON.stringify(Array.from(tables.edgeTable)),
			'),triTable:new Int32Array(',
			JSON.stringify(Array.from(tables.triTable)),
			')};',
			'var extractIsosurface=',
			extractIsosurface.toString(),
			';',
			BLOB_WORKER_RUNTIME
		].join('');
		const blob = new Blob([source], { type: 'application/javascript' });
		this.#workerUrl = URL.createObjectURL(blob);
		return new Worker(this.#workerUrl);
	}

	#fallbackToMainThread() {
		if (this.#useMainThread) return;
		this.#useMainThread = true;
		if (this.#worker) {
			this.#worker.terminate();
			this.#worker = null;
		}
		this.#each((slot) => {
			const volume = this.#volumes[slot];
			if (!volume) return;
			this.#request(slot, this.#level[slot], 1);
		});
	}

	#sendVolume(slot, volume) {
		if (!this.#worker || this.#useMainThread) return;
		const copy = volume.data.slice();
		this.#worker.postMessage({
			type: 'volume',
			slot: slot,
			data: copy,
			nx: volume.nx,
			ny: volume.ny,
			nz: volume.nz,
			voxelX: volume.voxelX,
			voxelY: volume.voxelY,
			voxelZ: volume.voxelZ,
			originX: volume.originX,
			originY: volume.originY,
			originZ: volume.originZ
		}, [copy.buffer]);
	}

	#request(slot, level, stride) {
		const volume = this.#volumes[slot];
		if (!volume) return;
		const requestId = ++this.#requestSerial;
		this.#pending[slot] = requestId;
		this.#strideOf.set(requestId, stride);
		if (stride === 1) clearTimeout(this.#refineTimer[slot]);
		const job = { type: 'extract', slot: slot, requestId: requestId, level: level, stride: stride };
		if (this.#worker && !this.#useMainThread) {
			this.#worker.postMessage(job);
		} else {
			this.#latestMain[slot] = job;
			if (!this.#mainScheduled) {
				this.#mainScheduled = true;
				setTimeout(() => this.#runMain(), 0);
			}
		}
	}

	#runMain() {
		this.#mainScheduled = false;
		this.#each((slot) => {
			const job = this.#latestMain[slot];
			if (!job) return;
			this.#latestMain[slot] = null;
			const volume = this.#volumes[slot];
			if (!volume) return;
			try {
				const mesh = extractIsosurface(volume, job.level, job.stride);
				this.#applyMesh(slot, job.requestId, mesh);
			} catch (error) {
				this.#applyError(slot, job.requestId, error && error.message ? error.message : String(error));
			}
		});
	}

	#onWorkerMessage(message) {
		if (!message || !this.#alive) return;
		if (message.type === 'mesh') {
			this.#applyMesh(message.slot, message.requestId, message);
		} else if (message.type === 'error') {
			this.#applyError(message.slot, message.requestId, message.message);
		}
	}

	#applyError(slot, requestId, message) {
		this.#strideOf.delete(requestId);
		if (this.#pending[slot] !== requestId) return;
		console.error('Isosurface failed', message);
	}

	#applyMesh(slot, requestId, mesh) {
		const stride = this.#strideOf.get(requestId);
		this.#strideOf.delete(requestId);
		if (!this.#alive || this.#pending[slot] !== requestId || !this.#isoMesh[slot]) return;
		const geometry = new THREE.BufferGeometry();
		if (mesh.indices && mesh.indices.length > 0) {
			geometry.setAttribute('position', new THREE.BufferAttribute(mesh.positions, 3));
			geometry.setAttribute('normal', new THREE.BufferAttribute(mesh.normals, 3));
			geometry.setIndex(new THREE.BufferAttribute(mesh.indices, 1));
			geometry.computeBoundingSphere();
			this.#ready[slot] = true;
		} else {
			this.#ready[slot] = false;
		}
		const old = this.#isoMesh[slot].geometry;
		this.#isoMesh[slot].geometry = geometry;
		old.dispose();
		if (!this.#dragging[slot]) {
			this.#live[slot] = false;
			this.#syncVolumeStyle(slot);
		}
		this.#needsRender = true;
	}

	#schedule(slot, level) {
		clearTimeout(this.#timers[slot]);
		this.#timers[slot] = setTimeout(() => {
			if (!this.#volumes[slot]) return;
			this.#request(slot, level, 1);
		}, 0);
	}

	#draw() {
		if (!this.#renderer || this.#size < 2) return;
		const width = this.#size;
		const height = this.#viewHeight();
		const shown = this.#shownIds();
		if (this.#separate && shown.length > 1) {
			const cols = 2;
			const rows = Math.ceil(shown.length / cols);
			const cellW = width / cols;
			const cellH = height / rows;
			this.#renderer.autoClear = false;
			this.#renderer.setScissorTest(false);
			this.#renderer.setViewport(0, 0, width, height);
			this.#renderer.clear();
			this.#renderer.setScissorTest(true);
			for (let i = 0; i < shown.length; i++) {
				const col = i % cols;
				const row = Math.floor(i / cols);
				const y = height - (row + 1) * cellH;
				this.#renderViewport(shown[i], col * cellW, y, cellW, cellH);
			}
			this.#renderer.setScissorTest(false);
			this.#renderer.autoClear = true;
		} else {
			this.#renderer.setScissorTest(false);
			this.#renderer.setViewport(0, 0, width, height);
			this.#camera.aspect = width / height;
			this.#camera.updateProjectionMatrix();
			this.#showSlot(0);
			this.#renderer.render(this.#scene, this.#camera);
		}
	}

	#renderViewport(slot, x, y, width, height) {
		this.#camera.aspect = width / Math.max(height, 1);
		this.#camera.updateProjectionMatrix();
		this.#renderer.setViewport(x, y, width, height);
		this.#renderer.setScissor(x, y, width, height);
		this.#showSlot(slot);
		this.#renderer.render(this.#scene, this.#camera);
	}

	/** @param {number} slot 0 shows every loaded map */
	#showSlot(slot) {
		const iso = this.#mode === 'iso';
		const planesMode = this.#mode === 'planes';
		this.#each((s) => {
			const on = (slot === 0 ? !!this.#volumes[s] : s === slot) && this.#visible[s];
			const live = iso && this.#live[s];
			if (this.#isoMesh[s]) this.#isoMesh[s].visible = on && iso && this.#ready[s] && !live;
			if (this.#mipMesh[s]) this.#mipMesh[s].visible = on && (this.#mode === 'mip' || live);
			const planes = this.#planes[s];
			if (planes) {
				planes.x.visible = on && planesMode && this.#planeOn.x;
				planes.y.visible = on && planesMode && this.#planeOn.y;
				planes.z.visible = on && planesMode && this.#planeOn.z;
			}
		});
	}

	#shown(slot) {
		return !!this.#volumes[slot] && this.#visible[slot];
	}

	#syncMaterials() {
		const overlay = !this.#separate && this.#shownIds().length > 1;
		this.#applyMaterialState(overlay);
	}

	#applyMaterialState(overlay) {
		const first = this.#shownIds()[0];
		this.#each((slot) => {
			const material = this.#isoMat[slot];
			if (!material) return;
			const fade = overlay && slot !== first;
			material.transparent = fade;
			material.opacity = fade ? 0.72 : 1;
			material.depthWrite = true;
			material.polygonOffset = fade;
			material.polygonOffsetFactor = fade ? -1 : 0;
			material.polygonOffsetUnits = fade ? -1 : 0;
			const mip = this.#mipMesh[slot];
			if (!mip) return;
			const mipMaterial = mip.material;
			if (overlay && this.#mode === 'mip') {
				mipMaterial.transparent = true;
				mipMaterial.depthWrite = false;
				mipMaterial.blending = THREE.AdditiveBlending;
			} else {
				mipMaterial.transparent = false;
				mipMaterial.depthWrite = true;
				mipMaterial.blending = THREE.NormalBlending;
			}
			mipMaterial.needsUpdate = true;
		});
		const slidersOff = this.#mode !== 'iso';
		this.#each((slot) => {
			if (this.#hist[slot]) this.#hist[slot].classList.toggle('is-disabled', slidersOff);
			if (this.#number[slot]) this.#number[slot].disabled = slidersOff;
		});
		if (this.#colormapSelect) this.#colormapSelect.disabled = this.#mode !== 'mip';
	}

	#makeMip(volume) {
		const texture = new THREE.Data3DTexture(volume.data, volume.nx, volume.ny, volume.nz);
		texture.format = THREE.RedFormat;
		texture.type = THREE.FloatType;
		texture.unpackAlignment = 1;
		const filter = this.#floatLinear ? THREE.LinearFilter : THREE.NearestFilter;
		texture.minFilter = filter;
		texture.magFilter = filter;
		texture.needsUpdate = true;

		const shader = VolumeRenderShader1;
		const uniforms = THREE.UniformsUtils.clone(shader.uniforms);
		uniforms.u_data.value = texture;
		uniforms.u_size.value.set(volume.nx, volume.ny, volume.nz);
		uniforms.u_clim.value.set(volume.min, volume.max);
		uniforms.u_renderstyle.value = 0;
		uniforms.u_cmdata.value = this.#colormaps[this.#colormapName] || this.#colormaps.viridis;

		const material = new THREE.ShaderMaterial({
			uniforms: uniforms,
			vertexShader: shader.vertexShader,
			fragmentShader: shader.fragmentShader,
			side: THREE.BackSide
		});
		const isoMaterial = new THREE.ShaderMaterial({
			uniforms: {
				u_data: { value: texture },
				u_size: { value: new THREE.Vector3(volume.nx, volume.ny, volume.nz) },
				u_threshold: { value: 0 },
				u_color: { value: new THREE.Color(0xffffff) }
			},
			vertexShader: LIVE_ISO_VERTEX,
			fragmentShader: LIVE_ISO_FRAGMENT,
			side: THREE.BackSide,
			extensions: { fragDepth: true }
		});
		const geometry = new THREE.BoxGeometry(volume.nx, volume.ny, volume.nz);
		geometry.translate(volume.nx / 2 - 0.5, volume.ny / 2 - 0.5, volume.nz / 2 - 0.5);
		const mesh = new THREE.Mesh(geometry, material);
		mesh.userData.mipMaterial = material;
		mesh.userData.isoMaterial = isoMaterial;
		mesh.scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
		mesh.position.set(volume.originX, volume.originY, volume.originZ);
		mesh.visible = false;
		return mesh;
	}

	#disposeMip(slot) {
		const mesh = this.#mipMesh[slot];
		if (!mesh) return;
		if (mesh.parent) mesh.parent.remove(mesh);
		mesh.geometry.dispose();
		const mipMaterial = mesh.userData.mipMaterial || mesh.material;
		const isoMaterial = mesh.userData.isoMaterial;
		const texture = mipMaterial.uniforms.u_data.value;
		if (texture) texture.dispose();
		mipMaterial.dispose();
		if (isoMaterial && isoMaterial !== mipMaterial) isoMaterial.dispose();
		this.#mipMesh[slot] = null;
	}

	#makePlanes(volume, texture) {
		const planes = {};
		const axes = ['z', 'y', 'x'];
		const geometryAxis = { x: 'yz', y: 'xz', z: 'xy' };
		for (let i = 0; i < axes.length; i++) {
			const axis = axes[i];
			const material = new THREE.ShaderMaterial({
				uniforms: {
					u_data: { value: texture },
					u_size: { value: new THREE.Vector3(volume.nx, volume.ny, volume.nz) },
					u_clim: { value: new THREE.Vector2(volume.min, volume.max) },
					u_shift: { value: new THREE.Vector3() },
					u_interp: { value: this.#planeInterp },
					u_axis: { value: axis === 'x' ? 0 : axis === 'y' ? 1 : 2 }
				},
				vertexShader: PLANE_VERTEX,
				fragmentShader: PLANE_FRAGMENT,
				side: THREE.DoubleSide,
				polygonOffset: true,
				polygonOffsetFactor: i + 1,
				polygonOffsetUnits: 1
			});
			const mesh = new THREE.Mesh(orthoPlaneGeometry(volume, geometryAxis[axis]), material);
			mesh.scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
			mesh.position.set(volume.originX, volume.originY, volume.originZ);
			mesh.visible = this.#planeOn[axis];
			planes[axis] = mesh;
		}
		return planes;
	}

	#disposePlanes(slot) {
		const planes = this.#planes[slot];
		if (!planes) return;
		const axes = ['x', 'y', 'z'];
		for (let i = 0; i < axes.length; i++) {
			const mesh = planes[axes[i]];
			if (!mesh) continue;
			if (mesh.parent) mesh.parent.remove(mesh);
			mesh.geometry.dispose();
			mesh.material.dispose();
		}
		this.#planes[slot] = null;
	}

	#placeAnchor(slot, volume) {
		const anchor = this.#anchor[slot];
		if (!anchor) return;
		// The live preview and the mesh share file coordinates. Shift that pair so
		// the grid center is at the origin, which puts every map in the same place.
		anchor.position.set(
			-(volume.originX + (volume.nx - 1) * 0.5 * volume.voxelX),
			-(volume.originY + (volume.ny - 1) * 0.5 * volume.voxelY),
			-(volume.originZ + (volume.nz - 1) * 0.5 * volume.voxelZ)
		);
	}

	#fit() {
		const box = new THREE.Box3();
		let any = false;
		this.#each((slot) => {
			if (!this.#bounds[slot]) return;
			box.union(this.#bounds[slot]);
			any = true;
		});
		if (!any || !this.#camera) {
			this.#needsRender = true;
			return;
		}
		const center = box.getCenter(new THREE.Vector3());
		const size = box.getSize(new THREE.Vector3());
		const radius = 0.5 * Math.max(size.x, size.y, size.z, 1e-3);
		const fov = this.#camera.fov * Math.PI / 180;
		const dist = radius / Math.sin(fov / 2) * 1.2;
		this.#camera.up.set(0, 0, 1);
		this.#camera.position.copy(center).addScaledVector(new THREE.Vector3(-1, -1, 1).normalize(), dist);
		this.#camera.near = Math.max(dist / 1000, 1e-4);
		this.#camera.far = dist * 20;
		this.#camera.lookAt(center);
		this.#camera.updateProjectionMatrix();
		this.#controls.target.copy(center);
		this.#controls.update();
		this.#needsRender = true;
	}

	#buildControls(controlsHost) {
		const panel = document.createElement('div');
		panel.className = 'iso-controls';

		const globalRow = document.createElement('div');
		globalRow.className = 'iso-global-row';

		const modeLabel = document.createElement('label');
		modeLabel.textContent = 'Style';
		const mode = document.createElement('select');
		mode.innerHTML = '<option value="iso">Isosurface</option><option value="planes">Orthoplanes</option><option value="mip">Maximum intensity</option>';
		mode.addEventListener('change', () => {
			this.#mode = mode.value;
			this.#syncModeChrome();
			this.#each((slot) => this.#syncVolumeStyle(slot));
			this.#syncMaterials();
			this.#needsRender = true;
		});
		modeLabel.appendChild(mode);
		this.#modeSelect = mode;

		const lock = document.createElement('label');
		lock.className = 'iso-lock';
		const lockBox = document.createElement('input');
		lockBox.type = 'checkbox';
		lockBox.title = 'Use one density level for every map';
		lockBox.addEventListener('change', () => {
			this.#levelsLocked = lockBox.checked;
			if (!lockBox.checked) return;
			const slots = this.#levelSlots(null);
			if (!slots.length) return;
			const level = this.#level[slots[0]];
			this.#setLevels(slots[0], level, false);
		});
		lock.appendChild(lockBox);
		lock.appendChild(document.createTextNode('Lock levels'));
		this.#lockLevels = lock;

		const colorLabel = document.createElement('label');
		colorLabel.className = 'iso-colormap';
		colorLabel.textContent = 'Colormap';
		const colormap = document.createElement('select');
		colormap.innerHTML = '<option value="viridis">viridis</option><option value="gray">gray</option>';
		colormap.disabled = true;
		colormap.addEventListener('change', () => {
			this.#colormapName = colormap.value;
			this.#each((slot) => this.#syncVolumeStyle(slot));
			this.#needsRender = true;
		});
		colorLabel.appendChild(colormap);
		this.#colormapSelect = colormap;

		const reset = document.createElement('button');
		reset.type = 'button';
		reset.className = 'iso-reset';
		reset.textContent = 'Reset';
		reset.title = 'Restore the camera and shading';
		reset.addEventListener('click', () => this.#resetScene());
		this.#resetButton = reset;

		globalRow.appendChild(modeLabel);
		globalRow.appendChild(lock);
		panel.appendChild(globalRow);

		const shade = document.createElement('details');
		shade.className = 'iso-shade';
		const summary = document.createElement('summary');
		summary.textContent = 'Display';
		this.#shadeSummary = summary;
		const lights = this.#buildLightRow();
		this.#lightRow = lights;
		lights.appendChild(reset);
		shade.appendChild(summary);
		shade.appendChild(lights);
		shade.appendChild(colorLabel);
		const planePanel = this.#buildPlaneToggles();
		this.#planePanel = planePanel;
		shade.appendChild(planePanel);
		this.#shadePanel = shade;
		panel.appendChild(shade);
		this.#syncModeChrome();
		const cards = document.createElement('div');
		cards.className = 'iso-cards';
		panel.appendChild(cards);
		this.#cards = cards;
		const add = document.createElement('button');
		add.type = 'button';
		add.className = 'iso-add';
		add.textContent = 'Add map';
		add.addEventListener('click', () => {
			if (this.#onAddMap) this.#onAddMap();
		});
		panel.appendChild(add);
		controlsHost.appendChild(panel);
		this.#panel = panel;
	}

	#buildPlaneToggles() {
		const row = document.createElement('div');
		row.className = 'iso-planes';
		const filter = document.createElement('label');
		filter.className = 'iso-plane-filter';
		filter.appendChild(document.createTextNode('Interpolation'));
		const select = document.createElement('select');
		select.innerHTML = '<option value="0">Nearest</option><option value="1">Linear</option>';
		select.value = String(this.#planeInterp);
		select.addEventListener('change', () => {
			this.#planeInterp = Number(select.value);
			this.#applyPlaneInterp();
		});
		filter.appendChild(select);
		row.appendChild(filter);
		const axes = ['x', 'y', 'z'];
		for (let i = 0; i < axes.length; i++) {
			const axis = axes[i];
			const line = document.createElement('div');
			line.className = 'iso-plane-row';
			const check = document.createElement('input');
			check.type = 'checkbox';
			check.checked = this.#planeOn[axis];
			check.title = 'Show the ' + axis.toUpperCase() + ' plane';
			check.addEventListener('change', () => {
				this.#planeOn[axis] = check.checked;
				line.classList.toggle('is-off', !check.checked);
				slider.disabled = !check.checked || this.#axisCount(axis) < 1;
				this.#needsRender = true;
			});
			const name = document.createElement('span');
			name.textContent = axis.toUpperCase();
			const slider = document.createElement('input');
			slider.type = 'range';
			slider.min = '0';
			slider.max = '0';
			slider.step = '1';
			slider.value = '0';
			slider.title = 'Slice along ' + axis.toUpperCase();
			slider.addEventListener('input', () => {
				this.#planeTouched[axis] = true;
				this.#planeIndex[axis] = Number(slider.value);
				if (this.#planeReadout[axis]) this.#planeReadout[axis].textContent = slider.value;
				this.#syncPlanePositions();
				this.#needsRender = true;
			});
			const readout = document.createElement('span');
			readout.className = 'iso-plane-index';
			readout.textContent = '0';
			line.appendChild(check);
			line.appendChild(name);
			line.appendChild(slider);
			line.appendChild(readout);
			row.appendChild(line);
			this.#planeSlider[axis] = slider;
			this.#planeReadout[axis] = readout;
		}
		const reset = document.createElement('button');
		reset.type = 'button';
		reset.className = 'iso-reset';
		reset.textContent = 'Reset';
		reset.title = 'Center the planes';
		reset.addEventListener('click', () => {
			this.#planeTouched.x = false;
			this.#planeTouched.y = false;
			this.#planeTouched.z = false;
			this.#syncPlaneControls();
			this.#needsRender = true;
		});
		row.appendChild(reset);
		return row;
	}

	#applyPlaneInterp() {
		const mode = this.#planeInterp;
		this.#each((slot) => {
			const planes = this.#planes[slot];
			if (!planes) return;
			const axes = ['x', 'y', 'z'];
			for (let i = 0; i < axes.length; i++) {
				const mesh = planes[axes[i]];
				if (!mesh || !mesh.material.uniforms.u_interp) continue;
				mesh.material.uniforms.u_interp.value = mode;
			}
		});
		this.#needsRender = true;
	}

	#axisCount(axis) {
		let count = 0;
		this.#each((slot) => {
			const volume = this.#volumes[slot];
			if (!volume) return;
			const n = axis === 'x' ? volume.nx : axis === 'y' ? volume.ny : volume.nz;
			if (n > count) count = n;
		});
		return count;
	}

	#syncPlaneControls() {
		const axes = ['x', 'y', 'z'];
		for (let i = 0; i < axes.length; i++) {
			const axis = axes[i];
			const count = this.#axisCount(axis);
			const max = Math.max(count - 1, 0);
			if (!this.#planeTouched[axis]) this.#planeIndex[axis] = Math.floor(max / 2);
			if (this.#planeIndex[axis] > max) this.#planeIndex[axis] = max;
			if (this.#planeIndex[axis] < 0) this.#planeIndex[axis] = 0;
			const slider = this.#planeSlider[axis];
			if (slider) {
				slider.max = String(max);
				slider.value = String(this.#planeIndex[axis]);
				slider.disabled = count < 1 || !this.#planeOn[axis];
				if (slider.parentElement) slider.parentElement.classList.toggle('is-off', !this.#planeOn[axis]);
			}
			if (this.#planeReadout[axis]) this.#planeReadout[axis].textContent = String(this.#planeIndex[axis]);
		}
		this.#syncPlanePositions();
	}

	#syncPlanePositions() {
		this.#each((slot) => {
			const volume = this.#volumes[slot];
			const planes = this.#planes[slot];
			if (!volume || !planes) return;
			const x = Math.min(this.#planeIndex.x, volume.nx - 1);
			const y = Math.min(this.#planeIndex.y, volume.ny - 1);
			const z = Math.min(this.#planeIndex.z, volume.nz - 1);
			this.#offsetPlane(planes.x, volume, x - (volume.nx - 1) / 2, 0, 0);
			this.#offsetPlane(planes.y, volume, 0, y - (volume.ny - 1) / 2, 0);
			this.#offsetPlane(planes.z, volume, 0, 0, z - (volume.nz - 1) / 2);
		});
	}

	#offsetPlane(mesh, volume, dx, dy, dz) {
		mesh.position.set(
			volume.originX + dx * volume.voxelX,
			volume.originY + dy * volume.voxelY,
			volume.originZ + dz * volume.voxelZ
		);
		const shift = mesh.material.uniforms.u_shift;
		if (shift) shift.value.set(dx, dy, dz);
	}

	#syncModeChrome() {
		const iso = this.#mode === 'iso';
		const mip = this.#mode === 'mip';
		const planes = this.#mode === 'planes';
		if (this.#resetButton) this.#resetButton.hidden = !iso;
		if (this.#lightRow) this.#lightRow.hidden = !iso;
		if (this.#planePanel) this.#planePanel.hidden = !planes;
		if (this.#lockLevels) this.#lockLevels.hidden = !iso;
		if (this.#shadeSummary) {
			this.#shadeSummary.textContent = iso ? 'Shading' : mip ? 'Colormap' : 'Planes';
		}
		const colormap = this.#colormapSelect && this.#colormapSelect.parentElement;
		if (colormap) colormap.hidden = !mip;
	}

	#buildLightRow() {
		const row = document.createElement('div');
		row.className = 'iso-light-row';

		const addSlider = (key, label, min, max, step, title) => {
			const wrap = document.createElement('label');
			wrap.title = title;
			const name = document.createElement('span');
			name.textContent = label;
			const input = document.createElement('input');
			input.type = 'range';
			input.min = String(min);
			input.max = String(max);
			input.step = String(step);
			input.value = String(SHADE_DEFAULTS[key]);
			input.addEventListener('input', () => {
				this.#applyShade(key, Number(input.value));
				this.#needsRender = true;
			});
			wrap.appendChild(name);
			wrap.appendChild(input);
			row.appendChild(wrap);
			this.#shadeInputs[key] = input;
		};

		addSlider('light', 'Light', 0, 2, 0.05, 'Key light strength');
		addSlider('fill', 'Fill', 0, 2, 0.05, 'Ambient fill from above and below');
		addSlider('shine', 'Shine', 0, 120, 1, 'How tight the highlight is');
		addSlider('specular', 'Specular', 0, 1, 0.05, 'Highlight brightness');
		return row;
	}

	#applyShade(key, value) {
		if (key === 'light') {
			if (this.#headlight) this.#headlight.intensity = value;
		} else if (key === 'fill') {
			if (this.#hemi) this.#hemi.intensity = value;
		} else if (key === 'shine') {
			this.#each((slot) => {
				if (this.#isoMat[slot]) this.#isoMat[slot].shininess = value;
			});
		} else if (key === 'specular') {
			this.#each((slot) => {
				if (this.#isoMat[slot]) this.#isoMat[slot].specular.setRGB(value, value, value);
			});
		}
	}

	#resetScene() {
		const keys = Object.keys(SHADE_DEFAULTS);
		for (let i = 0; i < keys.length; i++) {
			const key = keys[i];
			const input = this.#shadeInputs[key];
			if (input) input.value = String(SHADE_DEFAULTS[key]);
			this.#applyShade(key, SHADE_DEFAULTS[key]);
		}
		this.#fit();
	}

	#syncEye(slot) {
		const eye = this.#eye[slot];
		if (!eye) return;
		const shown = this.#visible[slot];
		eye.classList.toggle('is-off', !shown);
		eye.title = shown ? 'Hide map ' + slot : 'Show map ' + slot;
		const icon = eye.querySelector('i');
		if (icon) icon.className = shown ? 'fas fa-eye' : 'fas fa-eye-slash';
	}

	#buildRow(slot) {
		const row = document.createElement('div');
		row.className = 'iso-map-row';

		const titleRow = document.createElement('div');
		titleRow.className = 'iso-map-title';

		const name = document.createElement('span');
		name.className = 'iso-map-name';
		name.textContent = 'Map ' + slot;
		this.#titles[slot] = name;

		const moves = document.createElement('span');
		moves.className = 'iso-move';
		const up = document.createElement('button');
		up.type = 'button';
		up.className = 'iso-move-btn';
		up.title = 'Move up';
		up.setAttribute('aria-label', 'Move up');
		up.innerHTML = '<i class="fas fa-caret-up" aria-hidden="true"></i>';
		up.addEventListener('click', () => this.#moveSlot(slot, -1));
		const down = document.createElement('button');
		down.type = 'button';
		down.className = 'iso-move-btn';
		down.title = 'Move down';
		down.setAttribute('aria-label', 'Move down');
		down.innerHTML = '<i class="fas fa-caret-down" aria-hidden="true"></i>';
		down.addEventListener('click', () => this.#moveSlot(slot, 1));
		this.#up[slot] = up;
		this.#down[slot] = down;
		moves.appendChild(up);
		moves.appendChild(down);

		const close = document.createElement('button');
		close.type = 'button';
		close.className = 'iso-close';
		close.textContent = 'Close';
		close.title = 'Remove this map';
		close.addEventListener('click', () => {
			if (this.#onCloseMap) this.#onCloseMap(slot);
		});
		this.#close[slot] = close;
		const picker = document.createElement('div');
		picker.className = 'iso-map-picker';
		this.#pickers[slot] = picker;
		titleRow.appendChild(moves);
		titleRow.appendChild(picker);
		titleRow.appendChild(close);

		const head = document.createElement('div');
		head.className = 'iso-map-head';

		const eye = document.createElement('button');
		eye.type = 'button';
		eye.className = 'iso-eye';
		eye.title = 'Hide map';
		eye.innerHTML = '<i class="fas fa-eye" aria-hidden="true"></i>';
		eye.addEventListener('click', () => {
			this.#visible[slot] = !this.#visible[slot];
			this.#syncEye(slot);
			this.#syncMaterials();
			this.#applyLayout();
		});
		this.#eye[slot] = eye;
		this.#colorTex[slot] = solidColorTexture(this.#colorFor(slot));

		const color = document.createElement('input');
		color.type = 'color';
		color.value = this.#colorFor(slot);
		color.title = 'Surface color';
		color.addEventListener('input', () => {
			this.#isoMat[slot].color.set(color.value);
			this.#paintColorTex(slot, color.value);
			if (this.#live[slot]) this.#syncVolumeStyle(slot);
			this.#needsRender = true;
		});

		const levelLabel = document.createElement('span');
		levelLabel.className = 'iso-level-label';
		levelLabel.textContent = 'Level';

		const number = document.createElement('input');
		number.type = 'number';
		number.step = 'any';
		number.title = 'Density value';
		number.addEventListener('change', () => {
			const volume = this.#volumes[slot];
			if (!volume) return;
			const level = clampLevel(volume, Number(number.value));
			this.#setLevels(slot, level, false);
		});

		const extent = document.createElement('span');
		extent.className = 'iso-extent';
		extent.title = 'Minimum and maximum density';

		const sigma = document.createElement('span');
		sigma.className = 'iso-sigma';
		sigma.title = 'Standard deviations from the mean';

		head.appendChild(eye);
		head.appendChild(color);
		head.appendChild(levelLabel);
		head.appendChild(number);
		head.appendChild(extent);
		head.appendChild(sigma);

		const canvas = document.createElement('canvas');
		canvas.className = 'iso-hist';
		canvas.title = 'Drag to set the density threshold';
		const marker = document.createElement('div');
		marker.className = 'iso-hist-marker';
		const wrap = document.createElement('div');
		wrap.className = 'iso-hist-wrap';
		wrap.appendChild(canvas);
		wrap.appendChild(marker);
		wrap.addEventListener('pointerdown', (event) => {
			if (this.#mode !== 'iso' || !this.#volumes[slot]) return;
			const slots = this.#levelSlots(slot);
			for (let i = 0; i < slots.length; i++) {
				const id = slots[i];
				clearTimeout(this.#refineTimer[id]);
				this.#dragging[id] = true;
				// Drop any mesh the worker is about to deliver. The drag is drawn
				// by moving the volume-shader threshold, the same way the old viewer did.
				this.#pending[id] = ++this.#requestSerial;
				this.#live[id] = true;
			}
			wrap.setPointerCapture(event.pointerId);
			this.#levelFromPointer(slot, event, true);
		});
		wrap.addEventListener('pointermove', (event) => {
			if (!this.#dragging[slot]) return;
			this.#levelFromPointer(slot, event, true);
		});
		const endDrag = (event) => {
			if (!this.#dragging[slot]) return;
			const slots = this.#levelSlots(slot);
			for (let i = 0; i < slots.length; i++) this.#dragging[slots[i]] = false;
			this.#levelFromPointer(slot, event, false);
		};
		wrap.addEventListener('pointerup', endDrag);
		wrap.addEventListener('pointercancel', endDrag);

		row.appendChild(titleRow);
		row.appendChild(head);
		row.appendChild(wrap);

		this.#rows[slot] = row;
		this.#hist[slot] = canvas;
		this.#histMarker[slot] = marker;
		this.#syncEye(slot);
		this.#extent[slot] = extent;
		this.#number[slot] = number;
		this.#sigma[slot] = sigma;
		return row;
	}

	#levelFromPointer(slot, event, preview) {
		const volume = this.#volumes[slot];
		const canvas = this.#hist[slot];
		if (!volume || !canvas) return;
		const rect = canvas.getBoundingClientRect();
		const width = rect.width || 1;
		let t = (event.clientX - rect.left) / width;
		if (t < 0) t = 0;
		else if (t > 1) t = 1;
		const span = volume.max - volume.min;
		const level = span > 0 ? volume.min + t * span : volume.min;
		this.#setLevels(slot, level, preview);
	}

	#levelSlots(slot) {
		if (!this.#levelsLocked) return [slot];
		const ids = [];
		this.#each((id) => {
			if (this.#volumes[id]) ids.push(id);
		});
		return ids.length ? ids : [slot];
	}

	#setLevels(slot, level, preview) {
		const slots = this.#levelSlots(slot);
		for (let i = 0; i < slots.length; i++) {
			const id = slots[i];
			const volume = this.#volumes[id];
			if (!volume) continue;
			const clamped = clampLevel(volume, level);
			this.#setLevelUi(id, clamped);
			if (preview) {
				this.#live[id] = true;
				this.#syncVolumeStyle(id);
			} else {
				this.#armLive(id);
				this.#schedule(id, clamped);
			}
		}
		if (preview) this.#needsRender = true;
	}

	/**
	 * Show the volume-shader contour at the current level until a marching-cubes
	 * mesh for that level arrives. The mesh is unchanged; this is only the live drag.
	 */
	#armLive(slot) {
		this.#live[slot] = true;
		this.#syncVolumeStyle(slot);
		this.#needsRender = true;
	}

	#syncVolumeStyle(slot) {
		const mesh = this.#mipMesh[slot];
		if (!mesh) return;
		const live = this.#mode === 'iso' && this.#live[slot];
		const mipMaterial = mesh.userData.mipMaterial;
		const isoMaterial = mesh.userData.isoMaterial;
		if (live && isoMaterial) {
			mesh.material = isoMaterial;
			isoMaterial.uniforms.u_threshold.value = this.#level[slot];
			const surface = this.#isoMat[slot];
			isoMaterial.uniforms.u_color.value.set(surface ? surface.color : this.#colorFor(slot));
		} else if (mipMaterial) {
			mesh.material = mipMaterial;
			mipMaterial.uniforms.u_renderstyle.value = 0;
			mipMaterial.uniforms.u_cmdata.value = this.#colormaps[this.#colormapName] || this.#colormaps.viridis;
		}
	}

	#paintColorTex(slot, hex) {
		const next = solidColorTexture(hex);
		if (this.#colorTex[slot]) this.#colorTex[slot].dispose();
		this.#colorTex[slot] = next;
	}

	#applyPixelRatio() {
		if (!this.#renderer) return;
		const ratio = this.#orbiting ? 1 : Math.min(2, window.devicePixelRatio || 1);
		this.#renderer.setPixelRatio(ratio);
	}

	#renderHistogram(slot, volume) {
		const bins = volume.histogram;
		const canvas = this.#hist[slot];
		if (!canvas) return;
		const cssH = 64;
		const cssW = Math.max(canvas.clientWidth || 0, 1);
		const dpr = Math.min(2, window.devicePixelRatio || 1);
		const pxW = Math.round(cssW * dpr);
		const pxH = Math.round(cssH * dpr);
		if (canvas.width !== pxW) canvas.width = pxW;
		if (canvas.height !== pxH) canvas.height = pxH;
		const ctx = canvas.getContext('2d');
		ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
		ctx.fillStyle = '#ffffff';
		ctx.fillRect(0, 0, cssW, cssH);
		ctx.strokeStyle = '#d5d5d5';
		ctx.strokeRect(0.5, 0.5, cssW - 1, cssH - 1);
		let peak = 1;
		for (let i = 0; i < bins.length; i++) {
			if (bins[i] > peak) peak = bins[i];
		}
		ctx.fillStyle = '#111111';
		const barW = cssW / bins.length;
		const plotH = cssH - 4;
		for (let i = 0; i < bins.length; i++) {
			const h = bins[i] / peak * plotH;
			if (h <= 0) continue;
			ctx.fillRect(i * barW, cssH - 2 - h, Math.max(barW, 1), h);
		}
		if (this.#extent[slot]) {
			this.#extent[slot].textContent = formatLimit(volume.min) + ' – ' + formatLimit(volume.max);
		}
		this.#paintMarker(slot, this.#level[slot]);
	}

	#paintMarker(slot, level) {
		const marker = this.#histMarker[slot];
		const volume = this.#volumes[slot];
		if (!marker || !volume) return;
		const span = volume.max - volume.min;
		const t = span > 0 ? (level - volume.min) / span : 0;
		const clamped = t < 0 ? 0 : (t > 1 ? 1 : t);
		marker.style.left = (clamped * 100) + '%';
	}

	#configureSlider(slot, volume) {
		const number = this.#number[slot];
		number.step = 'any';
		if (this.#extent[slot]) {
			this.#extent[slot].textContent = formatLimit(volume.min) + ' – ' + formatLimit(volume.max);
		}
	}

	#setLevelUi(slot, level) {
		this.#level[slot] = level;
		if (this.#number[slot]) this.#number[slot].value = formatLevel(level);
		this.#updateSigma(slot, level);
		this.#paintMarker(slot, level);
	}

	#updateSigma(slot, level) {
		const volume = this.#volumes[slot];
		if (!volume || !this.#sigma[slot]) return;
		if (!(volume.rms > 0)) {
			this.#sigma[slot].textContent = '';
			return;
		}
		const sigma = (level - volume.mean) / volume.rms;
		this.#sigma[slot].textContent = formatLevel(sigma) + ' σ';
	}
}

function volumeBounds(volume) {
	const hx = volume.nx * volume.voxelX * 0.5;
	const hy = volume.ny * volume.voxelY * 0.5;
	const hz = volume.nz * volume.voxelZ * 0.5;
	return new THREE.Box3(
		new THREE.Vector3(-hx, -hy, -hz),
		new THREE.Vector3(hx, hy, hz)
	);
}

// Live drag preview. Marches the camera ray in the same index space as the
// marching-cubes mesh and samples texel centers, so the contour sits on the mesh.
// The ray is built in the vertex shader: three.js only declares modelMatrix there,
// and a fragment shader that reads it fails to compile (the preview then draws nothing).
const LIVE_ISO_VERTEX = `
varying vec3 vOrigin;
varying vec3 vDirection;
varying mat4 vViewProj;
void main() {
	vOrigin = (inverse(modelMatrix) * vec4(cameraPosition, 1.0)).xyz;
	vDirection = position - vOrigin;
	vViewProj = projectionMatrix * modelViewMatrix;
	gl_Position = vViewProj * vec4(position, 1.0);
}
`;

const LIVE_ISO_FRAGMENT = `
precision highp float;
precision highp sampler3D;
uniform sampler3D u_data;
uniform vec3 u_size;
uniform float u_threshold;
uniform vec3 u_color;
varying vec3 vOrigin;
varying vec3 vDirection;
varying mat4 vViewProj;

vec2 hitBox(vec3 origin, vec3 dir, vec3 boxMin, vec3 boxMax) {
	vec3 inv = 1.0 / dir;
	vec3 t0 = (boxMin - origin) * inv;
	vec3 t1 = (boxMax - origin) * inv;
	vec3 tmin = min(t0, t1);
	vec3 tmax = max(t0, t1);
	float enter = max(tmin.x, max(tmin.y, tmin.z));
	float exit = min(tmax.x, min(tmax.y, tmax.z));
	return vec2(enter, exit);
}

float sampleIndex(vec3 p) {
	return texture(u_data, (p + 0.5) / u_size).r;
}

void main() {
	vec3 rayDir = normalize(vDirection);
	vec2 span = hitBox(vOrigin, rayDir, vec3(-0.5), u_size - 0.5);
	if (span.x > span.y) discard;
	float t = max(span.x, 0.0);
	float travel = max(span.y - t, 0.0);
	float stepLen = max(travel / 899.0, 0.35);
	const int MAX_STEPS = 900;
	bool found = false;
	vec3 hitP = vOrigin;
	for (int i = 0; i < MAX_STEPS; i++) {
		if (t > span.y) break;
		vec3 p = vOrigin + rayDir * t;
		if (sampleIndex(p) >= u_threshold) {
			vec3 lo = p - rayDir * stepLen;
			vec3 hi = p;
			for (int k = 0; k < 6; k++) {
				vec3 mid = 0.5 * (lo + hi);
				if (sampleIndex(mid) >= u_threshold) hi = mid;
				else lo = mid;
			}
			hitP = hi;
			found = true;
			break;
		}
		t += stepLen;
	}
	if (!found) discard;
	float e = 1.0;
	vec3 g = vec3(
		sampleIndex(hitP + vec3(-e, 0.0, 0.0)) - sampleIndex(hitP + vec3(e, 0.0, 0.0)),
		sampleIndex(hitP + vec3(0.0, -e, 0.0)) - sampleIndex(hitP + vec3(0.0, e, 0.0)),
		sampleIndex(hitP + vec3(0.0, 0.0, -e)) - sampleIndex(hitP + vec3(0.0, 0.0, e))
	);
	float glen = length(g);
	vec3 n = glen > 1e-5 ? g / glen : rayDir;
	float shade = 0.28 + 0.72 * abs(dot(n, rayDir));
	gl_FragColor = vec4(u_color * shade, 1.0);
	vec4 clip = vViewProj * vec4(hitP, 1.0);
	float ndc = clip.z / clip.w;
	gl_FragDepth = clamp(ndc * 0.5 + 0.5, 0.0, 1.0);
}
`;

function orthoPlaneGeometry(volume, axis) {
	const nx = volume.nx;
	const ny = volume.ny;
	const nz = volume.nz;
	let geometry;
	if (axis === 'xy') {
		geometry = new THREE.PlaneGeometry(nx, ny);
		geometry.translate(nx / 2 - 0.5, ny / 2 - 0.5, (nz - 1) / 2);
	} else if (axis === 'xz') {
		geometry = new THREE.PlaneGeometry(nx, nz);
		geometry.rotateX(Math.PI / 2);
		geometry.translate(nx / 2 - 0.5, (ny - 1) / 2, nz / 2 - 0.5);
	} else {
		geometry = new THREE.PlaneGeometry(nz, ny);
		geometry.rotateY(Math.PI / 2);
		geometry.translate((nx - 1) / 2, ny / 2 - 0.5, nz / 2 - 0.5);
	}
	return geometry;
}

const PLANE_VERTEX = `
varying vec3 vIndex;
void main() {
	vIndex = position;
	gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
}
`;

const PLANE_FRAGMENT = `
precision highp float;
precision highp sampler3D;
uniform sampler3D u_data;
uniform vec3 u_size;
uniform vec2 u_clim;
uniform vec3 u_shift;
uniform int u_interp;
uniform int u_axis;
varying vec3 vIndex;

float fetchIndex(ivec3 i) {
	i = clamp(i, ivec3(0), ivec3(u_size) - ivec3(1));
	return texelFetch(u_data, i, 0).r;
}

float samplePlane(vec3 p) {
	if (u_interp == 0) {
		return fetchIndex(ivec3(floor(p + 0.5)));
	}
	vec3 q = p;
	if (u_axis == 0) q.x = floor(p.x + 0.5);
	else if (u_axis == 1) q.y = floor(p.y + 0.5);
	else q.z = floor(p.z + 0.5);
	vec3 i0 = floor(q);
	vec3 f = q - i0;
	ivec3 i = ivec3(i0);
	if (u_axis == 0) {
		float a = fetchIndex(i);
		float b = fetchIndex(i + ivec3(0, 1, 0));
		float c = fetchIndex(i + ivec3(0, 0, 1));
		float d = fetchIndex(i + ivec3(0, 1, 1));
		return mix(mix(a, b, f.y), mix(c, d, f.y), f.z);
	}
	if (u_axis == 1) {
		float a = fetchIndex(i);
		float b = fetchIndex(i + ivec3(1, 0, 0));
		float c = fetchIndex(i + ivec3(0, 0, 1));
		float d = fetchIndex(i + ivec3(1, 0, 1));
		return mix(mix(a, b, f.x), mix(c, d, f.x), f.z);
	}
	float a = fetchIndex(i);
	float b = fetchIndex(i + ivec3(1, 0, 0));
	float c = fetchIndex(i + ivec3(0, 1, 0));
	float d = fetchIndex(i + ivec3(1, 1, 0));
	return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

void main() {
	float value = samplePlane(vIndex + u_shift);
	float span = u_clim.y - u_clim.x;
	float gray = span != 0.0 ? clamp((value - u_clim.x) / span, 0.0, 1.0) : 0.0;
	gl_FragColor = vec4(vec3(gray), 1.0);
}
`;

function clampLevel(volume, level) {
	if (!isFinite(level)) return defaultLevel(volume);
	if (level < volume.min) return volume.min;
	if (level > volume.max) return volume.max;
	return level;
}

function formatLevel(level) {
	if (!isFinite(level)) return '';
	return (Math.round(level * 100) / 100).toFixed(2);
}

function formatLimit(level) {
	if (!isFinite(level)) return '';
	const abs = Math.abs(level);
	if (abs === 0) return '0.00';
	if (abs >= 0.0001) return level.toFixed(4);
	return level.toExponential(2);
}

function solidColorTexture(hex) {
	const color = new THREE.Color(hex);
	const r = Math.round(color.r * 255);
	const g = Math.round(color.g * 255);
	const b = Math.round(color.b * 255);
	const data = new Uint8Array([r, g, b, 255, r, g, b, 255]);
	const texture = new THREE.DataTexture(data, 2, 1, THREE.RGBAFormat);
	texture.magFilter = THREE.NearestFilter;
	texture.minFilter = THREE.NearestFilter;
	texture.wrapS = THREE.ClampToEdgeWrapping;
	texture.wrapT = THREE.ClampToEdgeWrapping;
	texture.needsUpdate = true;
	return texture;
}

// Keep in sync with isoWorker.js. Used only when the bundler cannot emit a worker.
const BLOB_WORKER_RUNTIME = [
	'var volumes={};',
	'var latest={};',
	'var scheduled=false;',
	'self.onmessage=function(event){',
	'var message=event.data;if(!message)return;',
	'if(message.type==="volume"){volumes[message.slot]=message;return;}',
	'if(message.type==="clear"){volumes[message.slot]=null;latest[message.slot]=null;return;}',
	'if(message.type==="remove"){delete volumes[message.slot];delete latest[message.slot];return;}',
	'if(message.type==="extract"){latest[message.slot]=message;',
	'if(!scheduled){scheduled=true;setTimeout(run,0);}}};',
	'function slotIds(){var seen={};var a=Object.keys(volumes);var b=Object.keys(latest);',
	'for(var i=0;i<a.length;i++)seen[a[i]]=true;for(var j=0;j<b.length;j++)seen[b[j]]=true;return Object.keys(seen);}',
	'function run(){scheduled=false;var slots=slotIds();',
	'for(var s=0;s<slots.length;s++){var slot=slots[s];var job=latest[slot];if(!job)continue;',
	'latest[slot]=null;var volume=volumes[slot];',
	'if(!volume){self.postMessage({type:"error",slot:slot,requestId:job.requestId,message:"No volume loaded"});continue;}',
	'try{var mesh=extractIsosurface(volume,job.level,job.stride);',
	'self.postMessage({type:"mesh",slot:slot,requestId:job.requestId,positions:mesh.positions,normals:mesh.normals,indices:mesh.indices},',
	'[mesh.positions.buffer,mesh.normals.buffer,mesh.indices.buffer]);}',
	'catch(error){self.postMessage({type:"error",slot:slot,requestId:job.requestId,message:error&&error.message?error.message:String(error)});}}}'
].join('');
