package io.github.lswlc33.zeehocoui.data

import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Production Ktor transport with registered endpoints against MockEngine only. */
class AppTransportTest {
    private fun transport(engine: MockEngine, p: SyntheticPlatform = SyntheticPlatform()): KtorAppTransport =
        KtorAppTransport(HttpClient(engine),p,AppProtocolCredentials("synthetic-app","synthetic-secret","synthetic-h5","synthetic-h5-secret"))
    private fun readRequest() = AppRequest("vehicle_list", "/v1.0/app/cfmotoserverapp/vehicle/list", SYNTHETIC_TOKEN_A)

    @Test fun actualKtorEncodesUrlButSignsRawQueryAndSendsRequiredHeadersAndExactBody() = runTest {
        val p=SyntheticPlatform(); var seen=0
        val body=buildJsonObject { put("synthetic",true) }
        val engine=MockEngine { req ->
            seen++; assertEquals("https",req.url.protocol.name); assertEquals("tapi.zeehoev.com",req.url.host)
            assertEquals("合成 a+b&c",req.url.parameters["z"]); assertNull(req.url.parameters["empty"])
            assertFalse(req.url.toString().contains("合成 ")); assertEquals(HttpMethod.Post,req.method)
            assertEquals("Bearer $SYNTHETIC_TOKEN_A",req.headers[HttpHeaders.Authorization])
            assertEquals("0",req.headers["cfmoto-x-sign-type"]); assertEquals("2",req.headers["interfaceversion"])
            assertEquals("7f0042",req.headers["cfmoto-x-sign"]); assertEquals(body.toString(),(req.body as TextContent).text)
            respond("""{"code":10000,"data":{"synthetic":true}}""",HttpStatusCode.OK)
        }
        val wire=transport(engine,p)
        try {
            val result=wire.execute(AppRequest("post_publish","/v1.0/social/cfmotoserversocial/commonArticle",SYNTHETIC_TOKEN_A,
                mapOf("z" to "合成 a+b&c","empty" to ""),"POST",body))
            assertTrue(result.ok); assertEquals(1,seen); assertTrue(p.digests.first().second.startsWith("z=合成 a+b&c"+body))
        } finally { wire.close(); engine.close() }
    }

    @Test fun redirectIsRejectedWithoutFollowingOrRetrying() = runTest {
        var calls=0; val engine=MockEngine { calls++; respond("",HttpStatusCode.Found,headersOf(HttpHeaders.Location,"https://example.invalid/synthetic")) }
        val wire=transport(engine)
        try { val r=wire.execute(readRequest()); assertEquals("HTTP_REDIRECT",r.code); assertFalse(r.ok); assertEquals(1,calls) }
        finally { wire.close(); engine.close() }
    }

    @Test fun malformedJsonHttpErrorAndUnrecognizedSuccessCodeAreNeverSuccess() = runTest {
        for ((content,status) in listOf("not json" to HttpStatusCode.OK, """{"code":0,"data":[]}""" to HttpStatusCode.OK,
            """{"code":10000,"data":[]}""" to HttpStatusCode.InternalServerError, """{"code":10000,"code":10000}""" to HttpStatusCode.OK)) {
            val engine=MockEngine { respond(content,status) }; val wire=transport(engine)
            try { assertFalse(wire.execute(readRequest()).ok) } finally { wire.close(); engine.close() }
        }
    }

    @Test fun serverAuthFailureIsExplicitAndMessageIsSanitized() = runTest {
        val engine=MockEngine { respond("""{"code":"invalid_token","message":"$SYNTHETIC_TOKEN_A","data":null}""",HttpStatusCode.Unauthorized) }
        val wire=transport(engine)
        try { val r=wire.execute(readRequest()); assertTrue(r.auth); assertEquals("AUTH_EXPIRED",r.code); assertEquals("",r.message); assertFalse(r.toString().contains(SYNTHETIC_TOKEN_A)) }
        finally { wire.close(); engine.close() }
    }

    @Test fun multiChunkUtf8ResponseAtLimitKeepsItsLastValue() = runTest {
        val prefix = "{\"code\":10000,\"data\":\""
        val suffix = "结尾\"}"
        val length = KtorAppTransport.MAX_RESPONSE_BYTES - (prefix + suffix).encodeToByteArray().size
        val engine = MockEngine { respond(prefix + "x".repeat(length) + suffix) }
        val wire = transport(engine)
        try {
            val result = wire.execute(readRequest())
            assertTrue(result.ok)
            assertEquals("x".repeat(length) + "结尾", result.data?.jsonPrimitive?.content)
        } finally { wire.close(); engine.close() }
    }

    @Test fun oversizedResponseIsStoppedAtTransportByteLimit() = runTest {
        val engine=MockEngine { respond("x".repeat(KtorAppTransport.MAX_RESPONSE_BYTES+1)) }; val wire=transport(engine)
        try { assertEquals("RESPONSE_SIZE",wire.execute(readRequest()).code) } finally { wire.close(); engine.close() }
    }

    @Test fun unknownEndpointAndWrongMethodHostOrPathNeverReachEngine() = runTest {
        var calls=0; val engine=MockEngine { calls++; respond("{}") }; val wire=transport(engine)
        try {
            for (path in listOf("https://example.invalid","//example.invalid","/../synthetic","/synthetic?x=1","/synthetic\r\n"))
                assertEquals("REQUEST_INVALID",wire.execute(AppRequest("vehicle_list",path,SYNTHETIC_TOKEN_A)).code)
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("unregistered","/v1.0/app/cfmotoserverapp/vehicle/list",SYNTHETIC_TOKEN_A)).code)
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("vehicle_list","/v1.0/app/cfmotoserverapp/vehicle/list",SYNTHETIC_TOKEN_A,method="POST")).code)
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("vehicle_list","/v1.0/app/cfmotoserverapp/vehicle/list",SYNTHETIC_TOKEN_A,h5=true)).code)
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("vehicle_list","/v1.0/app/cfmotoserverapp/vehicle/list",SYNTHETIC_TOKEN_A+"\r\n")).code)
            val body=buildJsonObject { put("synthetic","x".repeat(65536)) }
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("post_publish","/v1.0/social/cfmotoserversocial/commonArticle",SYNTHETIC_TOKEN_A,method="POST",body=body)).code)
            assertEquals(0,calls)
        } finally { wire.close(); engine.close() }
    }

    @Test fun h5SigninAndTireUseTheirDifferentCredentialsAndRawQuery() = runTest {
        val p=SyntheticPlatform(); var calls=0
        val engine=MockEngine { req ->
            calls++; assertEquals("h5.zeehoev.com",req.url.host)
            if (calls==1) assertTrue(req.headers["cfmoto-x-param"]!!.startsWith("appId=synthetic-h5&"))
            else assertTrue(req.headers["cfmoto-x-param"]!!.startsWith("appId=synthetic-app&"))
            respond("""{"code":10000,"data":{}}""")
        }
        val wire=transport(engine,p)
        try {
            assertTrue(wire.execute(AppRequest("signin_prize","/cfmotoservermine/H5/signin/supplementPrize",SYNTHETIC_TOKEN_A,
                mapOf("supplementDate" to "2026-12-08"),h5=true)).ok)
            assertTrue(p.digests.first().second.startsWith("supplementDate=2026-12-08appId=synthetic-h5&"))
            assertTrue(wire.execute(AppRequest("tire_stats_24h","/cfmotoserverapp/H5/vehicle/tire/statistics",SYNTHETIC_TOKEN_A,
                mapOf("vinNo" to SYNTHETIC_VEHICLE,"timePeriodType" to "1"),h5=true)).ok)
            assertEquals(2,calls)
        } finally { wire.close(); engine.close() }
    }

    @Test fun staleGuardDuringSignatureAndAfterResponseRejectsWithoutPublishingData() = runTest {
        var calls=0; var current=true
        val engine=MockEngine { calls++; current=false; respond("""{"code":10000,"data":{"private":true}}""") }
        val wire=transport(engine)
        try {
            val failure=assertFailsWith<AppFailure> { wire.execute(AppRequest("vehicle_list","/v1.0/app/cfmotoserverapp/vehicle/list",SYNTHETIC_TOKEN_A,
                guard={ if (!current) throw AppFailure("STALE_RESULT") })) }
            assertEquals("STALE_RESULT",failure.code); assertEquals(1,calls)
            assertFailsWith<AppFailure> { wire.execute(AppRequest("vehicle_list","/v1.0/app/cfmotoserverapp/vehicle/list",SYNTHETIC_TOKEN_A,
                guard={ throw AppFailure("STALE_RESULT") })) }
            assertEquals(1,calls)
        } finally { wire.close(); engine.close() }
    }

    @Test fun networkFailureIsSingleAttemptAndCancellationRemainsCancellation() = runTest {
        var calls=0; val engine=MockEngine { calls++; error("synthetic transport failure") }; val wire=transport(engine)
        try { assertEquals("NETWORK",wire.execute(readRequest()).code); assertEquals(1,calls) } finally { wire.close(); engine.close() }
        val cancelledEngine=MockEngine { throw CancellationException("synthetic cancellation") }; val cancelledWire=transport(cancelledEngine)
        try { assertFailsWith<CancellationException> { cancelledWire.execute(readRequest()) } } finally { cancelledWire.close(); cancelledEngine.close() }
    }
}
