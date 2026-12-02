package seeyuer.sayin.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionStateTest {
    private val listening = RecognitionState(session = 7, phase = RecognitionPhase.Listening)

    @Test fun oldRecordingsAndCancelledRecordingsCannotPublish() {
        assertSame(listening, listening.withPreview(6, "old transcript"))
        assertSame(listening, listening.withFinal(6, "old final"))
        assertSame(listening, listening.withFailure(6, RecognitionIssue.CloudTimeout))
        val cancelled = listening.copy(phase = RecognitionPhase.Cancelling)
        assertSame(cancelled, cancelled.withPreview(7, "late transcript"))
        assertSame(cancelled, cancelled.withFinal(7, "late final"))
        assertSame(cancelled, cancelled.withFailure(7, RecognitionIssue.CloudTimeout))
    }

    @Test fun finalReplacesAWholePreviewAndFencesFurtherCallbacks() {
        val stopping = listening.withPreview(7, "partial transcript")
            .copy(phase = RecognitionPhase.Finishing, end = RecordingEnd.Manual)
        val final = stopping.withFinal(7, "final transcript")
        assertTrue(final.finished)
        assertEquals("final transcript", final.transcript)
        assertSame(final, final.withPreview(7, "late callback"))
        assertSame(final, final.withFailure(7, RecognitionIssue.CloudTimeout))
    }

    @Test fun emptyResultsDiscardSpuriousPreviewsEvenWhenCloudReturnsText() {
        val stopping = listening.withPreview(7, "spurious transcript")
            .copy(phase = RecognitionPhase.Finishing, end = RecordingEnd.NoSpeech)
        assertSame(stopping, stopping.withPreview(7, "late preview"))
        val final = stopping.withFinal(7, "hallucinated final")
        assertFalse(final.finished)
        assertEquals("", final.transcript)
        assertEquals(RecognitionIssue.NoSpeech, final.issue)
        assertEquals(final, stopping.withFailure(7, RecognitionIssue.CloudTimeout))

        val manual = stopping.copy(end = RecordingEnd.Manual).withFinal(7, " ")
        assertEquals("", manual.transcript)
        assertEquals(RecognitionIssue.NoSpeech, manual.issue)
        assertEquals(RecordingEnd.Manual, manual.end)
    }

    @Test fun captureStallAndCloudTimeoutPreserveOnlyTheAvailablePreview() {
        val stopping = listening.withPreview(7, "available preview")
            .copy(phase = RecognitionPhase.Finishing)
        val stalled = stopping.copy(end = RecordingEnd.CaptureStalled).withFinal(7, "late final")
        assertEquals(stalled, stopping.copy(end = RecordingEnd.CaptureStalled).withFailure(7, RecognitionIssue.CloudTimeout))
        val timedOut = stopping.copy(end = RecordingEnd.Manual).withFailure(7, RecognitionIssue.CloudTimeout)
        for (result in listOf(stalled, timedOut)) {
            assertFalse(result.finished)
            assertEquals("available preview", result.transcript)
            assertSame(result, result.withPreview(7, "late preview"))
            assertSame(result, result.withFinal(7, "late final"))
        }
        assertEquals(RecognitionIssue.Microphone, stalled.issue)
        assertEquals(RecognitionIssue.CloudTimeout, timedOut.issue)
    }

    @Test fun recordingLimitKeepsTextForEditingWithoutCompletingInput() {
        val stopping = listening.withPreview(7, "available preview")
            .copy(phase = RecognitionPhase.Finishing, end = RecordingEnd.Limit)
        val final = stopping.withFinal(7, "full transcript")
        assertEquals("full transcript", final.transcript)
        assertEquals(RecognitionIssue.RecordingLimit, final.issue)
        assertFalse(final.finished)
        assertEquals("available preview", stopping.withFinal(7, "").transcript)
    }
}
