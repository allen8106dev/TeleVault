package com.allen.televault

import com.allen.televault.feature.photos.*
import org.junit.Assert.*
import org.junit.Test

class ViewerInteractionPolicyTest {
    @Test fun pinchAnchorsTheSamePixelAsTheCentroidMoves() {
        val first = ViewerInteractionPolicy.transform(ImageTransform(), 2f, 25f, 70f, 5f, -3f, 100f, 100f, 1f)
        assertEquals(ImageTransform(2f, 30f, -23f), first)
        val next = ViewerInteractionPolicy.transform(first, 1.5f, 30f, 67f, 0f, 0f, 100f, 100f, 1f)
        assertEquals(ImageTransform(3f, 55f, -43f), next)
        assertEquals(ImageTransform(), ViewerInteractionPolicy.transform(next, .1f, 30f, 67f, 2f, 2f, 100f, 100f, 1f))
    }
    @Test fun zoomLimitDoesNotDriftAndPointerLiftCannotIntroduceNaN() {
        val atLimit = ImageTransform(5f, -10f, 50f)
        assertEquals(atLimit, ViewerInteractionPolicy.transform(atLimit, 1.25f, 80f, 0f, 0f, 0f, 100f, 100f, 1f))
        assertEquals(atLimit, ViewerInteractionPolicy.transform(atLimit, 1f, Float.NaN, Float.NaN, 0f, 0f, 100f, 100f, 1f))
    }
    @Test fun doubleTapZoomsTowardTheTapAndSecondTapRestoresFit() {
        val next = ViewerInteractionPolicy.doubleTap(1f, 25f, 25f, 100f, 100f, 1f)
        assertEquals(2.5f, next.scale, 0f)
        assertEquals(37.5f, next.x, 0f)
        assertEquals(37.5f, next.y, 0f)
        assertEquals(ImageTransform(), ViewerInteractionPolicy.doubleTap(next.scale, 50f, 50f, 100f, 100f, 1f))
    }
    @Test fun letterboxedMediaCannotPanIntoEmptySpaceAndPinchLimitsStayBounded() {
        val wide = ViewerInteractionPolicy.clamp(2f, 1000f, 1000f, 100f, 100f, 4f)
        assertEquals(50f, wide.x, 0f); assertEquals(0f, wide.y, 0f)
        val portrait = ViewerInteractionPolicy.clamp(2f, -1000f, -1000f, 100f, 100f, .25f)
        assertEquals(0f, portrait.x, 0f); assertEquals(-50f, portrait.y, 0f)
        assertEquals(5f, ViewerInteractionPolicy.clamp(99f, 0f, 0f, 100f, 100f, 1f).scale, 0f)
        assertEquals(ImageTransform(), ViewerInteractionPolicy.clamp(.5f, 100f, 100f, 100f, 100f, 1f))
    }
    @Test fun verticalSwipesRequireAnIntentionalDistanceAndVerifiedMediaForSharing() {
        assertEquals(ViewerSwipe.None, ViewerInteractionPolicy.swipe(20f, 72f, true))
        assertEquals(ViewerSwipe.Close, ViewerInteractionPolicy.swipe(80f, 72f, false))
        assertEquals(ViewerSwipe.None, ViewerInteractionPolicy.swipe(-80f, 72f, false))
        assertEquals(ViewerSwipe.Share, ViewerInteractionPolicy.swipe(-80f, 72f, true))
        assertEquals(ViewerSwipe.None, ViewerInteractionPolicy.swipe(Float.NaN, 72f, true))
    }
}
