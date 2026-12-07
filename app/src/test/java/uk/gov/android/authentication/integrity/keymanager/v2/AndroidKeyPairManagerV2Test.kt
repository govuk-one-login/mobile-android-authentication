package uk.gov.android.authentication.integrity.keymanager.v2

import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.Certificate
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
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
import uk.gov.android.authentication.integrity.keymanager.SignRequest
import uk.gov.logging.api.v3.MemorisedLogger

@OptIn(ExperimentalCoroutinesApi::class)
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
    fun `deleteKeyFor - when alias exists in keystore`() {
        val alias = "test-alias"
        given(keyStore.containsAlias(alias)).willReturn(true)

        keyPairManager.deleteKeyFor(alias)

        assertEquals("alias: $alias - deleted", logger[0].message)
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
}
