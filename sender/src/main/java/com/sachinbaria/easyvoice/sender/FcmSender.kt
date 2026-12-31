package com.sachinbaria.easyvoice.sender

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

// SENDING AN ANNOUNCEMENT, as Google documents it (read 2026-12-17):
// 1. Google's OAuth 2.0 for service accounts: a JWT whose header is
//    {"alg":"RS256","typ":"JWT"} and whose claims are iss (the key's client_email),
//    scope, aud (the key's token_uri, https://oauth2.googleapis.com/token), iat and
//    exp ("a maximum of 1 hour after the issued time"), signed with the key's
//    private key (RSA SHA-256), POSTed to token_uri with
//    grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer; the reply carries an
//    access_token.
// 2. FCM HTTP v1: POST https://fcm.googleapis.com/v1/projects/{project_id}/messages:send
//    with that token (scope https://www.googleapis.com/auth/firebase.messaging) and
//    {"message":{"topic":"announcements","data":{...},"android":{"priority":"HIGH"}}}.
//    A data message is NORMAL priority by default ("won't open network connections
//    on a sleeping device"); HIGH is delivered at once. The data keys title, body and
//    link are what Easy Voice's Announcements.show reads; none is reserved ("from",
//    "message_type", "google.*", "gcm.notification.*"). The reply's "name" is
//    projects/{id}/messages/{message id}.
//
// Every heavy part is the platform's: java.security signs, java.util.Base64 encodes,
// HttpURLConnection posts, org.json writes and reads JSON. Google's own Java auth
// library (google-auth-library-oauth2-http) does step 1 for servers; it brings Guava,
// Gson, google-http-client and slf4j, and its README names no Android support -- so
// the few lines of the JWT are written here, each part checked against those documents
// (and the signature against openssl, tools/verify/sender).
class ServiceAccount(val projectId: String, val clientEmail: String, val privateKey: PrivateKey, val tokenUri: String) {
    companion object {
        const val GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token"

        // The JSON file the Firebase console makes (Project settings, Service accounts,
        // Generate new private key).
        @JvmStatic
        fun parse(json: String): ServiceAccount {
            val key = JSONObject(json)
            require(key.optString("type") == "service_account") { "it is not a service account key" }
            val projectId = key.optString("project_id")
            val clientEmail = key.optString("client_email")
            require(projectId.isNotEmpty() && clientEmail.isNotEmpty()) { "it has no project or account" }
            val tokenUri = key.optString("token_uri").ifEmpty { GOOGLE_TOKEN_URI }
            return ServiceAccount(projectId, clientEmail, privateKeyOf(key.optString("private_key")), tokenUri)
        }

        // private_key is PKCS#8 in PEM: base64 between its BEGIN and END lines (the
        // MIME decoder skips the line breaks).
        private fun privateKeyOf(pem: String): PrivateKey {
            require(pem.contains("-----BEGIN PRIVATE KEY-----")) { "it has no private key" }
            val base64 = pem.substringAfter("-----BEGIN PRIVATE KEY-----").substringBefore("-----END PRIVATE KEY-----")
            return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(base64)))
        }
    }
}

object FcmSender {
    const val FCM_ENDPOINT = "https://fcm.googleapis.com"
    const val SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
    // The topic Easy Voice joins (app/.../Announcements.TOPIC).
    const val TOPIC = "announcements"

    // THE TWO WAYS AN ANNOUNCEMENT CAN REACH A PERSON, and the key Easy Voice reads them from.
    const val MODE_NOTIFICATION = "notification"
    const val MODE_DIALOG = "dialog"
    private const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:jwt-bearer"
    private val base64Url = Base64.getUrlEncoder().withoutPadding()

    // A request Google or FCM refused, with its own reason.
    class Failure(val code: Int, message: String) : IOException(message)

    @JvmStatic
    fun assertion(account: ServiceAccount, nowSeconds: Long): String {
        val header = JSONObject().put("alg", "RS256").put("typ", "JWT").toString()
        val claims = JSONObject()
            .put("iss", account.clientEmail)
            .put("scope", SCOPE)
            .put("aud", account.tokenUri)
            .put("iat", nowSeconds)
            .put("exp", nowSeconds + 3600)
            .toString()
        val signingInput = base64Url.encodeToString(header.toByteArray()) + "." + base64Url.encodeToString(claims.toByteArray())
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(account.privateKey)
            update(signingInput.toByteArray())
            sign()
        }
        return signingInput + "." + base64Url.encodeToString(signature)
    }

    @JvmStatic
    fun accessToken(account: ServiceAccount, nowSeconds: Long): String {
        val form = "grant_type=" + URLEncoder.encode(GRANT_TYPE, "UTF-8") +
            "&assertion=" + URLEncoder.encode(assertion(account, nowSeconds), "UTF-8")
        return JSONObject(post(account.tokenUri, "application/x-www-form-urlencoded", form, null)).getString("access_token")
    }

    // Sends one announcement to every Easy Voice user; answers Firebase's message id.
    @JvmStatic
    fun send(
        account: ServiceAccount,
        title: String,
        body: String,
        link: String,
        mode: String = MODE_NOTIFICATION,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
        endpoint: String = FCM_ENDPOINT,
    ): String {
        val token = accessToken(account, nowSeconds)
        // THE WAY IT REACHES PEOPLE IS THE OWNER'S CHOICE PER MESSAGE (2026-12-31): a notification in the shade, or the
        // dialog the next time Easy Voice is open. The key is sent every time rather than only for a dialog, so the
        // message says what it is; Easy Voice treats a missing mode as a notification, so an old build of the app and an
        // old message still behave exactly as they did.
        val data = JSONObject().put("title", title).put("body", body).put("mode", mode)
        if (link.isNotEmpty()) data.put("link", link)
        val message = JSONObject()
            .put("topic", TOPIC)
            .put("data", data)
            .put("android", JSONObject().put("priority", "HIGH"))
        val url = endpoint + "/v1/projects/" + URLEncoder.encode(account.projectId, "UTF-8") + "/messages:send"
        val reply = JSONObject(post(url, "application/json; charset=utf-8", JSONObject().put("message", message).toString(), token))
        return reply.getString("name").substringAfterLast('/')
    }

    private fun post(url: String, type: String, body: String, bearer: String?): String {
        val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            // NO REDIRECTS, ON THE ONLY TWO REQUESTS IN THE APP THAT CARRY A CREDENTIAL
            // (2026-12-24). This one function posts both of them: the token exchange (the signed
            // assertion is in the body) and the send (Authorization: Bearer). HttpURLConnection
            // follows redirects by default and keeps the request headers across one -- it drops a
            // POST body on 301/302/303 and re-sends it on 307/308 -- so a redirect would hand the
            // bearer token, or the assertion, to whatever host the redirect names. Google's two
            // endpoints do not redirect today; this makes "only ever sent to Google" a property of
            // our code rather than of their configuration. A redirect now arrives as
            // Failure(code, reason) instead of being followed.
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Content-Type", type)
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) throw Failure(code, reason(code, text))
            return text
        } finally {
            connection.disconnect()
        }
    }

    // Google API errors are {"error":{"status","message"}}; OAuth errors
    // {"error":"invalid_grant","error_description":...}.
    private fun reason(code: Int, text: String): String = try {
        val reply = JSONObject(text)
        when (val error = reply.opt("error")) {
            is JSONObject -> error.optString("status").ifEmpty { code.toString() } + ": " + error.optString("message")
            is String -> error + reply.optString("error_description").let { if (it.isEmpty()) "" else ": $it" }
            else -> "HTTP $code"
        }
    } catch (_: Exception) {
        "HTTP $code"
    }
}
