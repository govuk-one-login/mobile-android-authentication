package uk.gov.android.authentication.integrity.keymanager.v2

import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import java.security.KeyPairGenerator
import java.security.KeyStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.AccessControlLevel
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.PromptConfig
import uk.gov.android.authentication.integrity.keymanager.SignRequest
import uk.gov.logging.api.v3.MemorisedLogger

/**
 * Checks that [AndroidKeyPairManagerV2.authenticateAndSign] starts the prompt with the access
 * control level chosen by the caller, rather than a hard-coded one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidKeyPairManagerAccessControlTest {

    // BiometricAuthHandler.authenticate(request) is what shows the prompt.
    private val authHandler: BiometricAuthHandler = mock()
    private val requestCaptor = argumentCaptor<BiometricAuthHandler.Request>()
    private val promptConfig = PromptConfig("Title", "Close")
    private val payload = "payload".toByteArray()

    private val sut = AndroidKeyPairManagerV2.createForTesting(
        logger = MemorisedLogger(),
        userAuthRequired = true,
        keyStore = mock<KeyStore>(),
        keyPairGenerator = mock<KeyPairGenerator>(),
        mainDispatcher = UnconfinedTestDispatcher(),
    )

    @Test
    fun `passcode and biometrics requested when caller asks for PASSCODE_AND_BIOMETRICS`() =
        runTest {

            val level = AccessControlLevel.PASSCODE_AND_BIOMETRICS
            startSigning(level)


            assertEquals(level, requestCaptor.firstValue.accessControlLevel)
            assertEquals(
                BIOMETRIC_STRONG or DEVICE_CREDENTIAL,
                requestCaptor.firstValue.accessControlLevel.toAuthenticators(),
            )
        }

    @Test
    fun `only passcode requested when caller asks for PASSCODE`() = runTest {
        startSigning(AccessControlLevel.PASSCODE)


        assertEquals(AccessControlLevel.PASSCODE, requestCaptor.firstValue.accessControlLevel)
        assertEquals(
            DEVICE_CREDENTIAL,
            requestCaptor.firstValue.accessControlLevel.toAuthenticators(),
        )
    }

    @Test
    fun `OPEN is rejected because signing always needs authentication`() = runTest {
        assertFailsWith<IllegalArgumentException> {
            sut.authenticateAndSign(
                SignRequest(keyAlias = ALIAS, data = payload),
                accessControlLevel = AccessControlLevel.OPEN,
                promptConfig = promptConfig,
                authHandler = authHandler,
            )
        }
        verify(authHandler, never()).authenticate(any())
    }

    /**
     * Starts signing and captures the prompt request. The mocked handler never calls back, so the
     * signing coroutine stays suspended; it is cancelled once the request has been captured.
     */
    private fun TestScope.startSigning(level: AccessControlLevel) {
        val job = launch {
            sut.authenticateAndSign(
                SignRequest(keyAlias = ALIAS, data = payload),
                accessControlLevel = level,
                promptConfig = promptConfig,
                authHandler = authHandler,
            )
        }
        advanceUntilIdle()

        verify(authHandler).authenticate(requestCaptor.capture())
        job.cancel()
    }

    companion object {
        private const val ALIAS = "alias"
    }
}
