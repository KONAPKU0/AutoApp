package com.konpaku.autoapp.vision

import org.junit.Assert.*
import org.junit.Test

class TemplateEvidenceTest {
    @Test fun weakMeasuredResponseIsDifferentFromNoObservation() {
        val probe = TemplateEvidence(.9f)
        assertFalse(probe.absent)
        probe.observe(.16,.12,.05)
        assertTrue(probe.absent)
        assertFalse(probe.disputed)
        probe.observe(Double.NaN,.1,.05)
        assertFalse(probe.absent)
        assertTrue(probe.disputed)
    }

    @Test fun aRejectedColourOrDescriptorMustNotProveDisappearance() {
        val probe = TemplateEvidence(.9f)
        probe.observe(.98,.3,.05)
        // Another scale has only weak peaks. The earlier shape is still evidence.
        probe.observe(.22,.21,.05)
        assertFalse(probe.absent)
        assertFalse(probe.disputed)
    }

    @Test fun closePeaksCannotBeClearedByAnotherMatchingMethod() {
        val probe = TemplateEvidence(.9f)
        probe.observe(.99,.97,.05)
        assertTrue(probe.disputed)
        probe.observe(.99,.24,.05)
        assertTrue(probe.disputed)
        assertFalse(probe.absent)
    }
}
