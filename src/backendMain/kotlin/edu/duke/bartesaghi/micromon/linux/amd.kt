package edu.duke.bartesaghi.micromon.linux

import java.io.File


/**
 * AMD GPUs visible as render nodes.
 *
 * NVIDIA cards also create `/dev/dri/renderD*` entries and are already counted
 * by [countCudaGpus], so this returns 0 unless `/dev/kfd` is present. When
 * sysfs names a vendor, only AMD (`0x1002`) nodes are counted. When the
 * devices are present and sysfs is not, every render node is counted.
 */
fun countAmdGpus(): Int {
	if (!File("/dev/kfd").exists()) return 0
	val names = File("/dev/dri").list()?.filter { it.startsWith("renderD") } ?: return 0
	if (names.isEmpty()) return 0
	var amd = 0
	var unknown = 0
	for (name in names) {
		val vendor = File("/sys/class/drm/$name/device/vendor")
		if (!vendor.isFile) {
			unknown++
			continue
		}
		if (vendor.readText().trim().equals("0x1002", ignoreCase = true)) {
			amd++
		}
	}
	if (amd == 0 && unknown == names.size) return unknown
	return amd
}
