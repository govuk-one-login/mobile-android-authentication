package uk.gov.android.authentication.integrity.keymanager.v2

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.security.spec.ECGenParameterSpec
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.given
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.gov.logging.api.v3.MemorisedLogger

/**
 * Covers key creation in [AndroidKeyPairManagerV2]: the [KeyGenParameterSpec] it builds, and the
 * StrongBox then software fallback. Uses Robolectric so the real [KeyGenParameterSpec] is
 * available, and a mocked [KeyPairGenerator] to capture the spec it is initialised with.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.R])
class AndroidKeyPairManagerV2KeyGenerationTest {
    private val logger = MemorisedLogger()
    private val keyStore: KeyStore = mock()
    private val keyPairGenerator: KeyPairGenerator = mock()
    private val specCaptor = argumentCaptor<AlgorithmParameterSpec>()

    @Test
    fun `key is StrongBox backed when StrongBox is available`() {
        createKey()

        verify(keyPairGenerator).initialize(specCaptor.capture())
        assertTrue(specCaptor.firstValue.asKeySpec().isStrongBoxBacked)
        assertTrue(logger.contains(generatedUsing("StrongBox-backed")))
    }

    @Test
    fun `key falls back to software backed when StrongBox fails`() {
        doThrow(ProviderException(STRONG_BOX_ERROR))
            .doNothing()
            .whenever(keyPairGenerator)
            .initialize(any<AlgorithmParameterSpec>())

        createKey()

        verify(keyPairGenerator, times(2)).initialize(specCaptor.capture())
        assertEquals(
            listOf(true, false),
            specCaptor.allValues.map { it.asKeySpec().isStrongBoxBacked },
        )
        assertTrue(logger.contains(STRONG_BOX_ERROR))
        assertTrue(logger.contains(generatedUsing("software-backed")))
    }

    @Test
    fun `failure is logged as non fatal for both attempts when key generation fails`() {
        doThrow(ProviderException(STRONG_BOX_ERROR))
            .whenever(keyPairGenerator)
            .initialize(any<AlgorithmParameterSpec>())

        createKey()

        verify(keyPairGenerator, times(2)).initialize(any<AlgorithmParameterSpec>())
        assertEquals(2, logger.count { it.message == STRONG_BOX_ERROR })
        assertTrue(logger.contains(generatedUsing("software-backed")))
    }

    @Test
    fun `spec describes an EC signing key`() {
        createKey()

        verify(keyPairGenerator).initialize(specCaptor.capture())
        val spec = specCaptor.firstValue.asKeySpec()
        assertEquals(ALIAS, spec.keystoreAlias)
        assertEquals(
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
            spec.purposes,
        )
        assertEquals(
            setOf(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512),
            spec.digests.toSet(),
        )
        assertEquals(
            "secp256r1",
            (spec.algorithmParameterSpec as ECGenParameterSpec).name,
        )
    }

    @Test
    fun `spec requires user authentication with device credential or strong biometrics`() {
        createKey(userAuthRequired = true)

        verify(keyPairGenerator).initialize(specCaptor.capture())
        val spec = specCaptor.firstValue.asKeySpec()
        assertTrue(spec.isUserAuthenticationRequired)
        assertEquals(
            KEY_TIMEOUT_SECONDS,
            spec.userAuthenticationValidityDurationSeconds,
        )
        assertEquals(
            KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG,
            spec.userAuthenticationType,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `spec uses the validity duration on SDK below R`() {
        createKey(userAuthRequired = true)

        verify(keyPairGenerator).initialize(specCaptor.capture())
        val spec = specCaptor.firstValue.asKeySpec()
        assertTrue(spec.isUserAuthenticationRequired)
        assertEquals(
            KEY_TIMEOUT_SECONDS,
            spec.userAuthenticationValidityDurationSeconds,
        )
    }

    @Test
    fun `spec does not require user authentication when userAuthRequired is false`() {
        createKey(userAuthRequired = false)

        verify(keyPairGenerator).initialize(specCaptor.capture())
        assertEquals(false, specCaptor.firstValue.asKeySpec().isUserAuthenticationRequired)
    }

    /** Asks for a public key that doesn't exist yet, so the manager creates it. */
    private fun createKey(userAuthRequired: Boolean = true) {
        val certificate: Certificate = mock()
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        // A mocked generator returns null, which the manager treats as a failed attempt
        given(keyPairGenerator.generateKeyPair()).willReturn(keyPair)
        given(keyStore.containsAlias(ALIAS)).willReturn(false)
        given(certificate.publicKey).willReturn(keyPair.public)
        given(keyStore.getCertificate(ALIAS)).willReturn(certificate)

        AndroidKeyPairManagerV2.createForTesting(
            logger = logger,
            userAuthRequired = userAuthRequired,
            keyStore = keyStore,
            keyPairGenerator = keyPairGenerator,
            mainDispatcher = UnconfinedTestDispatcher(),
        ).getPublicKey(ALIAS)
    }

    private fun AlgorithmParameterSpec.asKeySpec() = this as KeyGenParameterSpec

    private fun generatedUsing(backing: String) =
        "alias: $ALIAS - KeyPair generated using $backing KeyStore"

    companion object {
        private const val ALIAS = "test-alias"
        private const val STRONG_BOX_ERROR = "StrongBox unavailable"
        private const val KEY_TIMEOUT_SECONDS = 15
    }
}
