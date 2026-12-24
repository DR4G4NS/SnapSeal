package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class AdapterRuntimeTest {
    @Test fun unknownPageSizesAndMissingBinariesDisableTheAdapter() {
        for (page in listOf(0L, 4096L, 8192L, 16384L, 65536L)) {
            for (ready in listOf(false, true)) {
                assertFalse(supportsAdapter(page, false, ready))
                assertEquals(page == 4096L || page == 16384L && ready, supportsAdapter(page, true, ready))
            }
        }
    }
}
