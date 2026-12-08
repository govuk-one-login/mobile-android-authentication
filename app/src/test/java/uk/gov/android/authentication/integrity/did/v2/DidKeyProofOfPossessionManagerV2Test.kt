package uk.gov.android.authentication.integrity.did.v2

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.given
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.AccessControlLevel
import uk.gov.android.authentication.integrity.keymanager.SignRequest
import uk.gov.android.authentication.integrity.keymanager.SignedData
import uk.gov.android.authentication.integrity.keymanager.v2.KeyPairManagerV2
import uk.gov.android.authentication.integrity.pop.ProofOfPossessionGenerator
import uk.gov.android.authentication.integrity.pop.ProofOfPossessionGenerator.getUrlSafeNoPaddingBase64

class DidKeyProofOfPossessionManagerV2Test {
    private val keyPairManager: KeyPairManagerV2 = mock()
    private val popGenerator: ProofOfPossessionGenerator = mock()
    private val authHandler: BiometricAuthHandler = mock()
    private val promptConfig: BiometricAuthHandler.PromptConfig = mock()
    private lateinit var manager: DidKeyProofOfPossessionManagerV2

    @BeforeEach
    fun setUp() {
        manager = DidKeyProofOfPossessionManagerV2Impl(keyPairManager, popGenerator, promptConfig)
    }

    @Test
    fun `generatePoP signs with the requested access control level`() = runTest {
        setupMocks()

        val result = manager.generatePoP(
            authHandler = authHandler,
            accessControlLevel = AccessControlLevel.PASSCODE,
            alias = ALIAS,
            aud = "https://example.com",
            nonce = "test-nonce",
            iss = ISS,
        )

        val captor = argumentCaptor<Array<SignRequest>>()
        verify(keyPairManager).authenticateAndSign(
            *captor.capture(),
            accessControlLevel = eq(AccessControlLevel.PASSCODE),
            promptConfig = any(),
            authHandler = any(),
        )
        assertEquals(ALIAS, captor.firstValue[0].keyAlias)
        assertEquals("" + UNSIGNED_JWT + "." + "${getUrlSafeNoPaddingBase64(SIGNATURE)}", result)
    }

    @Test
    fun `generatePoP builds the DID key from the public key coordinates`() = runTest {
        setupMocks()

        manager.generatePoP(authHandler, AccessControlLevel.PASSCODE, ALIAS, "aud", "nonce", ISS)

        val kidCaptor = argumentCaptor<String>()
        verify(popGenerator).createBase64DidKeyPoP(kidCaptor.capture(), any(), any(), any())
        assert(kidCaptor.firstValue.startsWith("did:key:z"))
    }

    @Test
    fun `generatePoP propagates OPEN rejection from the key manager`() = runTest {
        setupMocks()
        given(
            keyPairManager.authenticateAndSign(
                anyVararg(),
                accessControlLevel = eq(AccessControlLevel.OPEN),
                promptConfig = any(),
                authHandler = any(),
            ),
        ).willThrow(IllegalArgumentException("OPEN not allowed"))

        assertThrows<IllegalArgumentException> {
            manager.generatePoP(authHandler, AccessControlLevel.OPEN, ALIAS, "aud", "nonce", ISS)
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeBase64(bytes: ByteArray): String =
        Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(bytes)

    private suspend fun setupMocks() {
        given(keyPairManager.getPublicKeyCoordinates(any()))
            .willReturn(
                Pair(encodeBase64(ByteArray(32) { 1 }), encodeBase64(ByteArray(32) { 2 })),
            )
        given(popGenerator.createBase64DidKeyPoP(any(), any(), any(), any()))
            .willReturn("header.payload")
        given(
            keyPairManager.authenticateAndSign(
                anyVararg(),
                accessControlLevel = any(),
                promptConfig = any(),
                authHandler = any(),
            ),
        ).willReturn(listOf(SignedData(ALIAS, SIGNATURE)))
    }

    companion object {
        private const val ALIAS = "test-alias"
        private const val ISS = "urn:fdc:gov:uk:test-iss"
        private const val UNSIGNED_JWT = "header.payload"
        private val SIGNATURE = byteArrayOf(1, 2, 3, 4, 5)
    }
}
