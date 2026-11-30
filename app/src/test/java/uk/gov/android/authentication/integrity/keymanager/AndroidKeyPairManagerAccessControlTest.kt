package uk.gov.android.authentication.integrity.keymanager

import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import java.security.KeyPairGenerator
import java.security.KeyStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.AccessControlLevel
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.PromptConfig
import uk.gov.logging.api.v3.MemorisedLogger

/**
 * Documents the V1 bug: [AndroidKeyPairManager.authenticateAndSign] hard-codes
 * [AccessControlLevel.PASSCODE_AND_BIOMETRICS], so the user's biometrics preference is ignored
 * when signing. issue will be fixed in v2
 * for the fix.
 *
 * `only passcode requested when user has turned biometrics off` FAILS on purpose.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidKeyPairManagerAccessControlTest {
    private val authHandler: BiometricAuthHandler = mock()
    private val requestCaptor = argumentCaptor<BiometricAuthHandler.Request>()
    private val promptConfig = PromptConfig("Title", "Close")

    private val sut = AndroidKeyPairManager.createForTesting(
        logger = MemorisedLogger(),
        userAuthRequired = true,
        keyStore = mock<KeyStore>(),
        keyPairGenerator = mock<KeyPairGenerator>(),
        mainDispatcher = UnconfinedTestDispatcher(),
    )

    @Test
    fun `passcode and biometrics requested when user has biometrics on`() = runTest {

        val expectedLevel = levelFor(biometricsEnabled = true)

        startSigning()

        // passes, but only because it happens to match the hard-coded level
        assertEquals(expectedLevel, requestCaptor.firstValue.accessControlLevel)
    }

    @Test
    fun `only passcode requested when user has turned biometrics off`() = runTest {
        // given the user's preference is biometrics OFF (passcode only)
        val expectedLevel = levelFor(biometricsEnabled = false)

        startSigning()

        // then the prompt must NOT allow biometrics
        // FAILS: V1 ignores the preference and requests PASSCODE_AND_BIOMETRICS
        assertEquals(expectedLevel, requestCaptor.firstValue.accessControlLevel)
        assertEquals(
            DEVICE_CREDENTIAL,
            requestCaptor.firstValue.accessControlLevel.toAuthenticators(),
        )
    }

    /** Maps the user's biometrics preference to the level the prompt should use. */
    private fun levelFor(biometricsEnabled: Boolean) = if (biometricsEnabled) {
        AccessControlLevel.PASSCODE_AND_BIOMETRICS
    } else {
        AccessControlLevel.PASSCODE
    }

    /**
     * Starts V1 signing and captures the prompt request. V1 has no way to pass the level, so
     * whatever it captures is the hard-coded value. The mocked handler never calls back, so the
     * signing coroutine is cancelled once the request has been captured.
     */
    private fun TestScope.startSigning() {
        val job = launch {
            sut.authenticateAndSign(
                SignRequest(keyAlias = "alias", data = "payload".toByteArray()),
                promptConfig = promptConfig,
                authHandler = authHandler,
            )
        }
        advanceUntilIdle()

        verify(authHandler).authenticate(requestCaptor.capture())
        job.cancel()
    }
}
