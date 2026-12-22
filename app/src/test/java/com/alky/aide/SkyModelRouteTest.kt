package com.alky.aide

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLException

class SkyModelRouteTest {
    @Test fun oneWayFallbackDoesNotEscalateDataAccess(){
        val route=SkyModelRoute(true,false)
        assertTrue(route.downgrade(IllegalStateException("HTTP 404"),false))
        assertFalse(route.live)
        assertFalse(route.controlsOnly)
        val unsupported=IllegalArgumentException("模型服务 HTTP 422")
        assertFalse(route.downgrade(unsupported,false))
        assertTrue(route.downgrade(unsupported,true))
        assertTrue(route.controlsOnly)
        assertFalse(route.downgrade(unsupported,true))
        assertFalse(route.downgrade(IOException(),false))
        val direct=SkyModelRoute(true,true)
        assertTrue(direct.downgrade(IOException(),false))
        assertTrue(direct.controlsOnly)
        assertFalse(direct.downgrade(unsupported,false))
    }

    @Test fun realtimeErrorEventsRespectAuthorization(){
        val route=SkyModelRoute(true,true)
        for(code in listOf("invalid_api_key","content_filter","permission_denied")){
            val error=skyRealtimeFailure(org.json.JSONObject().put("code",code))
            assertFalse(route.downgrade(error,false))
        }
        assertTrue(route.downgrade(skyRealtimeFailure(org.json.JSONObject().put("code","model_not_found")),false))
    }

    @Test fun preserveAuthenticationAndCancellationFailures(){
        for(error in listOf(CancellationException(),IOException(SSLException("cert")),
            IllegalStateException("HTTP 401"),IllegalStateException("HTTP 403"),
            SkyPause("blocked"),IllegalStateException("前台窗口已切换"))){
            val route=SkyModelRoute(true,false)
            assertFalse(route.downgrade(error,true))
            assertTrue(route.live)
        }
    }

    @Test fun failedTransportHandsControlBackBeforeAnyRetry()=runBlocking {
        val route=SkyModelRoute(true,true)
        var attempts=0
        val result=runCatching {
            route.request(false){attempts++;throw SkyRealtimeUnavailable()}
        }
        assertTrue(result.exceptionOrNull() is SkyDowngrade)
        assertEquals(1,attempts)
        assertFalse(route.live)
    }
}
