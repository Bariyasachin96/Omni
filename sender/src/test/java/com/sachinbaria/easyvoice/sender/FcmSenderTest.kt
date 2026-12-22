package com.sachinbaria.easyvoice.sender

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// THE ANNOUNCEMENT SENDER'S TWO DANGEROUS LINES, ON A KEY THIS TEST MAKES.
//
// The sender app signs a JWT with the owner's Firebase service-account key and
// posts it to Google for a token. Nothing about that is forgiving: a wrong claim
// is refused by Google, a wrong signature is refused by Google, and the failure
// arrives as a 400 that says only "invalid_grant". So the two things that can be
// checked without the network are checked here, on a key pair the test generates
// itself: that a service-account JSON is read the way the Firebase console writes
// it, and that the assertion really is a signed RS256 JWT with the claims Google
// documents (iss, scope, aud, iat, exp).
//
// Pure JVM: java.security signs, java.util.Base64 encodes, org.json reads. No
// device, no network, no real key.
class FcmSenderTest {

    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun pem(key: KeyPair = keyPair): String =
        "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(key.private.encoded) +
            "\n-----END PRIVATE KEY-----\n"

    private fun accountJson(
        type: String = "service_account",
        projectId: String = "easyvoice-test",
        clientEmail: String = "sender@easyvoice-test.iam.gserviceaccount.com",
        privateKey: String = pem(),
        tokenUri: String = "https://oauth2.googleapis.com/token",
    ): String = JSONObject()
        .put("type", type)
        .put("project_id", projectId)
        .put("private_key_id", "0123456789abcdef")
        .put("private_key", privateKey)
        .put("client_email", clientEmail)
        .put("client_id", "1234567890")
        .put("auth_uri", "https://accounts.google.com/o/oauth2/auth")
        .put("token_uri", tokenUri)
        .put("auth_provider_x509_cert_url", "https://www.googleapis.com/oauth2/v1/certs")
        .put("client_x509_cert_url", "https://www.googleapis.com/robot/v1/metadata/x509/sender")
        .toString()

    // ---- reading the console's key file -----------------------------------

    @Test
    fun theConsoleKeyFileIsReadWhole() {
        val account = ServiceAccount.parse(accountJson())
        assertEquals("easyvoice-test", account.projectId)
        assertEquals("sender@easyvoice-test.iam.gserviceaccount.com", account.clientEmail)
        assertEquals("https://oauth2.googleapis.com/token", account.tokenUri)
        assertEquals("RSA", account.privateKey.algorithm)
    }

    @Test
    fun aKeyFileWithNoTokenUriUsesGoogles() {
        val json = JSONObject(accountJson()).apply { remove("token_uri") }.toString()
        assertEquals(ServiceAccount.GOOGLE_TOKEN_URI, ServiceAccount.parse(json).tokenUri)
    }

    @Test
    fun aFileThatIsNotAServiceAccountIsRefused() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            ServiceAccount.parse(accountJson(type = "authorized_user"))
        }
        assertEquals("it is not a service account key", error.message)
    }

    @Test
    fun aFileWithNoProjectOrAccountIsRefused() {
        assertEquals(
            "it has no project or account",
            assertThrows(IllegalArgumentException::class.java) { ServiceAccount.parse(accountJson(projectId = "")) }.message,
        )
        assertEquals(
            "it has no project or account",
            assertThrows(IllegalArgumentException::class.java) { ServiceAccount.parse(accountJson(clientEmail = "")) }.message,
        )
    }

    @Test
    fun aFileWithNoPrivateKeyIsRefused() {
        assertEquals(
            "it has no private key",
            assertThrows(IllegalArgumentException::class.java) { ServiceAccount.parse(accountJson(privateKey = "")) }.message,
        )
        // A body that is not a key at all is refused by the decoder, with its
        // own message -- the point is that it throws here and not at send time.
        assertThrows(IllegalArgumentException::class.java) {
            ServiceAccount.parse(accountJson(privateKey = "-----BEGIN PRIVATE KEY-----\nnot base64\n-----END PRIVATE KEY-----\n"))
        }
    }

    // ---- the assertion Google is asked to trust ---------------------------

    @Test
    fun theAssertionIsAThreePartJwt() {
        val jwt = FcmSender.assertion(ServiceAccount.parse(accountJson()), 1_700_000_000L)
        assertEquals("header.claims.signature", 3, jwt.split(".").size)
    }

    @Test
    fun theHeaderSaysHowItIsSigned() {
        val jwt = FcmSender.assertion(ServiceAccount.parse(accountJson()), 1_700_000_000L)
        val header = JSONObject(decode(jwt.split(".")[0]))
        assertEquals("RS256", header.getString("alg"))
        assertEquals("JWT", header.getString("typ"))
    }

    @Test
    fun theClaimsAreTheOnesGoogleChecks() {
        val now = 1_700_000_000L
        val jwt = FcmSender.assertion(ServiceAccount.parse(accountJson()), now)
        val claims = JSONObject(decode(jwt.split(".")[1]))
        assertEquals("the account is the issuer", "sender@easyvoice-test.iam.gserviceaccount.com", claims.getString("iss"))
        assertEquals("the Firebase messaging scope", FcmSender.SCOPE, claims.getString("scope"))
        assertEquals("the token endpoint is the audience", "https://oauth2.googleapis.com/token", claims.getString("aud"))
        assertEquals("issued now", now, claims.getLong("iat"))
        assertEquals("valid for an hour", now + 3600, claims.getLong("exp"))
    }

    @Test
    fun theSignatureVerifiesWithTheAccountsOwnPublicKey() {
        val account = ServiceAccount.parse(accountJson())
        val jwt = FcmSender.assertion(account, 1_700_000_000L)
        val parts = jwt.split(".")
        val verifier = Signature.getInstance("SHA256withRSA").apply {
            initVerify(keyPair.public)
            update((parts[0] + "." + parts[1]).toByteArray())
        }
        assertTrue("the signature is over header.claims", verifier.verify(decodeBytes(parts[2])))
    }

    @Test
    fun anotherKeyDoesNotVerifyIt() {
        val account = ServiceAccount.parse(accountJson())
        val jwt = FcmSender.assertion(account, 1_700_000_000L)
        val parts = jwt.split(".")
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val verifier = Signature.getInstance("SHA256withRSA").apply {
            initVerify(other.public)
            update((parts[0] + "." + parts[1]).toByteArray())
        }
        assertTrue("a different key cannot verify it", !verifier.verify(decodeBytes(parts[2])))
    }

    @Test
    fun twoAssertionsForTheSameSecondAreIdenticalAndADifferentSecondIsNot() {
        val account = ServiceAccount.parse(accountJson())
        assertEquals(FcmSender.assertion(account, 1_700_000_000L), FcmSender.assertion(account, 1_700_000_000L))
        assertNotEquals(FcmSender.assertion(account, 1_700_000_000L), FcmSender.assertion(account, 1_700_000_001L))
    }

    @Test
    fun theTopicIsTheOneTheAppJoined() {
        // app/.../Announcements.TOPIC has to be the same string, or an
        // announcement is published to a topic no phone is listening on.
        assertEquals("announcements", FcmSender.TOPIC)
    }

    private fun decode(part: String): String = decodeBytes(part).decodeToString()

    private fun decodeBytes(part: String): ByteArray = Base64.getUrlDecoder().decode(part)
}
