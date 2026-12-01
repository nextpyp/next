package edu.duke.bartesaghi.micromon.pyp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestArgConditions : FunSpec({

	// g1 is read before g2, so g1's condition points at a tab that hasn't been parsed yet
	val toml = """
		|
		|[blocks.b1]
		|name = "Block 1"
		|description = "block 1"
		|tabs = [ "g1", "g2" ]
		|
		|[tabs.g1]
		|_name = "Group 1"
		|_description = "group 1"
		|
		|[tabs.g1.local]
		|name = "Local"
		|description = "conditioned on an arg in the same tab"
		|type = "bool"
		|default = false
		|condition = { arg="switch", value="true" }
		|
		|[tabs.g1.switch]
		|name = "Switch"
		|description = "the arg others depend on"
		|type = "bool"
		|default = false
		|
		|[tabs.g1.remote]
		|name = "Remote"
		|description = "conditioned on an arg in another tab"
		|type = "bool"
		|default = false
		|condition = { tab="g2", arg="method", value="warp" }
		|
		|[tabs.g2]
		|_name = "Group 2"
		|_description = "group 2"
		|
		|[tabs.g2.method]
		|name = "Method"
		|description = "the cross-tab arg"
		|type = "enum"
		|enum = { native="native", warp="warp" }
		|default = "native"
		|
	""".trimMargin()

	fun conditionOf(args: Args, fullId: String): ArgCondition? =
		args.argOrThrow(fullId).condition

	test("a condition without a tab stays in its own tab") {
		val condition = conditionOf(Args.fromToml(toml), "g1_local")
		condition?.argId shouldBe "switch"
		condition?.groupId shouldBe null
		condition?.targetFullId("g1") shouldBe "g1_switch"
	}

	test("a condition can name an arg in a tab parsed later") {
		val condition = conditionOf(Args.fromToml(toml), "g1_remote")
		condition?.argId shouldBe "method"
		condition?.groupId shouldBe "g2"
		condition?.values shouldBe listOf("warp")
		condition?.targetFullId("g1") shouldBe "g2_method"
	}

	test("conditions survive the json round trip") {
		val args = Args.fromJson(Args.fromToml(toml).toJson())
		conditionOf(args, "g1_remote")?.targetFullId("g1") shouldBe "g2_method"
		conditionOf(args, "g1_local")?.targetFullId("g1") shouldBe "g1_switch"
	}

	test("a cross-tab condition naming a missing arg is rejected") {
		val broken = toml.replace("""condition = { tab="g2", arg="method", value="warp" }""", """condition = { tab="g2", arg="nope", value="warp" }""")
		shouldThrow<NoSuchElementException> {
			Args.fromToml(broken)
		}
	}

	test("a cross-tab condition naming a missing tab is rejected") {
		val broken = toml.replace("""condition = { tab="g2", arg="method", value="warp" }""", """condition = { tab="nope", arg="method", value="warp" }""")
		shouldThrow<NoSuchElementException> {
			Args.fromToml(broken)
		}
	}

	test("a same-tab condition naming a missing arg is still rejected") {
		val broken = toml.replace("""condition = { arg="switch", value="true" }""", """condition = { arg="nope", value="true" }""")
		shouldThrow<NoSuchElementException> {
			Args.fromToml(broken)
		}
	}

	test("a required field hidden by its condition is not missing") {
		val args = Args.fromToml("""
			|
			|[blocks.toolbox]
			|name = "Toolbox"
			|description = "one operation at a time"
			|tabs = [ "helix" ]
			|
			|[tabs.helix]
			|_name = "Helix"
			|_description = "helix"
			|
			|[tabs.helix.operation]
			|name = "Operation"
			|description = "which call to run"
			|type = "enum"
			|enum = { impose="Impose", search="Search" }
			|default = "impose"
			|required = true
			|
			|[tabs.helix.rise]
			|name = "Rise"
			|description = "impose only"
			|type = "float"
			|required = true
			|condition = { arg="operation", value="impose" }
			|
			|[tabs.helix.rise_min]
			|name = "Minimum rise"
			|description = "search only"
			|type = "float"
			|required = true
			|condition = { arg="operation", value="search" }
			|
		""".trimMargin()).filter("toolbox")
		val values = ArgValues(args)
		val rise = args.argOrThrow("helix_rise")
		val riseMin = args.argOrThrow("helix_rise_min")

		rise.isActivelyRequired(values, "toolbox") shouldBe true
		riseMin.isActivelyRequired(values, "toolbox") shouldBe false

		values[args.argOrThrow("helix_operation")] = "search"
		rise.isActivelyRequired(values, "toolbox") shouldBe false
		riseMin.isActivelyRequired(values, "toolbox") shouldBe true
	}

	test("a field can be required in some blocks only") {
		val args = Args.fromToml("""
			|
			|[blocks.coarse]
			|name = "Coarse"
			|description = "first refinement"
			|tabs = [ "refine" ]
			|
			|[blocks.fine]
			|name = "Fine"
			|description = "later refinement"
			|tabs = [ "refine" ]
			|
			|[tabs.refine]
			|_name = "Refine"
			|_description = "refine"
			|
			|[tabs.refine.model]
			|name = "Model"
			|description = "initial model"
			|type = "str"
			|required = [ "coarse" ]
			|
		""".trimMargin())
		val values = ArgValues(args)
		val model = args.argOrThrow("refine_model")

		model.isActivelyRequired(values, "coarse") shouldBe true
		model.isActivelyRequired(values, "fine") shouldBe false
		model.isRequiredIn(null) shouldBe false
	}

	test("a field required in a session counts there only while its condition is met") {
		val args = Args.fromToml("""
			|
			|[blocks.stream_tomo]
			|name = "Session"
			|description = "session"
			|tabs = [ "tomo_mem" ]
			|
			|[tabs.tomo_mem]
			|_name = "Segmentation"
			|_description = "segmentation"
			|
			|[tabs.tomo_mem.enable]
			|name = "Segment"
			|description = "segment"
			|type = "bool"
			|default = false
			|
			|[tabs.tomo_mem.method]
			|name = "Method"
			|description = "method"
			|type = "enum"
			|enum = { membrain="membrain", tardis_mem="tardis" }
			|default = "membrain"
			|condition = { arg="enable", value="true", skip_if_hidden=true }
			|
			|[tabs.tomo_mem.model]
			|name = "Model"
			|description = "model"
			|type = "str"
			|condition = { arg="method", value="membrain" }
			|required = [ "stream_tomo", "tomo_segment_open" ]
			|
		""".trimMargin())
		val values = ArgValues(args)
		val model = args.argOrThrow("tomo_mem_model")

		model.isRequiredIn(null) shouldBe true
		model.isActivelyRequiredInSession(values) shouldBe false

		values[args.argOrThrow("tomo_mem_enable")] = true
		model.isActivelyRequiredInSession(values) shouldBe true

		values[args.argOrThrow("tomo_mem_method")] = "tardis_mem"
		model.isActivelyRequiredInSession(values) shouldBe false
	}

	test("allow_auto offers the parent's output in all blocks, the listed blocks, or none") {
		val toml = """
			|
			|[blocks.maps]
			|name = "Map operations"
			|description = "one map"
			|tabs = [ "handler" ]
			|
			|[blocks.stacks]
			|name = "Stack operations"
			|description = "one stack"
			|tabs = [ "handler" ]
			|
			|[tabs.handler]
			|_name = "Handler"
			|_description = "handler"
			|
			|[tabs.handler.input]
			|name = "Input"
			|description = "input"
			|type = "path"
			|path = { type="files" }
			|allow_auto = [ "maps" ]
			|
			|[tabs.handler.model]
			|name = "Model"
			|description = "model"
			|type = "path"
			|path = { type="files" }
			|allow_auto = true
			|
			|[tabs.handler.mask]
			|name = "Mask"
			|description = "mask"
			|type = "path"
			|path = { type="files" }
			|
		""".trimMargin()
		for (args in listOf(Args.fromToml(toml), Args.fromJson(Args.fromToml(toml).toJson()))) {
			val input = args.argOrThrow("handler_input")
			val model = args.argOrThrow("handler_model")
			val mask = args.argOrThrow("handler_mask")

			input.allowsAutoIn("maps") shouldBe true
			input.allowsAutoIn("stacks") shouldBe false
			model.allowsAutoIn("maps") shouldBe true
			model.allowsAutoIn("stacks") shouldBe true
			mask.allowsAutoIn("maps") shouldBe false
			// a session has no parent
			model.allowsAutoIn(null) shouldBe false
		}
	}

	test("a required field set to auto counts as filled") {
		val args = Args.fromToml("""
			|
			|[blocks.eval]
			|name = "Eval"
			|description = "eval"
			|tabs = [ "milo" ]
			|
			|[tabs.milo]
			|_name = "MiLoPYP"
			|_description = "milo"
			|
			|[tabs.milo.model]
			|name = "Model"
			|description = "trained model"
			|type = "path"
			|path = { type="files" }
			|required = [ "eval" ]
			|allow_auto = true
			|
		""".trimMargin())
		val values = ArgValues(args)
		val model = args.argOrThrow("milo_model")
		model.isActivelyRequired(values, "eval") shouldBe true
		values[model] shouldBe null

		values[model] = Arg.AUTO
		values[model] shouldBe Arg.AUTO
		values.toToml().toArgValues(args)[model] shouldBe Arg.AUTO
	}
})
