package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestArgVisibility : FunSpec({

	val toml = """
		|
		|[blocks.b1]
		|name = "Block 1"
		|description = "block 1"
		|tabs = [ "g1" ]
		|
		|[blocks.b2]
		|name = "Block 2"
		|description = "block 2"
		|tabs = [ "g1" ]
		|
		|[blocks.b3]
		|name = "Block 3"
		|description = "block 3"
		|tabs = [ "g1" ]
		|
		|[tabs.g1]
		|_name = "Group 1"
		|_description = "group 1"
		|
		|[tabs.g1.everywhere]
		|name = "Everywhere"
		|description = "visible in every block"
		|type = "bool"
		|default = false
		|
		|[tabs.g1.blocked]
		|name = "Blocked"
		|description = "hidden from one block"
		|type = "bool"
		|default = false
		|hidden = [ "b1" ]
		|
		|[tabs.g1.allowed]
		|name = "Allowed"
		|description = "visible in only one block"
		|type = "bool"
		|default = false
		|visible = [ "b2" ]
		|
		|[tabs.g1.both]
		|name = "Both"
		|description = "allowlisted, then hidden again"
		|type = "bool"
		|default = false
		|visible = [ "b1", "b2", "b3" ]
		|hidden = [ "b3" ]
		|
	""".trimMargin()

	fun visibleArgIds(args: Args, blockId: String): List<String> =
		args.filter(blockId).args.map { it.argId }

	test("visible allowlists an arg to a subset of blocks") {
		val args = Args.fromToml(toml)
		visibleArgIds(args, "b1") shouldBe listOf("everywhere", "both")
		visibleArgIds(args, "b2") shouldBe listOf("everywhere", "blocked", "allowed", "both")
		// hidden still wins over the allowlist
		visibleArgIds(args, "b3") shouldBe listOf("everywhere", "blocked")
	}

	test("visible survives the json round trip") {
		val args = Args.fromJson(Args.fromToml(toml).toJson())
		visibleArgIds(args, "b1") shouldBe listOf("everywhere", "both")
		visibleArgIds(args, "b2") shouldBe listOf("everywhere", "blocked", "allowed", "both")
		visibleArgIds(args, "b3") shouldBe listOf("everywhere", "blocked")
	}
})
