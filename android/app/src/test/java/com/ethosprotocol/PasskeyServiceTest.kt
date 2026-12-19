package com.ethosprotocol

import android.app.Activity
import androidx.credentials.*
import com.ethosprotocol.api.ApiCallFailedException
import com.ethosprotocol.api.ApiClient
import com.ethosprotocol.api.ApiResult
import com.ethosprotocol.api.TokenProvider
import com.ethosprotocol.models.AuthChallenge
import com.ethosprotocol.models.AuthToken
import com.ethosprotocol.models.PasskeyRegisterRequest
import com.ethosprotocol.models.PasskeyVerifyRequest
import com.ethosprotocol.services.CredentialManagerFactory
import com.ethosprotocol.services.PasskeyService
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [PasskeyService] (#95).
 *
 * [CredentialManager] is injected via [CredentialManagerFactory] so these tests run on the
 * JVM without Robolectric.  The [Activity] parameter is only forwarded to the factory and
 * manager; tests pass a MockK relaxed mock for it.
 *
 * Coverage:
 *   - register: success path (challenge → createCredential → registerPasskey)
 *   - register: CredentialManager throws → Result.isFailure, registerPasskey not called
 *   - register: getChallenge returns NetworkUnavailable → Result.isFailure
 *   - register: registerPasskey returns ApiResult.Error → Result.isFailure
 *   - authenticate: success path → tokenProvider.token is set
 *   - authenticate: getChallenge NetworkUnavailable → Result.isFailure, token unchanged
 *   - authenticate: getCredential throws → Result.isFailure, token unchanged
 *   - authenticate: verifyPasskey ApiResult.Error → Result.isFailure, token unchanged
 *   - authenticate: verifyPasskey NetworkUnavailable → Result.isFailure, token unchanged
 *   - requireSuccess: Success → returns data
 *   - requireSuccess: Error → throws with message
 *   - requireSuccess: NetworkUnavailable → throws with "No network connection"
 */
class PasskeyServiceTest {

    // ── mocks ─────────────────────────────────────────────────────────────────
    private val mockApiClient: ApiClient = mockk()
    private val mockCredentialManager: CredentialManager = mockk()
    private val mockActivity: Activity = mockk(relaxed = true)

    /** In-memory token holder matching the real [TokenProvider] contract. */
    private val tokenProvider = object : TokenProvider {
        override var token: String? = null
        override fun clear() { token = null }
    }

    private lateinit var service: PasskeyService

    // ── test data ─────────────────────────────────────────────────────────────

    private val fakeChallenge = AuthChallenge(
        challenge = "ch4ll3ng3==",
        expiresAt = "2099-01-01T00:00:00Z"
    )
    private val fakeToken = AuthToken(
        token = "jwt.token.value",
        expiresAt = "2099-01-01T00:00:00Z"
    )

    // extractCosePublicKey() actually base64url-decodes and CBOR-parses attestationObject,
    // so the fixture needs to be real CBOR bytes (via CborTestUtils), not a placeholder
    // string — a bogus string fails to decode before registerPasskey() is ever reached.
    private val fakeCoseKey = cborEs256CoseKey(x = ByteArray(32) { 0x11 }, y = ByteArray(32) { 0x22 })
    private val fakeAttestationObject = cborAttestationObject(
        cborAuthData(credentialId = byteArrayOf(0xCA.toByte(), 0xFE.toByte()), coseKeyBytes = fakeCoseKey)
    )
    private val fakeCoseKeyBase64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(fakeCoseKey)
    private val fakeAttestationObjectBase64 =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(fakeAttestationObject)

    /** Minimal valid WebAuthn registration response JSON. */
    private val fakeRegistrationJson = """
        {
          "id": "credential-id-reg",
          "response": {
            "attestationObject": "$fakeAttestationObjectBase64",
            "clientDataJSON": "client-data-base64"
          }
        }
    """.trimIndent()

    /** Minimal valid WebAuthn authentication response JSON. */
    private val fakeAuthJson = """
        {
          "id": "credential-id-auth",
          "response": {
            "clientDataJSON": "client-data-base64",
            "signature": "sig-base64"
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        val factory = CredentialManagerFactory { mockCredentialManager }
        service = PasskeyService(mockApiClient, tokenProvider, factory)
    }

    // ── register ─────────────────────────────────────────────────────────────

    @Test
    fun register_success_callsRegisterPasskeyWithCorrectFields() = runTest {
        val fakeRegResponse = mockk<CreatePublicKeyCredentialResponse> {
            every { registrationResponseJson } returns fakeRegistrationJson
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } returns fakeRegResponse
        coEvery { mockApiClient.registerPasskey(any()) } returns ApiResult.Success(fakeToken)

        val result = service.register(mockActivity, "alice")

        assertTrue("Expected success", result.isSuccess)

        val slot = slot<PasskeyRegisterRequest>()
        coVerify { mockApiClient.registerPasskey(capture(slot)) }
        assertEquals("credential-id-reg",  slot.captured.credentialId)
        assertEquals(fakeCoseKeyBase64,    slot.captured.publicKey)
        assertEquals("client-data-base64", slot.captured.clientDataJson)
    }

    @Test
    fun register_getChallengeNetworkError_returnsFailure_credentialManagerNotCalled() = runTest {
        coEvery { mockApiClient.getChallenge() } returns ApiResult.NetworkUnavailable

        val result = service.register(mockActivity, "alice")

        assertTrue("Expected failure", result.isFailure)
        assertEquals("No network connection", result.exceptionOrNull()?.message)
        coVerify(exactly = 0) { mockCredentialManager.createCredential(any(), any()) }
        coVerify(exactly = 0) { mockApiClient.registerPasskey(any()) }
    }

    @Test
    fun register_credentialManagerThrows_returnsFailure_registerPasskeyNotCalled() = runTest {
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } throws
            RuntimeException("biometric cancelled")

        val result = service.register(mockActivity, "alice")

        assertTrue("Expected failure", result.isFailure)
        coVerify(exactly = 0) { mockApiClient.registerPasskey(any()) }
    }

    @Test
    fun register_registerPasskeyApiError_returnsFailure() = runTest {
        val fakeRegResponse = mockk<CreatePublicKeyCredentialResponse> {
            every { registrationResponseJson } returns fakeRegistrationJson
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } returns fakeRegResponse
        coEvery { mockApiClient.registerPasskey(any()) } returns ApiResult.Error("Forbidden", 403)

        val result = service.register(mockActivity, "alice")

        assertTrue("Expected failure", result.isFailure)
        assertEquals("Forbidden", result.exceptionOrNull()?.message)
    }

    // ── register: cancellation during the ceremony (#924) ──────────────────────

    @Test
    fun register_cancellationFromCredentialManager_propagatesRatherThanFailure() = runTest {
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } throws
            CancellationException("screen left during passkey prompt")

        var propagated: CancellationException? = null
        try {
            service.register(mockActivity, "alice")
            fail("Expected CancellationException to propagate out of register(), not be wrapped in Result.failure")
        } catch (e: CancellationException) {
            propagated = e
        }

        assertNotNull(propagated)
        coVerify(exactly = 0) { mockApiClient.registerPasskey(any()) }
    }

    // ── register: no biometric hardware available (#210) ───────────────────────

    @Test
    fun register_noCreateOptionAvailable_returnsFailureWithBiometricFallbackCopy() = runTest {
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } throws
            androidx.credentials.exceptions.CreateCredentialNoCreateOptionException()

        val result = service.register(mockActivity, "alice")

        assertTrue("Expected failure", result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected guidance to enroll a biometric: $message",
            message.contains("biometric", ignoreCase = true))
        assertTrue("Expected guidance about a device PIN/passcode fallback: $message",
            message.contains("PIN", ignoreCase = true) || message.contains("passcode", ignoreCase = true))
        coVerify(exactly = 0) { mockApiClient.registerPasskey(any()) }
    }

    // ── authenticate ─────────────────────────────────────────────────────────

    @Test
    fun authenticate_success_setsTokenOnTokenProvider() = runTest {
        val fakeCredential = mockk<PublicKeyCredential> {
            every { authenticationResponseJson } returns fakeAuthJson
        }
        val fakeGetResp = mockk<GetCredentialResponse> {
            every { credential } returns fakeCredential
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.getCredential(mockActivity, any<GetCredentialRequest>()) } returns fakeGetResp
        coEvery { mockApiClient.verifyPasskey(any()) } returns ApiResult.Success(fakeToken)

        val result = service.authenticate(mockActivity)

        assertTrue("Expected success", result.isSuccess)
        assertEquals("jwt.token.value", tokenProvider.token)

        val slot = slot<PasskeyVerifyRequest>()
        coVerify { mockApiClient.verifyPasskey(capture(slot)) }
        assertEquals("credential-id-auth",  slot.captured.credentialId)
        assertEquals("client-data-base64",  slot.captured.clientDataJson)
        assertEquals("sig-base64",          slot.captured.signature)
    }

    @Test
    fun authenticate_getChallengeNetworkError_returnsFailure_tokenUnchanged() = runTest {
        tokenProvider.token = "old-token"
        coEvery { mockApiClient.getChallenge() } returns ApiResult.NetworkUnavailable

        val result = service.authenticate(mockActivity)

        assertTrue("Expected failure", result.isFailure)
        assertEquals("No network connection", result.exceptionOrNull()?.message)
        assertEquals("old-token", tokenProvider.token)
        coVerify(exactly = 0) { mockCredentialManager.getCredential(any(), any<GetCredentialRequest>()) }
    }

    @Test
    fun authenticate_credentialManagerThrows_returnsFailure_tokenUnchanged() = runTest {
        tokenProvider.token = "old-token"
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.getCredential(mockActivity, any<GetCredentialRequest>()) } throws
            RuntimeException("no credentials available")

        val result = service.authenticate(mockActivity)

        assertTrue("Expected failure", result.isFailure)
        assertEquals("old-token", tokenProvider.token)
        coVerify(exactly = 0) { mockApiClient.verifyPasskey(any()) }
    }

    @Test
    fun authenticate_verifyPasskeyApiError_returnsFailure_tokenUnchanged() = runTest {
        tokenProvider.token = "old-token"
        val fakeCredential = mockk<PublicKeyCredential> {
            every { authenticationResponseJson } returns fakeAuthJson
        }
        val fakeGetResp = mockk<GetCredentialResponse> {
            every { credential } returns fakeCredential
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.getCredential(mockActivity, any<GetCredentialRequest>()) } returns fakeGetResp
        coEvery { mockApiClient.verifyPasskey(any()) } returns ApiResult.Error("Invalid signature", 401)

        val result = service.authenticate(mockActivity)

        assertTrue("Expected failure", result.isFailure)
        assertEquals("Invalid signature", result.exceptionOrNull()?.message)
        assertEquals("old-token", tokenProvider.token)
    }

    @Test
    fun authenticate_verifyPasskeyNetworkError_returnsFailure_tokenUnchanged() = runTest {
        tokenProvider.token = "old-token"
        val fakeCredential = mockk<PublicKeyCredential> {
            every { authenticationResponseJson } returns fakeAuthJson
        }
        val fakeGetResp = mockk<GetCredentialResponse> {
            every { credential } returns fakeCredential
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.getCredential(mockActivity, any<GetCredentialRequest>()) } returns fakeGetResp
        coEvery { mockApiClient.verifyPasskey(any()) } returns ApiResult.NetworkUnavailable

        val result = service.authenticate(mockActivity)

        assertTrue("Expected failure", result.isFailure)
        assertEquals("old-token", tokenProvider.token)
    }

    // ── authenticate: cancellation during the ceremony (#924) ──────────────────

    @Test
    fun authenticate_cancellationFromCredentialManager_propagatesRatherThanFailure() = runTest {
        tokenProvider.token = "old-token"
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.getCredential(mockActivity, any<GetCredentialRequest>()) } throws
            CancellationException("screen left during passkey prompt")

        var propagated: CancellationException? = null
        try {
            service.authenticate(mockActivity)
            fail("Expected CancellationException to propagate out of authenticate(), not be wrapped in Result.failure")
        } catch (e: CancellationException) {
            propagated = e
        }

        assertNotNull(propagated)
        assertEquals("old-token", tokenProvider.token)
        coVerify(exactly = 0) { mockApiClient.verifyPasskey(any()) }
    }

    // ── recoverAccount (#211 — expired recovery token) ──────────────────────────

    @Test
    fun recoverAccount_success_callsCompleteRecoveryWithCorrectFields() = runTest {
        val fakeRegResponse = mockk<CreatePublicKeyCredentialResponse> {
            every { registrationResponseJson } returns fakeRegistrationJson
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } returns fakeRegResponse
        coEvery { mockApiClient.completeRecovery(any()) } returns ApiResult.Success(Unit)

        val result = service.recoverAccount(mockActivity, "alice", "recovery-token-123")

        assertTrue("Expected success", result.isSuccess)
        val slot = slot<com.ethosprotocol.models.RecoveryCompleteRequest>()
        coVerify { mockApiClient.completeRecovery(capture(slot)) }
        assertEquals("recovery-token-123", slot.captured.recoveryToken)
        assertEquals("credential-id-reg", slot.captured.credentialId)
    }

    @Test
    fun recoverAccount_expiredRecoveryToken_returnsFailureWithServerMessage_notGenericFailure() = runTest {
        val fakeRegResponse = mockk<CreatePublicKeyCredentialResponse> {
            every { registrationResponseJson } returns fakeRegistrationJson
        }
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } returns fakeRegResponse
        coEvery { mockApiClient.completeRecovery(any()) } returns
            ApiResult.Error("Your recovery code has expired. Please request a new one.", 401)

        val result = service.recoverAccount(mockActivity, "alice", "expired-token")

        assertTrue("Expected failure", result.isFailure)
        assertEquals(
            "Your recovery code has expired. Please request a new one.",
            result.exceptionOrNull()?.message
        )
        assertEquals(401, (result.exceptionOrNull() as? ApiCallFailedException)?.code)
    }

    @Test
    fun recoverAccount_getChallengeNetworkError_returnsFailure_completeRecoveryNotCalled() = runTest {
        coEvery { mockApiClient.getChallenge() } returns ApiResult.NetworkUnavailable

        val result = service.recoverAccount(mockActivity, "alice", "recovery-token-123")

        assertTrue("Expected failure", result.isFailure)
        coVerify(exactly = 0) { mockApiClient.completeRecovery(any()) }
    }

    // ── recoverAccount: cancellation during the ceremony (#924) ────────────────

    @Test
    fun recoverAccount_cancellationFromCredentialManager_propagatesRatherThanFailure() = runTest {
        coEvery { mockApiClient.getChallenge() } returns ApiResult.Success(fakeChallenge)
        coEvery { mockCredentialManager.createCredential(mockActivity, any()) } throws
            CancellationException("screen left during passkey prompt")

        var propagated: CancellationException? = null
        try {
            service.recoverAccount(mockActivity, "alice", "recovery-token-123")
            fail("Expected CancellationException to propagate out of recoverAccount(), not be wrapped in Result.failure")
        } catch (e: CancellationException) {
            propagated = e
        }

        assertNotNull(propagated)
        coVerify(exactly = 0) { mockApiClient.completeRecovery(any()) }
    }

    // ── requireSuccess error mapping ──────────────────────────────────────────

    @Test
    fun requireSuccess_success_returnsData() {
        assertEquals("hello", service.requireSuccess(ApiResult.Success("hello")))
    }

    @Test(expected = ApiCallFailedException::class)
    fun requireSuccess_apiError_throwsWithMessage() {
        service.requireSuccess(ApiResult.Error("Something went wrong", 500))
    }

    @Test
    fun requireSuccess_apiError_exceptionHasCorrectMessage() {
        val ex = runCatching {
            service.requireSuccess(ApiResult.Error("Bad request", 400))
        }.exceptionOrNull()
        assertEquals("Bad request", ex?.message)
    }

    @Test(expected = ApiCallFailedException::class)
    fun requireSuccess_networkUnavailable_throws() {
        service.requireSuccess(ApiResult.NetworkUnavailable)
    }

    @Test
    fun requireSuccess_networkUnavailable_exceptionMessage() {
        val ex = runCatching {
            service.requireSuccess(ApiResult.NetworkUnavailable)
        }.exceptionOrNull()
        assertEquals("No network connection", ex?.message)
    }
}
