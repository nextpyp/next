package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.components.LogLevelChoice
import edu.duke.bartesaghi.micromon.components.LogLevelFilter
import io.kvision.test.SimpleSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue


class TestLogLevelChoice : SimpleSpec {

	@Test
	fun ordinaryLogOffersNothing() {
		run {
			val choice = LogLevelChoice()

			assertEquals(listOf(LogLevelFilter.Info), choice.options)
			assertFalse(choice.hasChoice)
			assertEquals(LogLevelFilter.Info, choice.value)

			// the records no level hides say nothing about which levels to offer
			assertFalse(choice.noteRecords(LogRecordLevel.Other))
			assertFalse(choice.hasChoice)
		}
	}

	@Test
	fun levelsAreOfferedAsTheyTurnUp() {
		run {
			val choice = LogLevelChoice()

			assertTrue(choice.noteRecords(LogRecordLevel.Debug))
			assertEquals(listOf(LogLevelFilter.Info, LogLevelFilter.Debug), choice.options)
			assertTrue(choice.hasChoice)

			// only the first row of a level tells us anything
			assertFalse(choice.noteRecords(LogRecordLevel.Debug))

			assertTrue(choice.noteRecords(LogRecordLevel.Trace))
			assertEquals(LogLevelFilter.values().toList(), choice.options)
		}
	}

	@Test
	fun aLevelIsNotOfferedWithoutRecordsAtIt() {
		run {
			// a log can reach TRACE without DEBUG, in which case Debug would reveal nothing
			val choice = LogLevelChoice()
			choice.noteRecords(LogRecordLevel.Trace)

			assertEquals(listOf(LogLevelFilter.Info, LogLevelFilter.Trace), choice.options)
		}
	}

	@Test
	fun theAskIsNarrowedToWhatTheLogHas() {
		run {
			val choice = LogLevelChoice(LogLevelFilter.Trace)

			// nothing to be chatty about yet
			assertEquals(LogLevelFilter.Info, choice.value)

			choice.noteRecords(LogRecordLevel.Debug)
			assertEquals(LogLevelFilter.Debug, choice.value)

			choice.noteRecords(LogRecordLevel.Trace)
			assertEquals(LogLevelFilter.Trace, choice.value)
		}
	}

	@Test
	fun theAskItselfIsNeverNarrowed() {
		run {
			val choice = LogLevelChoice(LogLevelFilter.Trace)
			choice.noteRecords(LogRecordLevel.Debug)

			assertEquals(LogLevelFilter.Debug, choice.value)
			assertEquals(LogLevelFilter.Trace, choice.preference)

			// so a log that can show TRACE still does, however many that could not came before it
			choice.forgetRecords()
			choice.noteRecords(LogRecordLevel.Debug)
			choice.noteRecords(LogRecordLevel.Trace)
			assertEquals(LogLevelFilter.Trace, choice.value)
		}
	}

	@Test
	fun anotherLogStartsWithNothingOnOffer() {
		run {
			val choice = LogLevelChoice(LogLevelFilter.Trace)
			choice.noteRecords(LogRecordLevel.Debug)
			choice.noteRecords(LogRecordLevel.Trace)

			choice.forgetRecords()
			assertEquals(listOf(LogLevelFilter.Info), choice.options)
			assertFalse(choice.hasChoice)
			assertEquals(LogLevelFilter.Info, choice.value)
		}
	}

	@Test
	fun pickingBelowWhatTheLogHas() {
		run {
			val choice = LogLevelChoice(LogLevelFilter.Trace)
			choice.noteRecords(LogRecordLevel.Debug)
			choice.noteRecords(LogRecordLevel.Trace)
			assertEquals(LogLevelFilter.Trace, choice.value)

			choice.pick(LogLevelFilter.Info)
			assertEquals(LogLevelFilter.Info, choice.value)
			// and the levels stay on offer, since the log still has them
			assertEquals(LogLevelFilter.values().toList(), choice.options)
		}
	}
}
