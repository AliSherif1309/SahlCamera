package com.sahl.camera

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class SahlUnionTest {
    @Test fun excludesSelfDeduplicatesAndSorts() {
        val entries = listOf(UnionEntry("self", "Camera", 35), UnionEntry("b", "Voice", 70),
            UnionEntry("a", "Adhan", 50), UnionEntry("a", "Adhan", 50), UnionEntry("c", "Tasks", 70))
        assertEquals(listOf("a", "c", "b"), orderedUnion(entries, "self", Locale.ENGLISH).map { it.pkg })
    }
}
