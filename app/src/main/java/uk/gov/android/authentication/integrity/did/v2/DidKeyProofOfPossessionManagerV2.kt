package uk.gov.android.authentication.integrity.did.v2

import kotlin.io.encoding.Base64
import uk.gov.android.authentication.integrity.did.DidKeyEncoder
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.AccessControlLevel
import uk.gov.android.authentication.integrity.keymanager.BiometricAuthHandler.PromptConfig
import uk.gov.android.authentication.integrity.keymanager.SignRequest
import uk.gov.android.authentication.integrity.keymanager.v2.KeyPairManagerV2
import uk.gov.android.authentication.integrity.pop.ProofOfPossessionGenerator
import uk.gov.android.authentication.integrity.pop.ProofOfPossessionGenerator.getUrlSafeNoPaddingBase64

/**
 * Version 2 of [uk.gov.android.authentication.integrity.did.DidKeyProofOfPossessionManager].
 *
 * The caller chooses the [AccessControlLevel] the authentication prompt accepts, so signing
 * enforces the user's preference itself (e.g. passcode only when the user opted out of biometrics).
 */
fun interface DidKeyProofOfPossessionManagerV2 {
    /**
     * Generates a signed Proof of Possession JWT using a DID key.
     *
     * @param authHandler Handler for biometric authentication UI
     * @param accessControlLevel Which authentication methods the prompt accepts. Must not be
     *   [AccessControlLevel.OPEN] as signing always requires user authentication.
     * @param alias The key alias in the KeyStore to use for signing
     * @param aud The audience claim - the intended recipient of the PoP
     * @param nonce A unique nonce value to prevent replay attacks
     * @param iss The issuer claim - the entity generating the PoP
     * @return A signed JWT string in the format: header.payload.signature
     * @throws IllegalArgumentException if [accessControlLevel] is [AccessControlLevel.OPEN]
     */
    @Suppress("LongParameterList")
    suspend fun generatePoP(
        authHandler: BiometricAuthHandler,
        accessControlLevel: AccessControlLevel,
        alias: String,
        aud: String,
        nonce: String,
        iss: String,
    ): String
}

/**
 * Default implementation of [DidKeyProofOfPossessionManagerV2] using a [KeyPairManagerV2].
 *
 * @param keyPairManager Manager for key operations and authentication
 * @param popGenerator Generator for creating PoP JWT payloads
 * @param promptConfig Configuration for the authentication prompt
 */
class DidKeyProofOfPossessionManagerV2Impl(
    private val keyPairManager: KeyPairManagerV2,
    private val popGenerator: ProofOfPossessionGenerator,
    private val promptConfig: PromptConfig,
) : DidKeyProofOfPossessionManagerV2 {

    override suspend fun generatePoP(
        authHandler: BiometricAuthHandler,
        accessControlLevel: AccessControlLevel,
        alias: String,
        aud: String,
        nonce: String,
        iss: String,
    ): String {
        val kid = getDidKey(alias)
        val unsignedPoPJwt = popGenerator.createBase64DidKeyPoP(kid, nonce, aud, iss)

        val (signedData) =
            keyPairManager.authenticateAndSign(
                SignRequest(alias, unsignedPoPJwt.toByteArray()),
                accessControlLevel = accessControlLevel,
                promptConfig = promptConfig,
                authHandler = authHandler,
            )
        val signatureBase64 = getUrlSafeNoPaddingBase64(signedData.signature)
        return "$unsignedPoPJwt.$signatureBase64"
    }

    private fun getDidKey(alias: String): String {
        val coordinates = keyPairManager.getPublicKeyCoordinates(alias)
        val base64Decoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val xBytes = base64Decoder.decode(coordinates.first)
        val yBytes = base64Decoder.decode(coordinates.second)
        val prefix = if (yBytes.last().hasEvenParity()) {
            EC_POINT_COMPRESSION_EVEN
        } else {
            EC_POINT_COMPRESSION_ODD
        }
        val compressedKey = byteArrayOf(prefix.toByte()) + xBytes
        return DidKeyEncoder.encodeDidKey(compressedKey)
    }

    private fun Byte.hasEvenParity() = (this.toInt() and 1) == 0

    companion object {
        private const val EC_POINT_COMPRESSION_EVEN = 0x02
        private const val EC_POINT_COMPRESSION_ODD = 0x03
    }
}
