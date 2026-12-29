package com.walkingtogether.features.routes

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CommunityRouteRegionTest {

    @Test
    fun `catalog without requested region keeps every route`() {
        assertTrue(matchesCommunityRegion(routeRegionId = "RU-MOW", requestedRegionId = null))
        assertTrue(matchesCommunityRegion(routeRegionId = null, requestedRegionId = "  "))
    }

    @Test
    fun `route matches its own region`() {
        assertTrue(matchesCommunityRegion(routeRegionId = "SPB_LO", requestedRegionId = "SPB_LO"))
        assertTrue(matchesCommunityRegion(routeRegionId = "RU-MOW", requestedRegionId = "RU-MOW"))
        assertFalse(matchesCommunityRegion(routeRegionId = "RU-MOW", requestedRegionId = "SPB_LO"))
    }

    @Test
    fun `legacy regionless route stays visible in SPB agglomeration`() {
        assertTrue(matchesCommunityRegion(routeRegionId = null, requestedRegionId = "SPB_LO"))
        assertTrue(matchesCommunityRegion(routeRegionId = null, requestedRegionId = "spb_lo"))
        assertFalse(matchesCommunityRegion(routeRegionId = null, requestedRegionId = "RU-MOW"))
    }
}
