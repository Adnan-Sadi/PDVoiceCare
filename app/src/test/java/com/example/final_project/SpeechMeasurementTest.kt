package com.example.final_project.audio

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class SpeechMeasurementTest {

    private fun sine(
        // Peak amplitude in PCM16 sample units; changing this should change the measured dBFS.
        amplitude: Int,
        // Constant sample offset used to check that frame-mean subtraction works.
        dc: Int = 0
    ): ShortArray = ShortArray(320) { index ->
        (
                amplitude * sin(
                    2 * PI * 1000 * index / 16000
                ) + dc
                ).toInt().toShort()
    }

    @Test
    fun silenceAndDcUseTheFiniteFloor() {
        assertEquals(
            -120.0,
            SpeechMeasurement.frameDbfs(ShortArray(320)),
            0.000001
        )

        assertEquals(
            -120.0,
            SpeechMeasurement.frameDbfs(
                ShortArray(320) { 1234 }
            ),
            0.000001
        )
    }

    @Test
    fun sineLevelUsesDigitalFullScaleAndDcRemoval() {
        val expected =
            20 * log10(
                8192.0 / 32768.0 /
                        kotlin.math.sqrt(2.0)
            )

        assertEquals(
            expected,
            SpeechMeasurement.frameDbfs(sine(8192)),
            0.01
        )

        assertEquals(
            SpeechMeasurement.frameDbfs(sine(8192)),
            SpeechMeasurement.frameDbfs(
                sine(8192, 1500)
            ),
            0.01
        )
    }

    @Test
    fun doublingAmplitudePreservesSixDbDifference() {
        val difference =
            SpeechMeasurement.frameDbfs(sine(8192)) -
                    SpeechMeasurement.frameDbfs(sine(4096))

        assertEquals(
            20 * log10(2.0),
            difference,
            0.01
        )
    }

    @Test
    fun requireTwoHundredMsAndUseInclusiveCutoff() {
        assertNull(
            SpeechMeasurement.score(
                List(9) { -40.0 },
                -40.0,
                -30.0
            ).levelDbfs
        )

        val reading = SpeechMeasurement.score(
            List(10) { -40.0 },
            -40.0,
            -30.0
        )

        assertEquals(200, reading.retainedMs)

        assertEquals(
            -40.0,
            requireNotNull(reading.levelDbfs),
            0.0
        )
    }

    @Test
    fun silenceBelowCutoffHasMissingLevel() {
        val reading = SpeechMeasurement.score(
            List(100) { -70.0 },
            -64.0,
            -30.0
        )

        assertNull(reading.levelDbfs)
        assertEquals(0, reading.retainedFrames)
    }

    @Test
    // -30.04 may display as -30.0, but it must still fail a -30 dBFS target.
    fun medianDoesNotRoundBeforeTargetComparison() {
        val reading = SpeechMeasurement.score(
            List(10) { -30.04 },
            -60.0,
            -30.0
        )

        assertTrue(
            requireNotNull(reading.levelDbfs) < -30.0
        )

        assertEquals(0, reading.framesMeetingTarget)
    }

    @Test
    // A single loud frame should not pull the median toward its level.
    fun medianIgnoresBackgroundAndDoesNotAverageOutliers() {
        val levels =
            List(40) { -70.0 } +
                    List(10) { -35.0 } +
                    listOf(-10.0)

        val reading = SpeechMeasurement.score(
            levels,
            -64.0,
            -30.0
        )

        assertEquals(
            -35.0,
            requireNotNull(reading.levelDbfs),
            0.0
        )

        assertEquals(11, reading.retainedFrames)
    }

    @Test
    // The room cutoff must be strictly below the target, including at the exact boundary.
    fun cutoffAtTargetRequiresQuieterRoom() {
        assertFalse(
            SpeechMeasurement.roomIsUsable(
                -36.0,
                -30.0
            )
        )

        assertTrue(
            SpeechMeasurement.roomIsUsable(
                -36.01,
                -30.0
            )
        )
    }

    @Test
    fun wordsAllowExtraWordsAndPunctuationButRequireEveryOccurrence() {
        assertTrue(
            PhraseMatcher.matches(
                "Good morning. It is nice to see you.",
                "Well, GOOD morning! It is really nice to see you today."
            )
        )

        assertFalse(
            PhraseMatcher.matches(
                "I would like a glass of water.",
                "I would like water"
            )
        )

        assertFalse(
            PhraseMatcher.matches(
                "Very very good",
                "Very good"
            )
        )

        assertFalse(
            PhraseMatcher.matches(
                "Good morning",
                ""
            )
        )
    }
}