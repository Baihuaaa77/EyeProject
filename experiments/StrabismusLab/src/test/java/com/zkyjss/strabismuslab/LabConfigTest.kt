package com.zkyjss.strabismuslab

import com.zkyjss.eyeproject.strabismuslab.LabCodingScheme
import com.zkyjss.eyeproject.strabismuslab.LabProtocolConfig
import com.zkyjss.eyeproject.strabismuslab.LabProtocolPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LabConfigTest {
    @Test
    fun defaultConfigUses080SearchRadiusAndCompact25cmProtocol() {
        val cfg = LabProtocolConfig()
        assertEquals(0.80f, cfg.searchRadiusFraction, 0.0001f)
        assertEquals(LabCodingScheme.M_SEQUENCE, cfg.codingScheme)
        assertEquals(25f, cfg.targetDistanceCm, 0.0001f)
        assertEquals(125L, cfg.chipDurationMs)
        assertEquals(32.0, cfg.stimulusDiameterMm, 0.0001)
        assertEquals(2.8, cfg.fixationDotDiameterMm, 0.0001)
        assertEquals(27.0, cfg.lightOffsetYMm, 0.0001)
        assertEquals(false, cfg.autoStartWhenReady)
        assertEquals(500L, cfg.reactionBufferMs)
        assertEquals(LabProtocolPreset.FAST_SCREEN, cfg.matchedPreset)
        assertEquals(2, cfg.activeStages.size)
        assertEquals(18, cfg.estimatedDurationSec)
        val full = cfg.withPreset(LabProtocolPreset.FULL_LAB)
        assertEquals(4, full.activeStages.size)
        assertEquals(35, full.estimatedDurationSec)
        assertTrue(LabExportFormat.entries.any { it == LabExportFormat.BUNDLE_ZIP })
        assertTrue(LabExportFormat.entries.any { it == LabExportFormat.DISPLAY_EVENTS_JSONL })
    }
}
