/**
 * Parse the Chimera BILD subset written for orientation distributions:
 * `.color r g b` then `.cylinder x1 y1 z1 x2 y2 z2 radius`.
 * Other dot-commands are ignored so a slightly richer file still draws.
 *
 * @param {string} text
 * @returns {{ x1: number, y1: number, z1: number, x2: number, y2: number, z2: number, radius: number, r: number, g: number, b: number }[]}
 */
export function parseBild(text) {
	const cylinders = [];
	let color = [1, 1, 1];
	const lines = String(text).split(/\r?\n/);

	for (let i = 0; i < lines.length; i++) {
		const line = lines[i].trim();
		if (!line || line.charAt(0) !== '.') continue;

		const parts = line.split(/\s+/);
		const command = parts[0].toLowerCase();

		if (command === '.color') {
			const rgb = readFloats(parts, 1, 3);
			if (rgb) {
				color = rgb.map(clamp01);
			}
			continue;
		}

		if (command !== '.cylinder') continue;

		const nums = readFloats(parts, 1, 7);
		if (!nums) continue;

		const x1 = nums[0];
		const y1 = nums[1];
		const z1 = nums[2];
		const x2 = nums[3];
		const y2 = nums[4];
		const z2 = nums[5];
		const radius = nums[6];
		if (!(radius > 0)) continue;

		const dx = x2 - x1;
		const dy = y2 - y1;
		const dz = z2 - z1;
		if (dx * dx + dy * dy + dz * dz < 1e-12) continue;

		cylinders.push({
			x1: x1,
			y1: y1,
			z1: z1,
			x2: x2,
			y2: y2,
			z2: z2,
			radius: radius,
			r: color[0],
			g: color[1],
			b: color[2]
		});
	}

	return cylinders;
}

/**
 * @param {string[]} parts
 * @param {number} start
 * @param {number} count
 * @returns {number[] | null}
 */
function readFloats(parts, start, count) {
	if (parts.length < start + count) return null;
	const out = new Array(count);
	for (let i = 0; i < count; i++) {
		const value = Number(parts[start + i]);
		if (!Number.isFinite(value)) return null;
		out[i] = value;
	}
	return out;
}

/** @param {number} value */
function clamp01(value) {
	if (value < 0) return 0;
	if (value > 1) return 1;
	return value;
}
