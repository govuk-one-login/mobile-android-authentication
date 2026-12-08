package uk.gov.android.authentication.integrity.keymanager.v2

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SignatureException
import java.security.cert.Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Collections
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.given
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthException
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.AccessControlLevel
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.PromptConfig
import uk.gov.android.authentication.integrity.keymanager.KeySigningException
import uk.gov.android.authentication.integrity.keymanager.SignRequest
import uk.gov.logging.api.v3.MemorisedLogger

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalEncodingApi::class)
class AndroidKeyPairManagerV2Test {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val logger = MemorisedLogger()
    private val keyStore: KeyStore = mock()
    private val keyPairGenerator: KeyPairGenerator = mock()
    private val keyPairManager =
        AndroidKeyPairManagerV2.createForTesting(
            logger = logger,
            userAuthRequired = true,
            keyStore = keyStore,
            keyPairGenerator = keyPairGenerator,
            mainDispatcher = testDispatcher,
        )

    @Test
    fun `getPublicKey - returns public key of existing key`() {
        val alias = "test-alias"
        given(keyStore.containsAlias(alias)).willReturn(true)
        val certificate: Certificate = mock()
        given(certificate.publicKey)
            .willReturn(KeyPairGenerator.getInstance("EC").generateKeyPair().public)
        given(keyStore.getCertificate(alias)).willReturn(certificate)

        keyPairManager.getPublicKey(alias)

        assertEquals("alias: $alias - get public key", logger[0].message)
    }

    @Test
    fun `getPublicKey - creates new key when key does not exist`() {
        val alias = "test-alias"
        given(keyStore.containsAlias(alias)).willReturn(false)
        val certificate: Certificate = mock()
        given(certificate.publicKey)
            .willReturn(KeyPairGenerator.getInstance("EC").generateKeyPair().public)
        given(keyStore.getCertificate(alias)).willReturn(certificate)

        keyPairManager.getPublicKey(alias)

        assertEquals("alias: $alias - create new POP key", logger[0].message)
    }

    @Test
    fun `getPublicKeyCoordinates - returns base64url x and y of the public key`() {
        val alias = "test-alias"
        val publicKey = generateP256KeyPair().public as ECPublicKey
        val certificate: Certificate = mock()
        given(keyStore.containsAlias(alias)).willReturn(true)
        given(certificate.publicKey).willReturn(publicKey)
        given(keyStore.getCertificate(alias)).willReturn(certificate)

        val (x, y) = keyPairManager.getPublicKeyCoordinates(alias)

        val decoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val xBytes = decoder.decode(x)
        val yBytes = decoder.decode(y)
        assertEquals(COORDINATE_LENGTH, xBytes.size)
        assertEquals(COORDINATE_LENGTH, yBytes.size)
        assertEquals(publicKey.w.affineX, BigInteger(1, xBytes))
        assertEquals(publicKey.w.affineY, BigInteger(1, yBytes))
        assertFalse(x.contains("=") || x.contains("+") || x.contains("/"))
        assertFalse(y.contains("=") || y.contains("+") || y.contains("/"))
    }

    @Test
    fun `getPublicKeyCoordinates - creates the key when it does not exist`() {
        val alias = "test-alias"
        val certificate: Certificate = mock()
        given(keyStore.containsAlias(alias)).willReturn(false)
        given(certificate.publicKey).willReturn(generateP256KeyPair().public)
        given(keyStore.getCertificate(alias)).willReturn(certificate)

        keyPairManager.getPublicKeyCoordinates(alias)

        assertEquals("alias: $alias - create new POP key", logger[0].message)
    }

    private fun generateP256KeyPair() = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()

    @Test
    fun `deleteKeyFor - when alias exists in keystore`() {
        val alias = "test-alias"
        given(keyStore.containsAlias(alias)).willReturn(true)

        keyPairManager.deleteKeyFor(alias)

        assertEquals("alias: $alias - deleted", logger[0].message)
    }

    @Test
    fun `deleteKeyFor-fails when alias does not exist in keystore`() {
        val alias = "test-alias"
        given(keyStore.containsAlias(alias)).willReturn(false)

        keyPairManager.deleteKeyFor(alias)

        assertEquals("Attempted to delete non-existent alias: $alias", logger[0].message)
    }

    @Test
    fun `deleteAllKeysWithPrefix - only deletes matching aliases`() {
        given(keyStore.aliases())
            .willReturn(Collections.enumeration(listOf("wallet-popkey-1", "secure-store")))

        keyPairManager.deleteAllKeysWithPrefix("wallet-popkey-")

        assertEquals("alias: wallet-popkey-1 - deleted", logger[0].message)
        assertEquals(
            "alias: secure-store - does not match prefix: wallet-popkey-",
            logger[1].message,
        )
    }

    @Test
    fun `authenticateAndSign - logs non-fatal and throws KeySigningException when signing fails`() =
        runTest {
            val alias = "test-alias"
            val authHandler: BiometricAuthHandler = mock()
            val keyPair = KeyPairGenerator.getInstance("EC").generateKeyPair()
            val entry = mock<KeyStore.PrivateKeyEntry>()
            val certificate: Certificate = mock()
            val signingException = SignatureException("Signing failed")

            given(keyStore.containsAlias(alias)).willReturn(true)
            given(certificate.publicKey).willReturn(keyPair.public)
            given(keyStore.getCertificate(alias)).willReturn(certificate)
            given(keyStore.getEntry(any(), anyOrNull())).willReturn(entry)
            given(entry.privateKey).willAnswer { throw signingException }

            val requestCaptor = argumentCaptor<BiometricAuthHandler.Request>()
            doAnswer {
                requestCaptor.firstValue.callback.onSuccess(mock())
            }.`when`(authHandler).authenticate(requestCaptor.capture())

            val exception = assertThrows<KeySigningException> {
                keyPairManager.authenticateAndSign(
                    SignRequest(alias, "test-data".toByteArray()),
                    accessControlLevel = AccessControlLevel.PASSCODE,
                    promptConfig = PromptConfig("Title", "Close"),
                    authHandler = authHandler,
                )
            }

            assertEquals("Failed to sign data with key alias: $alias", exception.message)
            assertEquals(signingException, exception.cause)
            assertTrue(logger.contains("Signing failed"))
            verify(authHandler).close()
        }

    @Test
    fun `authenticateAndSign - throws KeySigningException when private key is not found`() =
        runTest {
            val alias = "missing-alias"
            val authHandler: BiometricAuthHandler = mock()
            given(keyStore.getEntry(any(), anyOrNull())).willReturn(null)

            val requestCaptor = argumentCaptor<BiometricAuthHandler.Request>()
            doAnswer {
                requestCaptor.firstValue.callback.onSuccess(mock())
            }.`when`(authHandler).authenticate(requestCaptor.capture())

            val exception = assertThrows<KeySigningException> {
                keyPairManager.authenticateAndSign(
                    SignRequest(alias, "test-data".toByteArray()),
                    accessControlLevel = AccessControlLevel.PASSCODE,
                    promptConfig = PromptConfig("Title", "Close"),
                    authHandler = authHandler,
                )
            }

            assertEquals("Failed to sign data with key alias: $alias", exception.message)
            assertTrue(exception.cause is IllegalStateException)
            assertEquals("Private key not found for alias: $alias", exception.cause?.message)
            verify(authHandler).close()
        }

    @Test
    fun `authenticateAndSign - rejects OPEN access control level`() = runTest {
        val authHandler: BiometricAuthHandler = mock()

        assertThrows<IllegalArgumentException> {
            keyPairManager.authenticateAndSign(
                SignRequest("test-alias", "test-data".toByteArray()),
                accessControlLevel = AccessControlLevel.OPEN,
                promptConfig = PromptConfig("Title", "Close"),
                authHandler = authHandler,
            )
        }
        verify(authHandler, never()).authenticate(any())
    }

    @Test
    fun `authenticateAndSign - throws when userAuthRequired is false`() = runTest {
        val noAuth = AndroidKeyPairManagerV2.createForTesting(
            logger = logger,
            userAuthRequired = false,
            keyStore = keyStore,
            keyPairGenerator = keyPairGenerator,
            mainDispatcher = testDispatcher,
        )

        val exception = assertThrows<IllegalArgumentException> {
            noAuth.authenticateAndSign(
                SignRequest("test-alias", "test-data".toByteArray()),
                accessControlLevel = AccessControlLevel.PASSCODE,
                promptConfig = PromptConfig("Title", "Close"),
                authHandler = mock(),
            )
        }

        assertEquals("Authentication required for signing operations", exception.message)
    }

    @Test
    fun `authenticateAndSign - passes the requested access control level to the prompt`() =
        runTest {
            val authHandler: BiometricAuthHandler = mock()
            val requestCaptor = argumentCaptor<BiometricAuthHandler.Request>()
            doAnswer {
                requestCaptor.firstValue.callback.onError(1, "Error")
            }.`when`(authHandler).authenticate(requestCaptor.capture())

            val exception = assertThrows<BiometricAuthException> {
                keyPairManager.authenticateAndSign(
                    SignRequest("test-alias", "test-data".toByteArray()),
                    accessControlLevel = AccessControlLevel.PASSCODE,
                    promptConfig = PromptConfig("Title", "Close"),
                    authHandler = authHandler,
                )
            }

            assertEquals("Biometric authentication failed: 1 - Error", exception.message)
            assertEquals(AccessControlLevel.PASSCODE, requestCaptor.firstValue.accessControlLevel)
            verify(authHandler).close()
        }

    @Test
    fun `authenticateAndSign - success callback returns signed data`() = runTest {
        val alias = "test-alias"
        val data = "test-data".toByteArray()
        val authHandler: BiometricAuthHandler = mock()
        val keyPair = KeyPairGenerator.getInstance("EC").generateKeyPair()
        val entry = mock<KeyStore.PrivateKeyEntry>()
        val certificate: Certificate = mock()

        given(keyStore.getEntry(any(), anyOrNull())).willReturn(entry)
        given(entry.privateKey).willReturn(keyPair.private)
        given(keyStore.containsAlias(alias)).willReturn(true)
        given(certificate.publicKey).willReturn(keyPair.public)
        given(keyStore.getCertificate(alias)).willReturn(certificate)

        val requestCaptor = argumentCaptor<BiometricAuthHandler.Request>()
        doAnswer {
            requestCaptor.firstValue.callback.onSuccess(mock())
        }.`when`(authHandler).authenticate(requestCaptor.capture())

        val result = keyPairManager.authenticateAndSign(
            SignRequest(alias, data),
            accessControlLevel = AccessControlLevel.PASSCODE_AND_BIOMETRICS,
            promptConfig = PromptConfig("Title", "Close"),
            authHandler = authHandler,
        )

        assertTrue(result.isNotEmpty())
        assertEquals(alias, result.first().keyAlias)
        verify(authHandler).close()
    }

    companion object {
        private const val COORDINATE_LENGTH = 32
    }
}
