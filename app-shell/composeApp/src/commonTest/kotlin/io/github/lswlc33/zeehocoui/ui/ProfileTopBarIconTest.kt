package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.graphics.vector.VectorPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProfileTopBarIconTest {
    @Test
    fun profileTopBarIconParsesAllVectorPathsWithoutError() {
        val icon = ProfileTopBarIcon
        assertEquals("ProfileTopBarIcon", icon.name)
        assertEquals(24f, icon.viewportWidth)
        assertEquals(24f, icon.viewportHeight)
        val vectorPaths = icon.root.filterIsInstance<VectorPath>()
        assertEquals(5, vectorPaths.size)
        vectorPaths.forEach { path ->
            assertTrue(path.pathData.isNotEmpty(), "Expected non-empty pathData for each silhouette contour")
        }
    }
}
