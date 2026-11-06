import { extractIsosurface } from './marchingCubes.js';

const volumes = {};
const latest = {};
let scheduled = false;

self.onmessage = function (event) {
	const message = event.data;
	if (!message) return;
	if (message.type === 'volume') {
		volumes[message.slot] = message;
		return;
	}
	if (message.type === 'pixel') {
		const volume = volumes[message.slot];
		if (!volume) return;
		volume.voxelX = message.voxelX;
		volume.voxelY = message.voxelY;
		volume.voxelZ = message.voxelZ;
		return;
	}
	if (message.type === 'clear') {
		volumes[message.slot] = null;
		latest[message.slot] = null;
		return;
	}
	if (message.type === 'remove') {
		delete volumes[message.slot];
		delete latest[message.slot];
		return;
	}
	if (message.type === 'extract') {
		latest[message.slot] = message;
		if (!scheduled) {
			scheduled = true;
			setTimeout(run, 0);
		}
	}
};

function slotIds() {
	const seen = {};
	const volumeKeys = Object.keys(volumes);
	const latestKeys = Object.keys(latest);
	for (let i = 0; i < volumeKeys.length; i++) seen[volumeKeys[i]] = true;
	for (let i = 0; i < latestKeys.length; i++) seen[latestKeys[i]] = true;
	return Object.keys(seen);
}

function run() {
	scheduled = false;
	const slots = slotIds();
	for (let s = 0; s < slots.length; s++) {
		const slot = slots[s];
		const job = latest[slot];
		if (!job) continue;
		latest[slot] = null;
		const volume = volumes[slot];
		if (!volume) {
			self.postMessage({
				type: 'error',
				slot: slot,
				requestId: job.requestId,
				message: 'No volume loaded'
			});
			continue;
		}
		try {
			const mesh = extractIsosurface(volume, job.level, job.stride);
			self.postMessage({
				type: 'mesh',
				slot: slot,
				requestId: job.requestId,
				positions: mesh.positions,
				normals: mesh.normals,
				indices: mesh.indices
			}, [mesh.positions.buffer, mesh.normals.buffer, mesh.indices.buffer]);
		} catch (error) {
			self.postMessage({
				type: 'error',
				slot: slot,
				requestId: job.requestId,
				message: error && error.message ? error.message : String(error)
			});
		}
	}
}
