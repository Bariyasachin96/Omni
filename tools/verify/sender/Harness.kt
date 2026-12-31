// tools/verify/sender/run.sh: FcmSender (the REAL file) against a local stand-in for
// Google's token endpoint and FCM HTTP v1. See run.sh for what each check is.
import com.sachinbaria.easyvoice.sender.FcmSender
import com.sachinbaria.easyvoice.sender.ServiceAccount
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.system.exitProcess

private var problems = 0
private fun check(ok: Boolean, what: String) {
    if (!ok) { problems++; println("PROBLEM: $what") }
}
private fun respond(ex: HttpExchange, code: Int, body: String, type: String = "application/json") {
    val bytes = body.toByteArray()
    ex.responseHeaders.add("Content-Type", type)
    ex.sendResponseHeaders(code, bytes.size.toLong())
    ex.responseBody.use { it.write(bytes) }
}
private fun expectFailure(reason: String, what: String, block: () -> Unit) {
    try {
        block()
        check(false, "$what: no failure")
    } catch (ex: FcmSender.Failure) {
        check(ex.message == reason, "$what: reason was '${ex.message}', not '$reason'")
    }
}
private fun expectRefused(what: String, block: () -> Unit) {
    try {
        block()
        check(false, "$what: accepted")
    } catch (_: Exception) {
    }
}

fun main(args: Array<String>) {
    val work = File(args[0])
    val pem = File(work, "key.pem").readText()
    val pubPem = File(work, "pub.pem").readText()

    var tokenMode = "ok"
    var sendMode = "ok"
    // Where /redirect points. Set in check 5, after the trap server is listening.
    var redirectTo = ""
    var assertion = ""
    var sendBody = ""
    var sendAuth = ""
    var sendPath = ""
    var sendType = ""
    var tokenCalls = 0
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/token") { ex ->
        tokenCalls++
        val form = ex.requestBody.readBytes().decodeToString()
        val params = form.split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
        check(ex.requestMethod == "POST", "token: POST")
        check(ex.requestHeaders.getFirst("Content-Type") == "application/x-www-form-urlencoded", "token: form content type")
        check(params["grant_type"] == "urn:ietf:params:oauth:grant-type:jwt-bearer", "token: grant_type")
        check(params.keys == setOf("grant_type", "assertion"), "token: exactly grant_type and assertion")
        assertion = params["assertion"].orEmpty()
        when (tokenMode) {
            "ok" -> respond(ex, 200, """{"access_token":"tok-123","expires_in":3599,"token_type":"Bearer"}""")
            "grant" -> respond(ex, 400, """{"error":"invalid_grant","error_description":"Invalid JWT Signature."}""")
            else -> respond(ex, 502, "<html>bad gateway</html>", "text/html")
        }
    }
    server.createContext("/v1/") { ex ->
        sendPath = ex.requestURI.path
        sendAuth = ex.requestHeaders.getFirst("Authorization").orEmpty()
        sendType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
        sendBody = ex.requestBody.readBytes().decodeToString()
        check(ex.requestMethod == "POST", "send: POST")
        when (sendMode) {
            "ok" -> respond(ex, 200, """{"name":"projects/easyvoice-test/messages/0:123"}""")
            "unauth" -> respond(ex, 401, """{"error":{"code":401,"message":"Request had invalid authentication credentials.","status":"UNAUTHENTICATED"}}""")
            else -> respond(ex, 404, "<html>not found</html>", "text/html")
        }
    }
    server.createContext("/redirect") { ex ->
        ex.responseHeaders.add("Location", redirectTo)
        ex.sendResponseHeaders(302, -1)
        ex.close()
    }
    server.start()
    val base = "http://127.0.0.1:" + server.address.port
    val keyJson = JSONObject()
        .put("type", "service_account")
        .put("project_id", "easyvoice-test")
        .put("private_key_id", "0123abcd")
        .put("private_key", pem)
        .put("client_email", "sender@easyvoice-test.iam.gserviceaccount.com")
        .put("token_uri", "$base/token")
        .toString()
    val account = ServiceAccount.parse(keyJson)
    check(account.projectId == "easyvoice-test" && account.clientEmail == "sender@easyvoice-test.iam.gserviceaccount.com", "parse: project and account")
    val now = 1_800_000_000L

    // 1. A whole send.
    val id = FcmSender.send(account, "Title ✓ हिंदी", "Body \"quoted\"\nline two", "https://example.com/a?b=c", nowSeconds = now, endpoint = base)
    check(id == "0:123", "send: message id '$id'")
    val parts = assertion.split(".")
    check(parts.size == 3, "jwt: three parts")
    if (parts.size == 3) {
        val dec = Base64.getUrlDecoder()
        val header = JSONObject(dec.decode(parts[0]).decodeToString())
        check(header.optString("alg") == "RS256" && header.optString("typ") == "JWT" && header.length() == 2, "jwt: header $header")
        val claims = JSONObject(dec.decode(parts[1]).decodeToString())
        check(claims.optString("iss") == account.clientEmail, "jwt: iss")
        check(claims.optString("scope") == "https://www.googleapis.com/auth/firebase.messaging", "jwt: scope")
        check(claims.optString("aud") == "$base/token", "jwt: aud is the key's token_uri")
        check(claims.optLong("iat") == now, "jwt: iat")
        check(claims.optLong("exp") - claims.optLong("iat") == 3600L, "jwt: exp is one hour after iat")
        check(claims.length() == 5, "jwt: exactly five claims")
        check(parts.none { it.contains('=') }, "jwt: base64url without padding")
        val pubBase64 = pubPem.substringAfter("-----BEGIN PUBLIC KEY-----").substringBefore("-----END PUBLIC KEY-----")
        val pub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(pubBase64)))
        val signed = Signature.getInstance("SHA256withRSA").run {
            initVerify(pub)
            update((parts[0] + "." + parts[1]).toByteArray())
            verify(dec.decode(parts[2].trimEnd('=')))
        }
        check(signed, "jwt: signature verifies with the public key")
        File(work, "jwt-input.txt").writeText(parts[0] + "." + parts[1])
        File(work, "jwt-sig.bin").writeBytes(dec.decode(parts[2].trimEnd('=')))
    }
    check(sendPath == "/v1/projects/easyvoice-test/messages:send", "send: path $sendPath")
    check(sendAuth == "Bearer tok-123", "send: bearer token")
    check(sendType.startsWith("application/json"), "send: JSON content type")
    val message = JSONObject(sendBody).getJSONObject("message")
    check(message.optString("topic") == "announcements", "send: topic")
    check(!message.has("notification") && !message.has("token") && !message.has("condition"), "send: a data message to the topic only")
    check(message.getJSONObject("android").optString("priority") == "HIGH", "send: android priority HIGH")
    val data = message.getJSONObject("data")
    // THE MODE KEY (2026-12-31): the sender gained one per message and sends it every time, defaulting to
    // "notification". The length is asserted so a new key cannot arrive unread, which is how this assertion went stale
    // the first time.
    check(data.optString("title") == "Title ✓ हिंदी" && data.optString("body") == "Body \"quoted\"\nline two" &&
        data.optString("link") == "https://example.com/a?b=c" && data.optString("mode") == "notification" &&
        data.length() == 4, "send: data $data")

    // 2. No link given: no link key at all.
    FcmSender.send(account, "T", "B", "", nowSeconds = now, endpoint = base)
    check(!JSONObject(sendBody).getJSONObject("message").getJSONObject("data").has("link"), "send: no link key without a link")

    // 2b. THE MODE REACHES THE MESSAGE (2026-12-31): a dialog message says so in its own payload, and the choice is per
    // message - the same sender, the same topic, only the key differs. Without this the parameter is never exercised and
    // a build that ignored it would pass every case above.
    FcmSender.send(account, "T", "B", "", FcmSender.MODE_DIALOG, nowSeconds = now, endpoint = base)
    val dialogData = JSONObject(sendBody).getJSONObject("message").getJSONObject("data")
    check(dialogData.optString("mode") == FcmSender.MODE_DIALOG, "send: a dialog message does not say so: $dialogData")

    // 3. Google's refusals come back as their own reasons.
    tokenMode = "grant"
    val before = tokenCalls
    sendPath = ""
    expectFailure("invalid_grant: Invalid JWT Signature.", "token refused") { FcmSender.send(account, "T", "B", "", nowSeconds = now, endpoint = base) }
    check(tokenCalls == before + 1 && sendPath == "", "token refused: nothing sent")
    tokenMode = "html"
    expectFailure("HTTP 502", "token endpoint HTML") { FcmSender.send(account, "T", "B", "", nowSeconds = now, endpoint = base) }
    tokenMode = "ok"
    sendMode = "unauth"
    expectFailure("UNAUTHENTICATED: Request had invalid authentication credentials.", "send refused") { FcmSender.send(account, "T", "B", "", nowSeconds = now, endpoint = base) }
    sendMode = "html"
    expectFailure("HTTP 404", "send endpoint HTML") { FcmSender.send(account, "T", "B", "", nowSeconds = now, endpoint = base) }
    sendMode = "ok"

    // 4. Key files that are not a usable service account key.
    expectRefused("google-services.json") {
        ServiceAccount.parse("""{"project_info":{"project_id":"easyvoice-test"},"client":[],"configuration_version":"1"}""")
    }
    expectRefused("no private key") { ServiceAccount.parse(JSONObject(keyJson).put("private_key", "").toString()) }
    expectRefused("a broken key") {
        ServiceAccount.parse(JSONObject(keyJson).put("private_key", "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n").toString())
    }
    expectRefused("not JSON") { ServiceAccount.parse("not json") }
    val noUri = ServiceAccount.parse(JSONObject(keyJson).apply { remove("token_uri") }.toString())
    check(noUri.tokenUri == "https://oauth2.googleapis.com/token", "parse: Google's token_uri when the file names none")

    // 5. A REDIRECT IS NOT FOLLOWED, AND THE CREDENTIAL NEVER REACHES THE HOST IT NAMES
    // (2026-12-24). FcmSender.post() posts the only two requests in the app that carry a
    // credential -- the token exchange (the signed assertion is in the body) and the send
    // (Authorization: Bearer) -- and HttpURLConnection follows a redirect by default, keeping
    // the request headers across it. The trap below stands in for "somewhere else": it records
    // every request that reaches it, and none may.
    var trapHits = 0
    val trap = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    trap.createContext("/") { ex -> trapHits++; respond(ex, 200, "{}") }
    trap.start()
    redirectTo = "http://127.0.0.1:" + trap.address.port + "/token"
    val redirected = ServiceAccount.parse(JSONObject(keyJson).put("token_uri", "$base/redirect").toString())
    // THE OUTCOME IS CAUGHT HERE, NOT THROWN: a redirect that IS followed answers the trap with
    // a 200 and no access_token, and the JSON exception that raises would escape main before the
    // two servers below are stopped, leaving the harness hanging instead of red (found by running
    // EV_NEG=redirect, 2026-12-24).
    val redirectOutcome = try {
        FcmSender.send(redirected, "T", "B", "", nowSeconds = now, endpoint = base)
        "no failure"
    } catch (ex: FcmSender.Failure) {
        ex.message
    } catch (ex: Exception) {
        ex.toString()
    }
    check(redirectOutcome == "HTTP 302", "a redirect on the token endpoint: '$redirectOutcome', not 'HTTP 302'")
    check(trapHits == 0, "a redirect was followed: the assertion reached another host ($trapHits request(s))")
    trap.stop(0)

    server.stop(0)
    println(if (problems == 0) "harness: every check passed" else "harness: $problems problem(s)")
    exitProcess(if (problems == 0) 0 else 1)
}
