package io.github.lswlc33.zeehocoui.data

import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Executes the production Ktor transport solely against MockEngine; no network is opened. */
class AppTransportTest {
    private fun transport(engine: MockEngine, p: SyntheticPlatform = SyntheticPlatform()): KtorAppTransport =
        KtorAppTransport(HttpClient(engine),p,AppProtocolCredentials("synthetic-app","synthetic-secret","synthetic-h5","synthetic-h5-secret"))
    @Test fun actualKtorEncodesUrlButSignsRawQueryAndSendsRequiredHeadersAndExactBody() = runTest {
        val p=SyntheticPlatform();var seen=0
        val body=buildJsonObject { put("synthetic",true) }
        val engine=MockEngine { req ->
            seen++;assertEquals("https",req.url.protocol.name);assertEquals("tapi.zeehoev.com",req.url.host)
            assertEquals("合成 a+b&c",req.url.parameters["z"]);assertNull(req.url.parameters["empty"])
            assertFalse(req.url.toString().contains("合成 "));assertEquals(HttpMethod.Post,req.method)
            assertEquals("Bearer $SYNTHETIC_TOKEN_A",req.headers[HttpHeaders.Authorization])
            assertEquals("0",req.headers["cfmoto-x-sign-type"]);assertEquals("2",req.headers["interfaceversion"])
            assertEquals("7f0042",req.headers["cfmoto-x-sign"]);assertEquals(body.toString(),(req.body as TextContent).text)
            respond("""{"code":10000,"data":{"synthetic":true}}""",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
        }
        val wire=transport(engine,p)
        try {
            val result=wire.execute(AppRequest("synthetic","/synthetic/path",SYNTHETIC_TOKEN_A,mapOf("z" to "合成 a+b&c","empty" to ""),"POST",body))
            assertTrue(result.ok);assertEquals(1,seen);assertTrue(p.digests.first().second.startsWith("z=合成 a+b&c"+body))
        } finally { wire.close();engine.close() }
    }
    @Test fun redirectIsRejectedWithoutFollowingOrRetrying() = runTest {
        var calls=0;val engine=MockEngine { calls++;respond("",HttpStatusCode.Found,headersOf(HttpHeaders.Location,"https://example.invalid/synthetic")) }
        val wire=transport(engine)
        try { val r=wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A));assertFalse(r.ok);assertEquals("HTTP_REDIRECT",r.code);assertEquals(1,calls) }
        finally { wire.close();engine.close() }
    }
    @Test fun malformedJsonHttpErrorAndUnrecognizedSuccessCodeAreNeverSuccess() = runTest {
        val cases=listOf("not json" to HttpStatusCode.OK,"""{"code":0,"data":[]}""" to HttpStatusCode.OK,
            """{"code":10000,"data":[]}""" to HttpStatusCode.InternalServerError,"""{"code":10000,"code":10000}""" to HttpStatusCode.OK)
        for ((content,status) in cases) {
            val engine=MockEngine { respond(content,status) };val wire=transport(engine)
            try { assertFalse(wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A)).ok) } finally { wire.close();engine.close() }
        }
    }
    @Test fun serverAuthFailureIsExplicitAndMessageIsSanitized() = runTest {
        val engine=MockEngine { respond("""{"code":"invalid_token","message":"$SYNTHETIC_TOKEN_A","data":null}""",HttpStatusCode.Unauthorized) }
        val wire=transport(engine)
        try { val r=wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A));assertTrue(r.auth);assertEquals("AUTH_EXPIRED",r.code);assertEquals("",r.message);assertFalse(r.toString().contains(SYNTHETIC_TOKEN_A)) }
        finally { wire.close();engine.close() }
    }
    @Test fun oversizedResponseIsStoppedAtTransportByteLimit() = runTest {
        val engine=MockEngine { respond("x".repeat(KtorAppTransport.MAX_RESPONSE_BYTES+1)) };val wire=transport(engine)
        try { val r=wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A));assertEquals("RESPONSE_SIZE",r.code);assertFalse(r.ok) }
        finally { wire.close();engine.close() }
    }
    @Test fun invalidPathOrHeaderAndOversizedBodyNeverReachEngine() = runTest {
        var calls=0;val engine=MockEngine { calls++;respond("{}") };val wire=transport(engine)
        try {
            for (path in listOf("https://example.invalid","//example.invalid","/../synthetic","/synthetic?x=1","/synthetic\r\n"))
                assertEquals("REQUEST_INVALID",wire.execute(AppRequest("synthetic",path,SYNTHETIC_TOKEN_A)).code)
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A+"\r\n")).code)
            val body=buildJsonObject { put("synthetic","x".repeat(65536)) }
            assertEquals("REQUEST_INVALID",wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A,body=body)).code)
            assertEquals(0,calls)
        } finally { wire.close();engine.close() }
    }
    @Test fun networkFailureIsSingleAttemptAndCancellationRemainsCancellation() = runTest {
        var calls=0;val engine=MockEngine { calls++;error("synthetic transport failure") };val wire=transport(engine)
        try { assertEquals("NETWORK",wire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A)).code);assertEquals(1,calls) }
        finally { wire.close();engine.close() }
        val cancelledEngine=MockEngine { throw CancellationException("synthetic cancellation") };val cancelledWire=transport(cancelledEngine)
        try { assertFailsWith<CancellationException> { cancelledWire.execute(AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A)) } }
        finally { cancelledWire.close();cancelledEngine.close() }
    }
}
