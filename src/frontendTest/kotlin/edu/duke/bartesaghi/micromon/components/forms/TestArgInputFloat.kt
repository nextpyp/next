package edu.duke.bartesaghi.micromon.components.forms

import io.kvision.test.SimpleSpec
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue


class TestArgInputFloat : SimpleSpec {

	@Test
	fun notifiesOnlyForCompleteNumbers() {
		run {
			assertFalse(isCompleteFloatInput(null))
			assertFalse(isCompleteFloatInput(""))
			assertFalse(isCompleteFloatInput("-"))
			assertFalse(isCompleteFloatInput("."))
			assertFalse(isCompleteFloatInput("-."))

			assertTrue(isCompleteFloatInput("0"))
			assertTrue(isCompleteFloatInput("-2"))
			assertTrue(isCompleteFloatInput("-25"))
			assertTrue(isCompleteFloatInput("1.5"))
			assertTrue(isCompleteFloatInput("1e-3"))
		}
	}
}
