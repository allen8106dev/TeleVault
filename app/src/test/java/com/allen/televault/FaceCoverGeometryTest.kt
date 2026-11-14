package com.allen.televault

import com.allen.televault.domain.people.FaceCoverGeometry
import org.junit.Assert.*
import org.junit.Test

class FaceCoverGeometryTest {
    @Test fun allExifOrientationsMapBackToTheCorrectOriginalRegion() {
        val expected = listOf(
            floatArrayOf(.1f,.2f,.4f,.6f), floatArrayOf(.6f,.2f,.9f,.6f),
            floatArrayOf(.6f,.4f,.9f,.8f), floatArrayOf(.1f,.4f,.4f,.8f),
            floatArrayOf(.2f,.1f,.6f,.4f), floatArrayOf(.2f,.6f,.6f,.9f),
            floatArrayOf(.4f,.6f,.8f,.9f), floatArrayOf(.4f,.1f,.8f,.4f))
        expected.forEachIndexed { index, rect ->
            val actual = FaceCoverGeometry.rawBounds(.1f,.2f,.3f,.4f,index+1)
            assertArrayEquals("EXIF ${index+1}",rect,floatArrayOf(actual.left,actual.top,actual.right,actual.bottom),.0001f)
        }
    }
    @Test fun edgeFacesClipToValidPixelsAndOutsideInvalidBoundsAreRejected() {
        assertEquals(FaceCoverGeometry.Bounds(0f,0f,.3f,.5f),FaceCoverGeometry.rawBounds(-.2f,-.1f,.5f,.6f,1))
        listOf(floatArrayOf(2f,0f,.2f,.2f),floatArrayOf(0f,0f,0f,.2f),floatArrayOf(Float.NaN,0f,.2f,.2f)).forEach {
            assertThrows(IllegalArgumentException::class.java) { FaceCoverGeometry.rawBounds(it[0],it[1],it[2],it[3],1) }
        }
    }
}
