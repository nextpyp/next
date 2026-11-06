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

// How many voxels the view is framed to. The map's own width is not used,
// so a larger grid stays larger and one voxel stays the same size on screen.
const FIELD_VOXELS = 192;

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
	#selected = null;
	#style = {};
	#box = {};
	#boxOn = {};
	#colormapName = 'viridis';
	#floatLinear = false;
	#worker = null;
	#workerUrl = null;
	#useMainThread = false;
	#mainScheduled = false;
	#workerFailed = false;

	#volumes = {};
	#headerVoxel = {};
	#pixelInput = {};
	#dimsFact = {};
	#densityFact = {};
	#bounds = {};
	#isoMesh = {};
	#isoMat = {};
	#anchor = {};
	#mipMesh = {};
	#planes = {};
	#planeOn = { x: true, y: true, z: true };
	#planeInterp = 1;
	#planeOpacity = 1;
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
	#previewToken = {};
	#meshEpoch = {};
	#meshed = {};
	#appliedRequest = {};
	#requestEpoch = new Map();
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
	#resetButton = null;
	#lightRow = null;
	#context = null;
	#surfacePanel = null;
	#sectionHeight = 0;
	#measuring = false;
	#sectionObserver = null;
	#raycaster = null;
	#colormaps = {};
	#hemi = null;
	#headlight = null;
	#shadeInputs = {};
	#shadeReadouts = {};
	#visible = {};
	#eye = {};
	#live = {};
	#colorTex = {};
	#opacity = {};
	#opacityInput = null;
	#opacityReadout = null;
	#outline = {};
	#outlineMat = {};
	#silhouettes = false;
	#silhouettePx = 1.5;
	#silhouetteRow = null;
	#silhouetteReadout = null;
	#clipOn = false;
	#clipDepth = 0;
	#clipPosition = 0;
	#clipSpan = 0;
	#clipSized = false;
	#clipNear = null;
	#clipFar = null;
	#clipPlanes = null;
	#clipEmpty = [];
	#clipDepthInput = null;
	#clipPosInput = null;
	#clipDepthReadout = null;
	#clipPosReadout = null;
	#clipDir = new THREE.Vector3();
	#clipPoint = new THREE.Vector3();
	#viewOffset = new THREE.Vector3();
	#viewLocked = false;
	#lightDir = new THREE.Vector3(0.4, 0.2, 1);
	#lightTarget = new THREE.Vector3();
	#hemiDir = new THREE.Vector3(0, 1, 0);
	#sceneBox = new THREE.Box3();
	#sceneSize = new THREE.Vector3();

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
		// Opaque white, same as the page. A clear of transparent black makes a
		// lowered opacity blend toward black, so the surface only gets darker.
		renderer.setClearColor(0xffffff, 1);
		renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1));
		renderer.setSize(Math.max(size, 1), Math.max(size, 1));
		this.#clipNear = new THREE.Plane();
		this.#clipFar = new THREE.Plane();
		this.#clipPlanes = [this.#clipNear, this.#clipFar];
		renderer.clippingPlanes = this.#clipEmpty;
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
		renderer.domElement.addEventListener('pointerdown', (event) => {
			const picked = this.#pickSlot(event);
			if (picked == null) return;
			this.#selectSlot(picked);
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
		volume.fileBytes = data && data.byteLength ? data.byteLength : 0;
		this.#headerVoxel[slot] = { x: volume.voxelX, y: volume.voxelY, z: volume.voxelZ };
		this.#bounds[slot] = volumeBounds(volume);
		this.#placeAnchor(slot, volume);
		this.#box[slot] = this.#makeBox(slot, volume);
		this.#anchor[slot].add(this.#box[slot]);
		this.#mipMesh[slot] = this.#makeMip(slot, volume);
		this.#anchor[slot].add(this.#mipMesh[slot]);
		const density = this.#mipMesh[slot].userData.mipMaterial.uniforms.u_data.value;
		this.#planes[slot] = this.#makePlanes(slot, volume, density);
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
		this.#live[slot] = false;
		this.#syncMaterials();
		this.#request(slot, level, 1);
		this.#fit(false);
		this.#syncClipRange();
		this.#applyLayout();
	}

	/** @param {number} slot */
	clearMap(slot) {
		if (this.#order.indexOf(slot) < 0) return;
		this.#dropSlot(slot);
		if (this.#renderer) {
			this.#syncMaterials();
			this.#fit(false);
			this.#syncClipRange();
			this.#applyLayout();
		}
	}

	#dropSlot(slot) {
		clearTimeout(this.#timers[slot]);
		clearTimeout(this.#refineTimer[slot]);
		this.#previewToken[slot] = 0;
		this.#meshEpoch[slot] = (this.#meshEpoch[slot] || 0) + 1;
		this.#meshed[slot] = false;
		this.#volumes[slot] = null;
		this.#headerVoxel[slot] = null;
		this.#bounds[slot] = null;
		if (this.#pixelInput[slot]) {
			this.#pixelInput[slot].value = '';
			this.#pixelInput[slot].disabled = true;
		}
		if (this.#dimsFact[slot]) this.#dimsFact[slot].textContent = '';
		if (this.#densityFact[slot]) this.#densityFact[slot].textContent = '';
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
		this.#disposeBox(slot);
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
		this.#opacity[slot] = 1;
		this.#style[slot] = 'iso';
		this.#boxOn[slot] = false;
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
		mesh.userData.slot = slot;
		mesh.visible = false;
		mesh.frustumCulled = true;
		const outlineMat = new THREE.ShaderMaterial({
			uniforms: {
				uPixel: { value: this.#silhouettePx },
				uResolution: { value: new THREE.Vector2(1, 1) }
			},
			vertexShader: OUTLINE_VERTEX,
			fragmentShader: OUTLINE_FRAGMENT,
			side: THREE.BackSide,
			depthWrite: false,
			clipping: true
		});
		const outline = new THREE.Mesh(mesh.geometry, outlineMat);
		outline.visible = false;
		outline.frustumCulled = false;
		outline.renderOrder = 1;
		const anchor = new THREE.Group();
		anchor.add(mesh);
		anchor.add(outline);
		this.#outline[slot] = outline;
		this.#outlineMat[slot] = outlineMat;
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
		if (this.#outlineMat[slot]) {
			this.#outlineMat[slot].dispose();
			this.#outlineMat[slot] = null;
			this.#outline[slot] = null;
		}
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
		if (this.#selected === slot) this.#selectSlot(this.#order.length ? this.#order[0] : null);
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
			if (this.#outlineMat[slot]) this.#outlineMat[slot].dispose();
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
		if (this.#sectionObserver) {
			this.#sectionObserver.disconnect();
			this.#sectionObserver = null;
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
		this.#requestEpoch.set(requestId, this.#meshEpoch[slot] || 0);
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
		this.#requestEpoch.delete(requestId);
		if (this.#pending[slot] !== requestId) return;
		console.error('Isosurface failed', message);
	}

	#applyMesh(slot, requestId, mesh) {
		this.#strideOf.delete(requestId);
		const epoch = this.#requestEpoch.get(requestId);
		this.#requestEpoch.delete(requestId);
		if (!this.#alive || !this.#volumes[slot] || !this.#isoMesh[slot]) return;
		if (epoch !== (this.#meshEpoch[slot] || 0)) return;
		if (this.#dragging[slot]) return;
		if (requestId < (this.#appliedRequest[slot] || 0)) return;
		this.#appliedRequest[slot] = requestId;
		const geometry = new THREE.BufferGeometry();
		if (mesh.indices && mesh.indices.length > 0) {
			geometry.setAttribute('position', new THREE.BufferAttribute(mesh.positions, 3));
			geometry.setAttribute('normal', new THREE.BufferAttribute(mesh.normals, 3));
			geometry.setIndex(new THREE.BufferAttribute(mesh.indices, 1));
			geometry.computeBoundingSphere();
			this.#ready[slot] = true;
			this.#meshed[slot] = true;
		} else {
			this.#ready[slot] = false;
		}
		const old = this.#isoMesh[slot].geometry;
		this.#isoMesh[slot].geometry = geometry;
		if (this.#outline[slot]) this.#outline[slot].geometry = geometry;
		old.dispose();
		// A finished mesh is the surface. Keep it on screen while the slider moves
		// so the drag does not swap in the ray-marched preview.
		this.#live[slot] = false;
		this.#syncVolumeStyle(slot);
		this.#needsRender = true;
	}

	#schedule(slot, level) {
		this.#previewToken[slot] = 0;
		clearTimeout(this.#timers[slot]);
		this.#timers[slot] = setTimeout(() => {
			if (!this.#volumes[slot]) return;
			this.#request(slot, level, 1);
		}, 0);
	}

	#draw() {
		if (!this.#renderer || this.#size < 2) return;
		this.#updateClipPlanes();
		this.#syncLiveLights();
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
			this.#setOutlinePixels(width, height);
			this.#showSlot(0);
			this.#renderer.render(this.#scene, this.#camera);
		}
	}

	#renderViewport(slot, x, y, width, height) {
		this.#camera.aspect = width / Math.max(height, 1);
		this.#camera.updateProjectionMatrix();
		this.#renderer.setViewport(x, y, width, height);
		this.#renderer.setScissor(x, y, width, height);
		this.#setOutlinePixels(width, height);
		this.#showSlot(slot);
		this.#renderer.render(this.#scene, this.#camera);
	}

	#styleOf(slot) {
		const style = this.#style[slot] || 'iso';
		return style === 'planes' ? 'planes' : 'iso';
	}

	/** @param {number} slot 0 shows every loaded map */
	#showSlot(slot) {
		this.#each((s) => {
			const on = (slot === 0 ? !!this.#volumes[s] : s === slot) && this.#visible[s];
			const style = this.#styleOf(s);
			const live = style === 'iso' && this.#live[s];
			const showMesh = on && style === 'iso' && this.#ready[s] && !live;
			const solid = this.#opacityOf(s) >= 0.999;
			if (this.#isoMesh[s]) this.#isoMesh[s].visible = showMesh;
			if (this.#outline[s]) this.#outline[s].visible = showMesh && this.#silhouettes && solid;
			if (this.#mipMesh[s]) this.#mipMesh[s].visible = on && live;
			if (this.#box[s]) this.#box[s].visible = on && !!this.#boxOn[s];
			const planes = this.#planes[s];
			if (planes) {
				const planesMode = style === 'planes';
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

	#opacityOf(slot) {
		const value = this.#opacity[slot];
		return value == null || !isFinite(value) ? 1 : value;
	}

	#applyMaterialState(overlay) {
		this.#each((slot) => {
			const material = this.#isoMat[slot];
			if (!material) return;
			const opacity = this.#opacityOf(slot);
			const transparent = opacity < 0.999;
			material.transparent = transparent;
			material.opacity = opacity;
			material.depthWrite = !transparent;
			material.polygonOffset = transparent;
			material.polygonOffsetFactor = transparent ? -1 : 0;
			material.polygonOffsetUnits = transparent ? -1 : 0;
			material.needsUpdate = true;
			const mip = this.#mipMesh[slot];
			if (!mip) return;
			const mipMaterial = mip.userData.mipMaterial || mip.material;
			mipMaterial.transparent = false;
			mipMaterial.depthWrite = true;
			mipMaterial.blending = THREE.NormalBlending;
			mipMaterial.opacity = 1;
			mipMaterial.needsUpdate = true;
			const live = mip.userData.isoMaterial;
			if (live) {
				live.transparent = transparent;
				live.opacity = opacity;
				live.depthWrite = !transparent;
				if (live.uniforms && live.uniforms.u_opacity) live.uniforms.u_opacity.value = opacity;
				live.needsUpdate = true;
			}
		});
		this.#each((slot) => {
			const slidersOff = this.#styleOf(slot) !== 'iso';
			if (this.#hist[slot]) this.#hist[slot].classList.toggle('is-disabled', slidersOff);
			if (this.#number[slot]) this.#number[slot].disabled = slidersOff;
		});
	}

	#makeMip(slot, volume) {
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
			vertexShader: clipVertex(shader.vertexShader),
			fragmentShader: clipVolumeFragment(shader.fragmentShader),
			side: THREE.BackSide,
			clipping: true
		});
		const shine = this.#isoMat[slot] ? this.#isoMat[slot].shininess : SHADE_DEFAULTS.shine;
		const specular = this.#isoMat[slot] ? this.#isoMat[slot].specular.r : SHADE_DEFAULTS.specular;
		const isoMaterial = new THREE.ShaderMaterial({
			uniforms: {
				u_data: { value: texture },
				u_size: { value: new THREE.Vector3(volume.nx, volume.ny, volume.nz) },
				u_threshold: { value: 0 },
				u_color: { value: new THREE.Color(0xffffff) },
				u_opacity: { value: this.#opacityOf(slot) },
				u_voxel: { value: new THREE.Vector3(volume.voxelX, volume.voxelY, volume.voxelZ) },
				u_lightDir: { value: this.#lightDir.clone() },
				u_lightColor: { value: new THREE.Color(0xffffff) },
				u_light: { value: this.#headlight ? this.#headlight.intensity : SHADE_DEFAULTS.light },
				u_hemiDir: { value: this.#hemiDir.clone() },
				u_sky: { value: new THREE.Color(0xffffff) },
				u_ground: { value: new THREE.Color(0x4a5560) },
				u_fill: { value: this.#hemi ? this.#hemi.intensity : SHADE_DEFAULTS.fill },
				u_shininess: { value: shine },
				u_specular: { value: specular },
				u_silhouette: { value: this.#silhouettes ? 1 : 0 },
				u_outlinePx: { value: this.#silhouettePx }
			},
			vertexShader: LIVE_ISO_VERTEX,
			fragmentShader: LIVE_ISO_FRAGMENT,
			side: THREE.BackSide,
			extensions: { fragDepth: true },
			clipping: true
		});
		const geometry = new THREE.BoxGeometry(volume.nx, volume.ny, volume.nz);
		geometry.translate(volume.nx / 2 - 0.5, volume.ny / 2 - 0.5, volume.nz / 2 - 0.5);
		const mesh = new THREE.Mesh(geometry, material);
		mesh.userData.slot = slot;
		mesh.userData.mipMaterial = material;
		mesh.userData.isoMaterial = isoMaterial;
		mesh.scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
		mesh.position.set(volume.originX, volume.originY, volume.originZ);
		mesh.visible = false;
		return mesh;
	}

	#makeBox(slot, volume) {
		const geometry = new THREE.BoxGeometry(volume.nx, volume.ny, volume.nz);
		geometry.translate(volume.nx / 2 - 0.5, volume.ny / 2 - 0.5, volume.nz / 2 - 0.5);
		const edges = new THREE.EdgesGeometry(geometry);
		geometry.dispose();
		const color = this.#isoMat[slot] ? this.#isoMat[slot].color : new THREE.Color(this.#colorFor(slot));
		const lines = new THREE.LineSegments(edges, new THREE.LineBasicMaterial({ color: color }));
		lines.userData.slot = slot;
		lines.scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
		lines.position.set(volume.originX, volume.originY, volume.originZ);
		lines.visible = false;
		return lines;
	}

	#disposeBox(slot) {
		const box = this.#box[slot];
		if (!box) return;
		if (box.parent) box.parent.remove(box);
		box.geometry.dispose();
		box.material.dispose();
		this.#box[slot] = null;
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

	#makePlanes(slot, volume, texture) {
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
					u_axis: { value: axis === 'x' ? 0 : axis === 'y' ? 1 : 2 },
					u_opacity: { value: this.#planeOpacity }
				},
				vertexShader: PLANE_VERTEX,
				fragmentShader: PLANE_FRAGMENT,
				side: THREE.DoubleSide,
				transparent: this.#planeOpacity < 0.999,
				opacity: this.#planeOpacity,
				depthWrite: this.#planeOpacity >= 0.999,
				clipping: true,
				polygonOffset: true,
				polygonOffsetFactor: i + 1,
				polygonOffsetUnits: 1
			});
			const mesh = new THREE.Mesh(orthoPlaneGeometry(volume, geometryAxis[axis]), material);
			mesh.userData.slot = slot;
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

	#meanVoxel() {
		let sum = 0;
		let count = 0;
		this.#each((slot) => {
			const volume = this.#volumes[slot];
			if (!volume) return;
			sum += (volume.voxelX + volume.voxelY + volume.voxelZ) / 3;
			count += 1;
		});
		return count > 0 ? sum / count : 1;
	}

	/**
	 * @param {boolean} frame reset the viewing direction; the magnification never follows the map size
	 */
	#fit(frame) {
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
		const dist = (FIELD_VOXELS * this.#meanVoxel() * 0.5) / Math.sin(fov / 2) * 1.2;
		if (frame === true || !this.#viewLocked) {
			this.#viewOffset.set(-1, -1, 1);
		} else {
			this.#viewOffset.subVectors(this.#camera.position, this.#controls.target);
			if (this.#viewOffset.lengthSq() < 1e-8) this.#viewOffset.set(-1, -1, 1);
		}
		this.#viewOffset.normalize();
		this.#camera.up.set(0, 0, 1);
		this.#camera.position.copy(center).addScaledVector(this.#viewOffset, dist);
		this.#camera.near = Math.max(dist / 1000, 1e-4);
		this.#camera.far = Math.max(dist + radius, dist) * 4;
		this.#camera.lookAt(center);
		this.#camera.updateProjectionMatrix();
		this.#controls.target.copy(center);
		this.#controls.update();
		this.#viewLocked = true;
		this.#needsRender = true;
	}

	#buildControls(controlsHost) {
		const panel = document.createElement('div');
		panel.className = 'iso-controls';

		const context = document.createElement('div');
		context.className = 'iso-context';
		const sectionTitle = (text, extra, tag) => {
			const row = document.createElement(tag || 'div');
			row.className = 'iso-section-title';
			const name = document.createElement('span');
			name.textContent = text;
			row.appendChild(name);
			if (extra) row.appendChild(extra);
			return row;
		};
		const surface = document.createElement('details');
		surface.className = 'iso-context-surface';
		const lights = this.#buildLightRow();
		this.#lightRow = lights;
		const reset = document.createElement('button');
		reset.type = 'button';
		reset.className = 'iso-reset';
		reset.textContent = 'Reset';
		reset.title = 'Restore the camera and shading';
		reset.addEventListener('click', (event) => {
			event.preventDefault();
			event.stopPropagation();
			this.#resetScene();
		});
		this.#resetButton = reset;
		surface.appendChild(sectionTitle('Isosurface', reset, 'summary'));
		surface.appendChild(this.#buildOpacitySlider());
		surface.appendChild(this.#buildSilhouetteToggle());
		surface.appendChild(lights);
		const planes = document.createElement('details');
		planes.className = 'iso-context-planes';
		const planeReset = document.createElement('button');
		planeReset.type = 'button';
		planeReset.className = 'iso-reset';
		planeReset.textContent = 'Reset';
		planeReset.title = 'Center the planes';
		planeReset.addEventListener('click', (event) => {
			event.preventDefault();
			event.stopPropagation();
			this.#planeTouched.x = false;
			this.#planeTouched.y = false;
			this.#planeTouched.z = false;
			this.#syncPlaneControls();
			this.#needsRender = true;
		});
		planes.appendChild(sectionTitle('Orthoplanes', planeReset, 'summary'));
		planes.appendChild(this.#buildPlaneToggles());
		this.#planePanel = planes;
		this.#surfacePanel = surface;
		this.#bindSectionFold(surface, planes);
		this.#bindSectionFold(planes, surface);
		context.appendChild(surface);
		context.appendChild(planes);
		this.#context = context;
		this.#syncContext();
		const cards = document.createElement('div');
		cards.className = 'iso-cards';
		this.#cards = cards;
		const add = document.createElement('button');
		add.type = 'button';
		add.className = 'iso-add';
		add.textContent = 'Add map';
		add.addEventListener('click', () => {
			if (this.#onAddMap) this.#onAddMap();
		});
		const clipBox = document.createElement('div');
		clipBox.className = 'iso-box-panel';
		clipBox.appendChild(this.#buildClipRow());
		const optionsBox = document.createElement('div');
		optionsBox.className = 'iso-box-panel';
		optionsBox.appendChild(context);
		const mapsBox = document.createElement('div');
		mapsBox.className = 'iso-box-panel';
		mapsBox.appendChild(cards);
		mapsBox.appendChild(add);
		panel.appendChild(optionsBox);
		panel.appendChild(mapsBox);
		panel.appendChild(clipBox);
		controlsHost.appendChild(panel);
		this.#panel = panel;
		if (typeof ResizeObserver !== 'undefined') {
			this.#sectionObserver = new ResizeObserver(() => this.#measureSectionHeight());
			this.#sectionObserver.observe(context);
		}
		this.#measureSectionHeight();
	}

	/** Opening or closing one style section does the same to the other. */
	#bindSectionFold(source, other) {
		source.addEventListener('toggle', () => {
			if (this.#measuring) return;
			if (other.open !== source.open) other.open = source.open;
			this.#applySectionHeight();
		});
	}

	/** Size both open sections to the taller one so switching maps does not jump. */
	#measureSectionHeight() {
		const surface = this.#surfacePanel;
		const planes = this.#planePanel;
		const context = this.#context;
		if (!surface || !planes || !context || this.#measuring) return;
		const width = context.clientWidth;
		if (width < 1) return;
		this.#measuring = true;
		const measure = (el) => {
			const hidden = el.hidden;
			const open = el.open;
			const minHeight = el.style.minHeight;
			el.hidden = false;
			el.open = true;
			el.style.position = 'absolute';
			el.style.visibility = 'hidden';
			el.style.minHeight = '0px';
			el.style.width = width + 'px';
			const height = el.offsetHeight;
			el.style.position = '';
			el.style.visibility = '';
			el.style.width = '';
			el.style.minHeight = minHeight;
			el.hidden = hidden;
			el.open = open;
			return height;
		};
		let height = 0;
		try {
			height = Math.ceil(Math.max(measure(surface), measure(planes)));
		} finally {
			this.#measuring = false;
		}
		if (height > 0) this.#sectionHeight = height;
		this.#applySectionHeight();
	}

	#applySectionHeight() {
		const px = this.#sectionHeight > 0 ? this.#sectionHeight + 'px' : '';
		const panels = [this.#surfacePanel, this.#planePanel];
		for (let i = 0; i < panels.length; i++) {
			const el = panels[i];
			if (!el) continue;
			el.style.minHeight = el.open ? px : '';
		}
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
		const transparency = document.createElement('label');
		transparency.className = 'iso-plane-opacity';
		transparency.title = 'Plane transparency';
		const transparencyName = document.createElement('span');
		transparencyName.textContent = 'Transparency';
		const transparencyInput = document.createElement('input');
		transparencyInput.type = 'range';
		transparencyInput.min = '0';
		transparencyInput.max = '1';
		transparencyInput.step = '0.01';
		transparencyInput.value = String(1 - this.#planeOpacity);
		const transparencyReadout = document.createElement('span');
		transparencyReadout.className = 'iso-opacity-readout';
		transparencyReadout.textContent = formatTransparency(1 - this.#planeOpacity);
		transparencyInput.addEventListener('input', () => {
			this.#planeOpacity = 1 - Number(transparencyInput.value);
			transparencyReadout.textContent = formatTransparency(Number(transparencyInput.value));
			this.#applyPlaneStyle();
		});
		transparency.appendChild(transparencyName);
		transparency.appendChild(transparencyInput);
		transparency.appendChild(transparencyReadout);
		const top = document.createElement('div');
		top.className = 'iso-plane-top';
		top.appendChild(filter);
		top.appendChild(transparency);
		row.appendChild(top);
		const axes = ['x', 'y', 'z'];
		for (let i = 0; i < axes.length; i++) {
			const axis = axes[i];
			const line = document.createElement('div');
			line.className = 'iso-plane-row';
			line.classList.toggle('is-off', !this.#planeOn[axis]);
			const toggle = this.#toggleButton(axis.toUpperCase(), this.#planeOn[axis], 'Show the ' + axis.toUpperCase() + ' plane', (on) => {
				this.#planeOn[axis] = on;
				line.classList.toggle('is-off', !on);
				slider.disabled = !on || this.#axisCount(axis) < 1;
				this.#needsRender = true;
			});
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
			line.appendChild(toggle);
			line.appendChild(slider);
			line.appendChild(readout);
			row.appendChild(line);
			this.#planeSlider[axis] = slider;
			this.#planeReadout[axis] = readout;
		}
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

	#applyPlaneStyle() {
		const opacity = this.#planeOpacity;
		const transparent = opacity < 0.999;
		this.#each((slot) => {
			const planes = this.#planes[slot];
			if (!planes) return;
			const axes = ['x', 'y', 'z'];
			for (let i = 0; i < axes.length; i++) {
				const mesh = planes[axes[i]];
				if (!mesh || !mesh.material.uniforms) continue;
				const uniforms = mesh.material.uniforms;
				if (uniforms.u_opacity) uniforms.u_opacity.value = opacity;
				mesh.material.transparent = transparent;
				mesh.material.opacity = opacity;
				mesh.material.depthWrite = !transparent;
				mesh.material.needsUpdate = true;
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

	#pickSlot(event) {
		if (!this.#renderer || !this.#camera) return null;
		const rect = this.#renderer.domElement.getBoundingClientRect();
		const px = event.clientX - rect.left;
		const py = event.clientY - rect.top;
		const shown = this.#shownIds();
		if (this.#separate && shown.length > 1) {
			const width = Math.max(this.#size, 1);
			const height = Math.max(this.#viewHeight(), 1);
			const cols = 2;
			const rows = Math.ceil(shown.length / cols);
			const col = Math.floor(px / (width / cols));
			const row = Math.floor(py / (height / rows));
			if (col < 0 || row < 0 || col >= cols || row >= rows) return null;
			const index = row * cols + col;
			return index < shown.length ? shown[index] : null;
		}
		if (!this.#raycaster) this.#raycaster = new THREE.Raycaster();
		this.#raycaster.params.Line.threshold = 6;
		const x = (px / Math.max(rect.width, 1)) * 2 - 1;
		const y = -(py / Math.max(rect.height, 1)) * 2 + 1;
		this.#raycaster.setFromCamera(new THREE.Vector2(x, y), this.#camera);
		const objects = [];
		this.#each((slot) => {
			if (!this.#volumes[slot] || !this.#visible[slot]) return;
			if (this.#box[slot] && this.#box[slot].visible) objects.push(this.#box[slot]);
			if (this.#isoMesh[slot] && this.#isoMesh[slot].visible) objects.push(this.#isoMesh[slot]);
			if (this.#mipMesh[slot] && this.#mipMesh[slot].visible) objects.push(this.#mipMesh[slot]);
			const planes = this.#planes[slot];
			if (!planes) return;
			if (planes.x.visible) objects.push(planes.x);
			if (planes.y.visible) objects.push(planes.y);
			if (planes.z.visible) objects.push(planes.z);
		});
		const hits = this.#raycaster.intersectObjects(objects, false);
		for (let i = 0; i < hits.length; i++) {
			const id = hits[i].object.userData.slot;
			if (id != null) return id;
		}
		return null;
	}

	#selectSlot(slot) {
		this.#selected = slot;
		this.#each((id) => {
			const row = this.#rows[id];
			if (row) row.classList.toggle('is-selected', id === slot);
		});
		this.#syncContext();
	}

	/** Show the style controls for the selected map at the top. */
	#syncContext() {
		const style = this.#selected == null ? null : this.#styleOf(this.#selected);
		if (this.#context) {
			this.#context.hidden = style == null;
			const box = this.#context.parentElement;
			if (box) box.hidden = style == null;
		}
		this.#measureSectionHeight();
		if (this.#surfacePanel) this.#surfacePanel.hidden = style !== 'iso';
		if (this.#planePanel) this.#planePanel.hidden = style !== 'planes';
		if (this.#opacityInput) {
			const slot = this.#selected;
			this.#opacityInput.disabled = slot == null;
			if (slot != null) {
				const transparency = 1 - this.#opacityOf(slot);
				this.#opacityInput.value = String(transparency);
				if (this.#opacityReadout) this.#opacityReadout.textContent = formatTransparency(transparency);
			}
		}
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
			const readout = document.createElement('span');
			readout.className = 'iso-opacity-readout';
			readout.textContent = formatShade(SHADE_DEFAULTS[key], step);
			input.addEventListener('input', () => {
				this.#applyShade(key, Number(input.value));
				readout.textContent = formatShade(Number(input.value), step);
				this.#needsRender = true;
			});
			wrap.appendChild(name);
			wrap.appendChild(input);
			wrap.appendChild(readout);
			row.appendChild(wrap);
			this.#shadeInputs[key] = input;
			this.#shadeReadouts[key] = readout;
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
				const live = this.#liveMaterial(slot);
				if (live) live.uniforms.u_shininess.value = value;
			});
		} else if (key === 'specular') {
			this.#each((slot) => {
				if (this.#isoMat[slot]) this.#isoMat[slot].specular.setRGB(value, value, value);
				const live = this.#liveMaterial(slot);
				if (live) live.uniforms.u_specular.value = value;
			});
		}
	}

	#liveMaterial(slot) {
		const mesh = this.#mipMesh[slot];
		return mesh ? mesh.userData.isoMaterial : null;
	}

	#toggleButton(label, pressed, title, onChange) {
		const wrap = document.createElement('span');
		wrap.className = 'iso-toggle';
		const button = document.createElement('button');
		button.type = 'button';
		button.className = 'iso-switch';
		button.title = title;
		button.setAttribute('aria-label', title);
		const paint = (on) => {
			button.setAttribute('aria-pressed', on ? 'true' : 'false');
			button.classList.toggle('is-on', !!on);
		};
		paint(pressed);
		const flip = () => {
			const on = button.getAttribute('aria-pressed') !== 'true';
			paint(on);
			onChange(on);
		};
		button.addEventListener('click', flip);
		wrap.appendChild(button);
		if (label) {
			const name = document.createElement('span');
			name.textContent = label;
			name.addEventListener('click', flip);
			wrap.appendChild(name);
		}
		return wrap;
	}

	#buildClipRow() {
		const row = document.createElement('div');
		row.className = 'iso-clip';

		const title = document.createElement('div');
		title.className = 'iso-section-title';
		const clipName = document.createElement('span');
		clipName.textContent = 'Clip';
		const toggle = this.#toggleButton('', this.#clipOn, 'Show a slab perpendicular to the view', (on) => {
			this.#clipOn = on;
			this.#syncClipRange();
			this.#needsRender = true;
		});
		toggle.classList.add('iso-clip-toggle');
		title.appendChild(clipName);
		title.appendChild(toggle);
		row.appendChild(title);

		const depth = this.#clipSlider('Depth', 'Thickness of the slab kept in view');
		const position = this.#clipSlider('Position', 'Slide the slab along the view');
		row.appendChild(depth.line);
		row.appendChild(position.line);
		this.#clipDepthInput = depth.input;
		this.#clipPosInput = position.input;
		this.#clipDepthReadout = depth.readout;
		this.#clipPosReadout = position.readout;
		depth.input.addEventListener('input', () => {
			this.#clipDepth = Number(depth.input.value);
			this.#paintClipReadouts();
			this.#needsRender = true;
		});
		position.input.addEventListener('input', () => {
			this.#clipPosition = Number(position.input.value);
			this.#paintClipReadouts();
			this.#needsRender = true;
		});
		this.#syncClipRange();
		return row;
	}

	#clipSlider(label, title) {
		const line = document.createElement('div');
		line.className = 'iso-clip-line';
		line.title = title;
		const name = document.createElement('span');
		name.textContent = label;
		const input = document.createElement('input');
		input.type = 'range';
		input.min = '0';
		input.max = '1';
		input.step = '0.01';
		input.value = '0';
		input.disabled = true;
		const readout = document.createElement('span');
		readout.className = 'iso-clip-readout';
		readout.textContent = '0';
		line.appendChild(name);
		line.appendChild(input);
		line.appendChild(readout);
		return { line: line, input: input, readout: readout };
	}

	#buildOpacitySlider() {
		const wrap = document.createElement('label');
		wrap.className = 'iso-surface-opacity';
		wrap.title = 'Surface transparency';
		const name = document.createElement('span');
		name.textContent = 'Transparency';
		const input = document.createElement('input');
		input.type = 'range';
		input.min = '0';
		input.max = '1';
		input.step = '0.01';
		input.value = '0';
		const readout = document.createElement('span');
		readout.className = 'iso-opacity-readout';
		readout.textContent = '0%';
		input.addEventListener('input', () => {
			const slot = this.#selected;
			if (slot == null) return;
			this.#opacity[slot] = 1 - Number(input.value);
			readout.textContent = formatTransparency(Number(input.value));
			this.#syncMaterials();
			if (this.#live[slot]) this.#syncVolumeStyle(slot);
			this.#needsRender = true;
		});
		wrap.appendChild(name);
		wrap.appendChild(input);
		wrap.appendChild(readout);
		this.#opacityInput = input;
		this.#opacityReadout = readout;
		return wrap;
	}

	#buildSilhouetteToggle() {
		const row = document.createElement('div');
		row.className = 'iso-silhouette';

		const label = this.#toggleButton('Silhouettes', this.#silhouettes, 'Draw a dark outline around each surface', (on) => {
			this.#silhouettes = on;
			this.#syncMaterials();
			this.#each((slot) => {
				if (this.#live[slot]) this.#syncVolumeStyle(slot);
			});
			this.#needsRender = true;
		});

		const thickness = document.createElement('input');
		thickness.type = 'range';
		thickness.min = '0.5';
		thickness.max = '8';
		thickness.step = '0.5';
		thickness.value = String(this.#silhouettePx);
		thickness.title = 'Outline thickness in pixels';
		const readout = document.createElement('span');
		readout.className = 'iso-silhouette-readout';
		readout.textContent = String(this.#silhouettePx);
		thickness.addEventListener('input', () => {
			this.#setSilhouettePx(Number(thickness.value));
			readout.textContent = thickness.value;
		});
		this.#silhouetteReadout = readout;

		row.appendChild(label);
		row.appendChild(thickness);
		row.appendChild(readout);
		this.#silhouetteRow = row;
		return row;
	}

	#setSilhouettePx(px) {
		const width = px > 0 ? px : 0.5;
		this.#silhouettePx = width;
		this.#each((slot) => {
			const outline = this.#outlineMat[slot];
			if (outline) outline.uniforms.uPixel.value = width;
			const live = this.#liveMaterial(slot);
			if (live && live.uniforms.u_outlinePx) live.uniforms.u_outlinePx.value = width;
		});
		if (this.#silhouetteReadout) this.#silhouetteReadout.textContent = String(width);
		this.#needsRender = true;
	}

	#measureSpan() {
		const box = this.#sceneBox;
		box.makeEmpty();
		let any = false;
		this.#each((slot) => {
			if (!this.#bounds[slot]) return;
			box.union(this.#bounds[slot]);
			any = true;
		});
		if (!any || box.isEmpty()) return { any: false, diameter: 0, radius: 0 };
		const size = box.getSize(this.#sceneSize);
		const diameter = Math.max(size.x, size.y, size.z, 1e-3);
		return { any: true, diameter: diameter, radius: diameter * 0.5 };
	}

	#syncClipRange() {
		const depthInput = this.#clipDepthInput;
		const posInput = this.#clipPosInput;
		if (!depthInput || !posInput) return;
		const span = this.#measureSpan();
		const enabled = this.#clipOn && span.any;
		depthInput.disabled = !enabled;
		posInput.disabled = !enabled;
		if (!span.any) return;
		if (!this.#clipSized) {
			this.#clipDepth = span.diameter * 0.25;
			this.#clipPosition = 0;
			this.#clipSized = true;
		} else if (this.#clipSpan > 0 && Math.abs(this.#clipSpan - span.diameter) > 1e-4) {
			const scale = span.diameter / this.#clipSpan;
			this.#clipDepth *= scale;
			this.#clipPosition *= scale;
		}
		this.#clipSpan = span.diameter;
		const step = Math.max(span.diameter / 200, 1e-4);
		const depth = clampSpan(this.#clipDepth, step, span.diameter);
		const position = clampSpan(this.#clipPosition, -span.radius, span.radius);
		this.#clipDepth = depth;
		this.#clipPosition = position;
		depthInput.min = String(step);
		depthInput.max = String(span.diameter);
		depthInput.step = String(step);
		depthInput.value = String(depth);
		posInput.min = String(-span.radius);
		posInput.max = String(span.radius);
		posInput.step = String(step);
		posInput.value = String(position);
		this.#paintClipReadouts();
	}

	#paintClipReadouts() {
		if (this.#clipDepthReadout) this.#clipDepthReadout.textContent = formatSpan(this.#clipDepth);
		if (this.#clipPosReadout) this.#clipPosReadout.textContent = formatSpan(this.#clipPosition);
	}

	#updateClipPlanes() {
		if (!this.#renderer) return;
		if (!this.#clipOn || !this.#clipSized || !this.#camera || !this.#controls) {
			if (this.#renderer.clippingPlanes !== this.#clipEmpty) this.#renderer.clippingPlanes = this.#clipEmpty;
			return;
		}
		this.#camera.updateMatrixWorld();
		const forward = this.#clipDir;
		this.#camera.getWorldDirection(forward);
		const half = Math.max(this.#clipDepth, 1e-4) * 0.5;
		const target = this.#controls.target;
		// Keep the slab where the view-axis coordinate is within position ± depth/2.
		this.#clipPoint.copy(target).addScaledVector(forward, this.#clipPosition - half);
		this.#clipNear.setFromNormalAndCoplanarPoint(forward, this.#clipPoint);
		forward.negate();
		this.#clipPoint.copy(target).addScaledVector(forward, -(this.#clipPosition + half));
		this.#clipFar.setFromNormalAndCoplanarPoint(forward, this.#clipPoint);
		if (this.#renderer.clippingPlanes !== this.#clipPlanes) this.#renderer.clippingPlanes = this.#clipPlanes;
	}

	#setOutlinePixels(cssW, cssH) {
		if (!this.#renderer) return;
		// CSS pixels, not the drawing buffer. Orbit drops the pixel ratio, and a
		// buffer-sized width would make the outline thicker while the map turns.
		const w = Math.max(cssW, 1);
		const h = Math.max(cssH, 1);
		this.#each((slot) => {
			const material = this.#outlineMat[slot];
			if (material) material.uniforms.uResolution.value.set(w, h);
		});
	}

	/** World-space headlight and hemisphere, matching MeshPhongMaterial. */
	#syncLiveLights() {
		if (!this.#headlight) return;
		this.#headlight.updateMatrixWorld();
		this.#headlight.target.updateMatrixWorld();
		this.#lightDir.setFromMatrixPosition(this.#headlight.matrixWorld);
		this.#lightTarget.setFromMatrixPosition(this.#headlight.target.matrixWorld);
		this.#lightDir.sub(this.#lightTarget);
		if (this.#lightDir.lengthSq() < 1e-8) this.#lightDir.set(0.4, 0.2, 1);
		else this.#lightDir.normalize();
		if (this.#hemi) {
			this.#hemi.updateMatrixWorld();
			this.#hemiDir.setFromMatrixPosition(this.#hemi.matrixWorld);
			if (this.#hemiDir.lengthSq() < 1e-8) this.#hemiDir.set(0, 1, 0);
			else this.#hemiDir.normalize();
		}
		const light = this.#headlight.intensity;
		const fill = this.#hemi ? this.#hemi.intensity : SHADE_DEFAULTS.fill;
		this.#each((slot) => {
			const live = this.#liveMaterial(slot);
			if (!live) return;
			live.uniforms.u_lightDir.value.copy(this.#lightDir);
			live.uniforms.u_hemiDir.value.copy(this.#hemiDir);
			live.uniforms.u_light.value = light;
			live.uniforms.u_fill.value = fill;
		});
	}

	#resetScene() {
		const keys = Object.keys(SHADE_DEFAULTS);
		for (let i = 0; i < keys.length; i++) {
			const key = keys[i];
			const input = this.#shadeInputs[key];
			if (input) input.value = String(SHADE_DEFAULTS[key]);
			if (this.#shadeReadouts[key]) {
				this.#shadeReadouts[key].textContent = formatShade(SHADE_DEFAULTS[key], input ? Number(input.step) : 0.05);
			}
			this.#applyShade(key, SHADE_DEFAULTS[key]);
		}
		this.#fit(true);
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
		close.title = 'Remove this map';
		close.setAttribute('aria-label', 'Remove this map');
		close.innerHTML = '<i class="fas fa-times" aria-hidden="true"></i>';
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
		titleRow.insertBefore(eye, close);
		this.#colorTex[slot] = solidColorTexture(this.#colorFor(slot));

		const color = document.createElement('input');
		color.type = 'color';
		color.value = this.#colorFor(slot);
		color.title = 'Surface color';
		color.addEventListener('input', () => {
			this.#isoMat[slot].color.set(color.value);
			if (this.#box[slot]) this.#box[slot].material.color.copy(this.#isoMat[slot].color);
			this.#paintColorTex(slot, color.value);
			this.#paintMarkerColor(slot);
			if (this.#live[slot]) this.#syncVolumeStyle(slot);
			this.#needsRender = true;
		});

		const pixelLabel = document.createElement('span');
		pixelLabel.className = 'iso-pixel-label';
		pixelLabel.textContent = 'Å/px';
		const pixel = document.createElement('input');
		pixel.type = 'number';
		pixel.className = 'iso-pixel';
		pixel.step = 'any';
		pixel.min = '0';
		pixel.disabled = true;
		pixel.title = 'Pixel size in angstroms. Change it to rescale this map.';
		pixel.addEventListener('change', () => {
			const value = Number(pixel.value);
			const volume = this.#volumes[slot];
			if (!volume || !(value > 0)) {
				if (volume) pixel.value = formatPixel(this.#pixelSizeOf(volume));
				return;
			}
			this.#setPixelSize(slot, value);
		});
		this.#pixelInput[slot] = pixel;

		const levelLabel = document.createElement('span');
		levelLabel.className = 'iso-level-label';
		levelLabel.textContent = 'Level';

		const number = document.createElement('input');
		number.type = 'text';
		number.className = 'iso-level';
		number.inputMode = 'decimal';
		number.spellcheck = false;
		number.title = 'Density value';
		number.addEventListener('change', () => {
			const volume = this.#volumes[slot];
			if (!volume) return;
			const level = clampLevel(volume, Number(number.value));
			this.#setLevels(slot, level, false);
		});

		const style = document.createElement('select');
		style.className = 'iso-style';
		style.title = 'Rendering style for this map';
		style.innerHTML = '<option value="iso">Isosurface</option><option value="planes">Orthoplanes</option>';
		style.value = this.#styleOf(slot);
		style.addEventListener('change', () => {
			this.#style[slot] = style.value;
			if (style.value !== 'iso') {
				this.#live[slot] = false;
				this.#dragging[slot] = false;
			}
			this.#selectSlot(slot);
			this.#syncVolumeStyle(slot);
			this.#syncMaterials();
			this.#needsRender = true;
		});

		const boxToggle = this.#toggleButton('Box', !!this.#boxOn[slot], 'Show this map’s bounding box', (on) => {
			this.#boxOn[slot] = on;
			this.#needsRender = true;
		});
		boxToggle.classList.add('iso-box');

		head.appendChild(style);
		head.appendChild(color);
		head.appendChild(levelLabel);

		const facts = document.createElement('div');
		facts.className = 'iso-map-facts';
		const dims = document.createElement('span');
		dims.className = 'iso-fact';
		const density = document.createElement('span');
		density.className = 'iso-fact';
		this.#dimsFact[slot] = dims;
		this.#densityFact[slot] = density;
		facts.appendChild(pixelLabel);
		facts.appendChild(pixel);
		facts.appendChild(dims);
		facts.appendChild(density);
		head.appendChild(number);
		head.appendChild(boxToggle);

		const canvas = document.createElement('canvas');
		canvas.className = 'iso-hist';
		canvas.title = 'Click to set the density threshold. Drag to adjust it';
		const marker = document.createElement('div');
		marker.className = 'iso-hist-marker';
		marker.style.background = this.#colorFor(slot);
		const wrap = document.createElement('div');
		wrap.className = 'iso-hist-wrap';
		wrap.appendChild(canvas);
		wrap.appendChild(marker);
		// The first click on an unselected map only selects it. Later clicks set
		// the threshold, and a drag keeps adjusting it.
		let histPress = null;
		wrap.addEventListener('pointerdown', (event) => {
			const already = this.#selected === slot;
			this.#selectSlot(slot);
			if (!already || this.#styleOf(slot) !== 'iso' || !this.#volumes[slot]) return;
			histPress = { x: event.clientX, y: event.clientY, moved: false };
			wrap.setPointerCapture(event.pointerId);
		});
		wrap.addEventListener('pointermove', (event) => {
			if (!histPress) return;
			if (!histPress.moved) {
				const dx = event.clientX - histPress.x;
				const dy = event.clientY - histPress.y;
				if (dx * dx + dy * dy < 16) return;
				histPress.moved = true;
				clearTimeout(this.#refineTimer[slot]);
				this.#dragging[slot] = true;
				// Drop a mesh already being built. The drag samples the full
				// volume on the GPU instead of extracting a coarser surface.
				this.#appliedRequest[slot] = ++this.#requestSerial;
				this.#live[slot] = true;
			}
			this.#levelFromPointer(slot, event, true);
		});
		const endDrag = (event) => {
			if (!histPress) return;
			const moved = histPress.moved;
			histPress = null;
			if (!moved) {
				this.#levelFromPointer(slot, event, false);
				return;
			}
			if (!this.#dragging[slot]) return;
			this.#dragging[slot] = false;
			this.#levelFromPointer(slot, event, false);
		};
		wrap.addEventListener('pointerup', endDrag);
		wrap.addEventListener('pointercancel', endDrag);

		row.appendChild(titleRow);
		row.appendChild(head);
		row.appendChild(facts);
		row.appendChild(wrap);
		row.addEventListener('click', () => this.#selectSlot(slot));

		this.#rows[slot] = row;
		this.#hist[slot] = canvas;
		this.#histMarker[slot] = marker;
		this.#syncEye(slot);
		this.#number[slot] = number;
		if (this.#selected == null) this.#selectSlot(slot);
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

	#setLevels(slot, level, preview) {
		const volume = this.#volumes[slot];
		if (!volume) return;
		const clamped = clampLevel(volume, level);
		this.#setLevelUi(slot, clamped);
		if (preview) {
			this.#live[slot] = true;
			this.#syncVolumeStyle(slot);
		} else {
			this.#schedule(slot, clamped);
		}
		this.#needsRender = true;
	}

	#syncVolumeStyle(slot) {
		const mesh = this.#mipMesh[slot];
		if (!mesh) return;
		const live = this.#styleOf(slot) === 'iso' && this.#live[slot];
		const mipMaterial = mesh.userData.mipMaterial;
		const isoMaterial = mesh.userData.isoMaterial;
		if (live && isoMaterial) {
			mesh.material = isoMaterial;
			isoMaterial.uniforms.u_threshold.value = this.#level[slot];
			const surface = this.#isoMat[slot];
			const opacity = this.#opacityOf(slot);
			isoMaterial.uniforms.u_color.value.set(surface ? surface.color : this.#colorFor(slot));
			isoMaterial.uniforms.u_opacity.value = opacity;
			isoMaterial.uniforms.u_shininess.value = surface ? surface.shininess : SHADE_DEFAULTS.shine;
			isoMaterial.uniforms.u_specular.value = surface ? surface.specular.r : SHADE_DEFAULTS.specular;
			isoMaterial.uniforms.u_silhouette.value = this.#silhouettes ? 1 : 0;
			if (isoMaterial.uniforms.u_outlinePx) isoMaterial.uniforms.u_outlinePx.value = this.#silhouettePx;
			isoMaterial.transparent = opacity < 0.999;
			isoMaterial.opacity = opacity;
			isoMaterial.depthWrite = opacity >= 0.999;
			this.#syncLiveLights();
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
		const ratio = Math.min(2, window.devicePixelRatio || 1);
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
		this.#paintMarkerColor(slot);
	}

	#paintMarkerColor(slot) {
		const marker = this.#histMarker[slot];
		if (!marker) return;
		const color = this.#isoMat[slot]
			? '#' + this.#isoMat[slot].color.getHexString()
			: this.#colorFor(slot);
		marker.style.background = color;
	}

	#configureSlider(slot, volume) {
		const number = this.#number[slot];
		number.step = 'any';
		const pixel = this.#pixelInput[slot];
		if (pixel) {
			pixel.disabled = false;
			pixel.value = formatPixel(this.#pixelSizeOf(volume));
		}
		this.#paintFacts(slot);
		if (this.#extent[slot]) {
			this.#extent[slot].textContent = formatLimit(volume.min) + ' – ' + formatLimit(volume.max);
		}
	}

	#pixelSizeOf(volume) {
		return (volume.voxelX + volume.voxelY + volume.voxelZ) / 3;
	}

	#paintFacts(slot) {
		const volume = this.#volumes[slot];
		const dims = this.#dimsFact[slot];
		const density = this.#densityFact[slot];
		if (!volume) {
			if (dims) dims.textContent = '';
			if (density) density.textContent = '';
			return;
		}
		if (dims) {
			let text = 'Size ' + volume.nx + ' × ' + volume.ny + ' × ' + volume.nz;
			if (volume.fileBytes > 0) text += ', ' + formatBytes(volume.fileBytes);
			dims.textContent = text;
			dims.title = 'Grid dimensions in voxels and file size';
		}
		if (density) density.textContent = '';
	}

	/** Replace this map's angstrom-per-pixel size, keeping any header anisotropy. */
	#setPixelSize(slot, apix) {
		const volume = this.#volumes[slot];
		if (!volume || !(apix > 0) || !isFinite(apix)) return;
		const header = this.#headerVoxel[slot] || {
			x: volume.voxelX, y: volume.voxelY, z: volume.voxelZ
		};
		const mean = (header.x + header.y + header.z) / 3 || 1;
		const scale = apix / mean;
		const nextX = header.x * scale;
		const nextY = header.y * scale;
		const nextZ = header.z * scale;
		if (Math.abs(nextX - volume.voxelX) < 1e-8
			&& Math.abs(nextY - volume.voxelY) < 1e-8
			&& Math.abs(nextZ - volume.voxelZ) < 1e-8) {
			return;
		}
		volume.voxelX = nextX;
		volume.voxelY = nextY;
		volume.voxelZ = nextZ;
		this.#bounds[slot] = volumeBounds(volume);
		this.#placeAnchor(slot, volume);
		if (this.#mipMesh[slot]) {
			this.#mipMesh[slot].scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
			const live = this.#liveMaterial(slot);
			if (live && live.uniforms.u_voxel) {
				live.uniforms.u_voxel.value.set(volume.voxelX, volume.voxelY, volume.voxelZ);
			}
		}
		if (this.#box[slot]) this.#box[slot].scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
		const planes = this.#planes[slot];
		if (planes) {
			const axes = ['x', 'y', 'z'];
			for (let i = 0; i < axes.length; i++) {
				if (planes[axes[i]]) planes[axes[i]].scale.set(volume.voxelX, volume.voxelY, volume.voxelZ);
			}
		}
		this.#syncPlanePositions();
		if (this.#worker && !this.#useMainThread) {
			this.#worker.postMessage({
				type: 'pixel',
				slot: slot,
				voxelX: volume.voxelX,
				voxelY: volume.voxelY,
				voxelZ: volume.voxelZ
			});
		}
		if (this.#level[slot] != null) this.#request(slot, this.#level[slot], 1);
		const pixel = this.#pixelInput[slot];
		if (pixel) pixel.value = formatPixel(this.#pixelSizeOf(volume));
		this.#paintFacts(slot);
		this.#fit(false);
		this.#syncClipRange();
		this.#needsRender = true;
	}

	#setLevelUi(slot, level) {
		this.#level[slot] = level;
		if (this.#number[slot]) this.#number[slot].value = formatLevelSci(level);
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
function clipVertex(source) {
	return '#include <clipping_planes_pars_vertex>\n' + source.replace(
		'void main() {',
		'void main() {\n\tvec4 mvPosition = modelViewMatrix * vec4(position, 1.0);\n\t#include <clipping_planes_vertex>'
	);
}

function clipFragment(source) {
	return '#include <clipping_planes_pars_fragment>\n' + source.replace(
		'void main() {',
		'void main() {\n\t#include <clipping_planes_fragment>'
	);
}

// The stock MIP shader ray-marches a box. Discard samples outside the slab,
// instead of clipping the box face the ray starts on.
function clipVolumeFragment(source) {
	const helper = [
		'bool isoInsideSlab(vec3 texcoord) {',
		'#if NUM_CLIPPING_PLANES > 0',
		'\tvec3 indexP = texcoord * u_size;',
		'\tvec4 mv = viewMatrix * modelMatrix * vec4(indexP, 1.0);',
		'\tvec3 clipP = -mv.xyz;',
		'\tvec4 plane;',
		'\t#pragma unroll_loop_start',
		'\tfor (int i = 0; i < UNION_CLIPPING_PLANES; i++) {',
		'\t\tplane = clippingPlanes[i];',
		'\t\tif (dot(clipP, plane.xyz) > plane.w) return false;',
		'\t}',
		'\t#pragma unroll_loop_end',
		'#endif',
		'\treturn true;',
		'}',
		''
	].join('\n');
	return '#include <clipping_planes_pars_fragment>\n' + source
		.replace('void main() {', helper + '\nvoid main() {')
		.replace('if (val > max_val) {', 'if (isoInsideSlab(loc) && val > max_val) {')
		.replace(
			'max_val = max(max_val, sample1(iloc));',
			'if (isoInsideSlab(iloc)) max_val = max(max_val, sample1(iloc));'
		)
		.replace(
			'gl_FragColor = apply_colormap(max_val);',
			'if (max_val <= -1e5) discard;\n\t\t\t\t\t\tgl_FragColor = apply_colormap(max_val);'
		);
}

const LIVE_ISO_VERTEX = clipVertex(`
varying vec3 vOrigin;
varying vec3 vDirection;
varying mat4 vViewProj;
varying mat4 vModel;
void main() {
	vOrigin = (inverse(modelMatrix) * vec4(cameraPosition, 1.0)).xyz;
	vDirection = position - vOrigin;
	vModel = modelMatrix;
	vViewProj = projectionMatrix * modelViewMatrix;
	gl_Position = vViewProj * vec4(position, 1.0);
}
`);

const LIVE_ISO_FRAGMENT = `
#include <clipping_planes_pars_fragment>
precision highp float;
precision highp sampler3D;
uniform sampler3D u_data;
uniform vec3 u_size;
uniform float u_threshold;
uniform vec3 u_color;
uniform float u_opacity;
uniform vec3 u_voxel;
uniform vec3 u_lightDir;
uniform vec3 u_lightColor;
uniform float u_light;
uniform vec3 u_hemiDir;
uniform vec3 u_sky;
uniform vec3 u_ground;
uniform float u_fill;
uniform float u_shininess;
uniform float u_specular;
uniform float u_silhouette;
uniform float u_outlinePx;
varying vec3 vOrigin;
varying vec3 vDirection;
varying mat4 vViewProj;
varying mat4 vModel;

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
	vec3 nIndex = glen > 1e-5 ? g / glen : -rayDir;
	vec3 n = normalize(vec3(nIndex.x / u_voxel.x, nIndex.y / u_voxel.y, nIndex.z / u_voxel.z));
	vec3 worldP = (vModel * vec4(hitP, 1.0)).xyz;
	#if NUM_CLIPPING_PLANES > 0
		vec3 isoClip = -(viewMatrix * vec4(worldP, 1.0)).xyz;
		vec4 isoPlane;
		#pragma unroll_loop_start
		for (int i = 0; i < UNION_CLIPPING_PLANES; i++) {
			isoPlane = clippingPlanes[i];
			if (dot(isoClip, isoPlane.xyz) > isoPlane.w) discard;
		}
		#pragma unroll_loop_end
	#endif
	vec3 viewDir = normalize(cameraPosition - worldP);
	vec3 lightDir = normalize(u_lightDir);
	float ndl = clamp(dot(n, lightDir), 0.0, 1.0);
	float hemiW = clamp(0.5 * dot(n, normalize(u_hemiDir)) + 0.5, 0.0, 1.0);
	vec3 hemi = mix(u_ground, u_sky, hemiW) * u_fill;
	vec3 dirLight = u_lightColor * u_light * ndl;
	// The shaded mesh cancels Lambert's 1/pi by scaling these lights by pi.
	// Keep that brightness here so the drag does not go dark.
	vec3 diffuse = u_color * (dirLight + hemi);
	vec3 halfDir = normalize(lightDir + viewDir);
	float dotNH = clamp(dot(n, halfDir), 0.0, 1.0);
	float dotVH = clamp(dot(viewDir, halfDir), 0.0, 1.0);
	float shiny = max(u_shininess, 0.001);
	vec3 specColor = vec3(clamp(u_specular, 0.0, 1.0));
	float fresnel = exp2(( -5.55473 * dotVH - 6.98316 ) * dotVH);
	vec3 F = specColor * (1.0 - fresnel) + fresnel;
	vec3 specular = dirLight * F * 0.25 * (shiny * 0.5 + 1.0) * pow(dotNH, shiny);
	vec3 lit = diffuse + specular;
	float edge = 1.0 - abs(dot(n, viewDir));
	float band = clamp(u_outlinePx, 0.5, 12.0) * 0.045;
	float rim = smoothstep(1.0 - band * 2.2, 1.0 - band * 0.2, edge);
	lit = mix(lit, vec3(0.05), rim * u_silhouette);
	gl_FragColor = vec4(lit, u_opacity);
	vec4 clip = vViewProj * vec4(hitP, 1.0);
	float ndc = clip.z / clip.w;
	gl_FragDepth = clamp(ndc * 0.5 + 0.5, 0.0, 1.0);
}
`;

const OUTLINE_VERTEX = clipVertex(`
uniform float uPixel;
uniform vec2 uResolution;
void main() {
	vec4 clip = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
	vec3 viewNormal = normalize(normalMatrix * normal);
	vec2 nxy = viewNormal.xy;
	float len = length(nxy);
	if (len > 1e-5) {
		vec2 px = uPixel * 2.0 / max(uResolution, vec2(1.0));
		clip.xy += (nxy / len) * px * clip.w;
	}
	gl_Position = clip;
}
`);

const OUTLINE_FRAGMENT = clipFragment(`
void main() {
	gl_FragColor = vec4(0.05, 0.05, 0.05, 1.0);
}
`);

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

const PLANE_VERTEX = clipVertex(`
varying vec3 vIndex;
void main() {
	vIndex = position;
	gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
}
`);

const PLANE_FRAGMENT = clipFragment(`
precision highp float;
precision highp sampler3D;
uniform sampler3D u_data;
uniform vec3 u_size;
uniform vec2 u_clim;
uniform vec3 u_shift;
uniform int u_interp;
uniform int u_axis;
uniform float u_opacity;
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
	gl_FragColor = vec4(vec3(gray), u_opacity);
}
`);

function clampSpan(value, min, max) {
	if (!isFinite(value)) return min;
	if (value < min) return min;
	if (value > max) return max;
	return value;
}

function formatSpan(value) {
	if (!isFinite(value)) return '';
	const abs = Math.abs(value);
	if (abs >= 10) return value.toFixed(1);
	if (abs >= 1) return value.toFixed(2);
	return value.toFixed(3);
}

function clampLevel(volume, level) {
	if (!isFinite(level)) return defaultLevel(volume);
	if (level < volume.min) return volume.min;
	if (level > volume.max) return volume.max;
	return level;
}

function formatLevel(level) {
	if (!isFinite(level)) return '';
	const abs = Math.abs(level);
	if (abs === 0) return '0';
	if (abs >= 1000 || abs < 1e-4) return level.toExponential(2).replace('e+', 'e');
	const decimals = Math.max(0, 3 - Math.floor(Math.log10(abs)));
	return level.toFixed(decimals).replace(/(\.\d*?)0+$/, '$1').replace(/\.$/, '');
}

function formatShade(value, step) {
	if (step >= 1) return String(Math.round(value));
	const digits = step >= 0.1 ? 1 : 2;
	return Number(value).toFixed(digits);
}

function formatBytes(bytes) {
	if (!(bytes >= 0) || !isFinite(bytes)) return '';
	const units = ['B', 'KB', 'MB', 'GB'];
	let value = bytes;
	let unit = 0;
	while (value >= 1024 && unit < units.length - 1) {
		value /= 1024;
		unit += 1;
	}
	const digits = unit === 0 || value >= 10 ? 0 : 1;
	return value.toFixed(digits) + ' ' + units[unit];
}

function formatPixel(value) {
	if (!isFinite(value) || value <= 0) return '';
	if (value >= 100) return value.toFixed(1);
	if (value >= 10) return value.toFixed(2);
	if (value >= 1) return value.toFixed(3);
	return value.toFixed(4);
}

function formatTransparency(amount) {
	const pct = Math.round(Math.min(1, Math.max(0, amount)) * 100);
	return pct + '%';
}

function formatLevelSci(level) {
	if (!isFinite(level)) return '';
	if (level === 0) return '0';
	return level.toExponential(2).replace('e+', 'e');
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
	'if(message.type==="pixel"){var vol=volumes[message.slot];if(!vol)return;',
	'vol.voxelX=message.voxelX;vol.voxelY=message.voxelY;vol.voxelZ=message.voxelZ;return;}',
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
