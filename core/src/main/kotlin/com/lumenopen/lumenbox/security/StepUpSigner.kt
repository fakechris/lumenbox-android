package com.lumenopen.lumenbox.security

import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.contract.StepUpAssuranceLevel
import com.lumenopen.lumenbox.contract.StepUpProof
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The user declined, cancelled, or dismissed the step-up challenge. */
class StepUpCancelledException(message: String) : RuntimeException(message)

/**
 * Why a step-up proof could not be made (`INV-2764`). The kind the app turns into words from
 * resources; `message` stays a short English log line, never a sentence for the person.
 */
enum class StepUpProblem {
    /** Organisation policy requires a system screen lock; the phone has none (`KeyguardManager.isDeviceSecure == false`). */
    SCREEN_LOCK_REQUIRED,

    /** The typed two-digit confirmation did not match; nothing was signed or sent. */
    EXPLICIT_CODE_MISMATCH,

    /** No step-up authenticator is wired on this device, so a proof cannot be made here. */
    AUTHENTICATOR_UNAVAILABLE,

    /** This device's own credential id is missing, so the server's text cannot be bound; sign in again. */
    DEVICE_CREDENTIAL_ID_MISSING,

    /** The proof came back with a blank key id or signature; sending it was refused. */
    EMPTY_PROOF,

    /** The step-up key entry is missing from the keystore. */
    KEY_ENTRY_MISSING,

    /** Authentication with the biometric or the screen lock failed (never a person's own cancellation). */
    AUTHENTICATION_FAILED,
}

/** Step-up authentication failed in a non-recoverable way; [detail] is for logs and tests. */
open class StepUpAuthenticationException(
    val problem: StepUpProblem,
    val detail: String? = null,
) : RuntimeException("step_up: ${problem.name}")

/**
 * Thrown when organisation policy requires at least a system screen lock (`PIN` / `Pattern` /
 * `Password` or enrolled biometric) and the device currently has `KeyguardManager.isDeviceSecure == false`.
 */
class StepUpScreenLockRequiredException(
    val settingsActionHint: String,
) : StepUpAuthenticationException(StepUpProblem.SCREEN_LOCK_REQUIRED)

/** Thrown when the user enters a mismatched 2-digit explicit confirmation code on an unsecured personal device. */
class StepUpExplicitChallengeMismatchException :
    StepUpAuthenticationException(StepUpProblem.EXPLICIT_CODE_MISMATCH)

/**
 * Detected authentication capability of the current Android device (`INV-2273`):
 * - [BIOMETRIC_STRONG]: Strong hardware biometric enrolled and ready.
 * - [DEVICE_CREDENTIAL_ONLY]: No strong biometric available/enrolled, or biometric sensor temporarily
 *   locked out, while a system screen lock (`PIN`, `Pattern`, or `Password`) is configured.
 * - [UNSECURED]: Neither biometrics nor a system screen lock is configured on the device.
 */
enum class DeviceAuthCapability {
    BIOMETRIC_STRONG,
    DEVICE_CREDENTIAL_ONLY,
    UNSECURED,
}

data class StepUpSecurityPolicy(
    val requireSystemScreenLock: Boolean,
) {
    companion object {
        val ORGANISATION_DEFAULT = StepUpSecurityPolicy(requireSystemScreenLock = true)
        val PERSONAL_DEFAULT = StepUpSecurityPolicy(requireSystemScreenLock = false)
    }
}

/**
 * One decision with an outside effect, answered from this phone (`docs/106 §4.2`, `docs/110 §4.4`):
 * a `stepUpRequired: true` item must be signed by a hardware-protected key after a fresh user
 * unlock. What is signed is the server's own text (`src/web/client-api/step-up.ts`):
 *
 *     lumenbox-step-up/1\n<deviceId>\n<item id>\n<decision>\n<detail>
 *
 * — this device, this item, this answer, and for an edited draft or a secret the SHA-256 of the
 * words ([wordsDigest]). An item is answered once on the server, so a proof cannot be used twice;
 * the binding is to the answer itself, not to a clock or a nonce.
 */
data class StepUpChallenge(
    /** The device credential's id: the `deviceId` the sign-in or the pairing answered with. */
    val deviceId: String,
    /** The approval's id for `POST /approvals/{id}`; the inbox item's id for `POST /inbox/{id}/answer`. */
    val itemId: String,
    /** `allow:once`, `allow:session`, `deny`; or the inbox `action`: `approve`, `edit`, `save`. */
    val decision: String,
    /** `-`, or the SHA-256 of the words an edit sends or a secret saves. */
    val detail: String = DEFAULT_DETAIL,
) {
    init {
        require(deviceId.isNotEmpty()) { "deviceId must not be empty" }
        require(itemId.isNotEmpty()) { "itemId must not be empty" }
        require(decision.isNotEmpty()) { "decision must not be empty" }
        require('\n' !in deviceId && '\n' !in itemId && '\n' !in decision && '\n' !in detail) {
            "a line of the step-up text must not contain a line break"
        }
    }

    /**
     * Canonical signing payload, byte for byte the server's `stepUpText`: five lines joined by `\n`,
     * UTF-8. Mirror of `StepUpChallenge.canonicalPayload` in fakechris/lumenbox-ios.
     */
    fun canonicalPayload(): ByteArray = stepUpText(deviceId, itemId, decision, detail).toByteArray(StandardCharsets.UTF_8)

    /**
     * Deterministic 2-digit (`10`–`99`) anti-mis-tap confirmation code derived from SHA-256 of
     * [canonicalPayload] (identical formula to iOS `StepUpChallenge.expectedExplicitConfirmationCode`).
     */
    fun expectedExplicitConfirmationCode(): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(canonicalPayload())
        val hi = digest[0].toInt() and 0xFF
        val lo = digest[1].toInt() and 0xFF
        val code = (((hi shl 8) or lo) % 90) + 10
        return "%02d".format(code)
    }

    override fun equals(other: Any?): Boolean = other is StepUpChallenge &&
        deviceId == other.deviceId &&
        itemId == other.itemId &&
        decision == other.decision &&
        detail == other.detail

    override fun hashCode(): Int = listOf(deviceId, itemId, decision, detail).hashCode()

    companion object {
        const val CANONICAL_PREFIX = "lumenbox-step-up/1"

        /** `detail` when the answer has no words of its own to bind. */
        const val DEFAULT_DETAIL = "-"

        /** The server's text, as `stepUpText` in `src/web/client-api/step-up.ts` writes it. */
        fun stepUpText(deviceId: String, itemId: String, decision: String, detail: String = DEFAULT_DETAIL): String =
            listOf(CANONICAL_PREFIX, deviceId, itemId, decision, detail).joinToString("\n")

        /**
         * The SHA-256 of some words, base64url without padding: the server's `wordsDigest`, and the
         * `detail` of an edited draft's or a saved secret's proof.
         */
        fun wordsDigest(words: String): String =
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(words.toByteArray(StandardCharsets.UTF_8)))

        /** `decision` for allowing an approval: `allow:<scope>`. */
        fun allowDecision(scope: com.lumenopen.lumenbox.contract.ApprovalGrantScope): String = "allow:${scope.wireName}"
    }
}

/**
 * The exact `{ keyId, publicKeySpki }` pair a device registers at sign-in or pairing (`INV-3247`).
 * Binding them together prevents registering one key's public bytes under another key's id.
 */
data class StepUpRegisteredKey(
    val keyId: String,
    val publicKeySpki: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is StepUpRegisteredKey &&
        keyId == other.keyId &&
        publicKeySpki.contentEquals(other.publicKeySpki)

    override fun hashCode(): Int = 31 * keyId.hashCode() + publicKeySpki.contentHashCode()
}

/** Which platform key slot is registered and used for signing under a policy (`INV-3247`). */
enum class StepUpKeySlot {
    BIOMETRIC_STRONG,
    DEVICE_CREDENTIAL,
    UNSECURED_EXPLICIT,
}

/**
 * Selects the key slot allowed for the device's current authentication capability under [policy].
 * Returns `null` when the phone is unsecured and [policy] requires a system screen lock.
 */
fun selectStepUpKeySlot(
    capability: DeviceAuthCapability,
    policy: StepUpSecurityPolicy,
): StepUpKeySlot? = when (capability) {
    DeviceAuthCapability.BIOMETRIC_STRONG -> StepUpKeySlot.BIOMETRIC_STRONG
    DeviceAuthCapability.DEVICE_CREDENTIAL_ONLY -> StepUpKeySlot.DEVICE_CREDENTIAL
    DeviceAuthCapability.UNSECURED ->
        if (policy.requireSystemScreenLock) null else StepUpKeySlot.UNSECURED_EXPLICIT
}

/**
 * Injectable high-risk approval signer. Production Android wires `AndroidKeystoreStepUpSigner`
 * (in `:app`, hardware Keystore + biometric / `DEVICE_CREDENTIAL` unlock); JVM tests inject
 * [JcaP256StepUpSigner] or [StepUpPolicyCoordinator].
 */
interface StepUpSigner {
    /** Stable identifier of the key entry, echoed in [StepUpProof.keyId]. */
    val keyId: String

    /** X.509 `SubjectPublicKeyInfo` (SPKI) DER encoding for device-credential registration. */
    fun publicKeySpki(): ByteArray

    /**
     * Atomically returns the `{ keyId, publicKeySpki }` pair allowed under [policy] for sign-in
     * or pairing registration (`INV-3247`).
     */
    fun registrationKey(policy: StepUpSecurityPolicy = StepUpSecurityPolicy.ORGANISATION_DEFAULT): StepUpRegisteredKey =
        StepUpRegisteredKey(keyId = keyId, publicKeySpki = publicKeySpki())

    /**
     * Signs the canonical challenge payload after a fresh user authentication.
     * @throws StepUpCancelledException when the user declines or dismisses the challenge.
     * @throws StepUpAuthenticationException when authentication fails unrecoverably.
     */
    fun sign(challenge: StepUpChallenge): StepUpProof
}

/** JVM-standard ECDSA P-256 signer over `SHA256withECDSA` (also the algorithm reference). */
class JcaP256StepUpSigner(
    private val privateKey: PrivateKey,
    private val publicKey: PublicKey,
    override val keyId: String,
) : StepUpSigner {
    constructor(keyPair: KeyPair, keyId: String) : this(keyPair.private, keyPair.public, keyId)

    override fun publicKeySpki(): ByteArray = publicKey.encoded

    override fun sign(challenge: StepUpChallenge): StepUpProof = signWithMetadata(challenge, assuranceLevel = null)

    fun signWithMetadata(
        challenge: StepUpChallenge,
        assuranceLevel: StepUpAssuranceLevel?,
        confirmationCode: String? = null,
    ): StepUpProof {
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM)
        signature.initSign(privateKey)
        signature.update(challenge.canonicalPayload())
        return StepUpProof(
            keyId = keyId,
            signatureBase64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign()),
            assuranceLevel = assuranceLevel?.let { OpenEnum.Known(it, it.wireName) },
            challengeConfirmationCode = confirmationCode,
        )
    }

    companion object {
        const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
        const val EC_CURVE = "secp256r1"

        fun generate(keyId: String): Pair<JcaP256StepUpSigner, PublicKey> {
            val generator = java.security.KeyPairGenerator.getInstance("EC")
            generator.initialize(java.security.spec.ECGenParameterSpec(EC_CURVE))
            val keyPair = generator.generateKeyPair()
            return JcaP256StepUpSigner(keyPair, keyId) to keyPair.public
        }
    }
}

/**
 * Pluggable platform authentication gate (`INV-2273`) so the three-tier fallback policy is
 * 100% deterministically unit-testable in `:core:test` without requiring an Android emulator.
 */
interface StepUpPlatformGate {
    fun probeCapability(): DeviceAuthCapability

    /** Unlocks and signs using strong biometrics (`BIOMETRIC_STRONG` + `CryptoObject(Signature)`). */
    suspend fun signWithStrongBiometric(
        title: String,
        subtitle: String,
        challenge: StepUpChallenge,
    ): StepUpProof

    /**
     * Unlocks and signs using the Android system screen lock (`PIN`, `Pattern`, or `Password` via
     * `AUTH_DEVICE_CREDENTIAL`) over an `AndroidKeyStore` hardware key.
     */
    suspend fun signWithDeviceCredential(
        title: String,
        subtitle: String,
        challenge: StepUpChallenge,
    ): StepUpProof

    /**
     * Requests a 2-digit anti-mis-tap confirmation code from the user and signs on unsecured
     * personal devices (`KeyguardManager.isDeviceSecure == false`).
     */
    suspend fun promptAndSignExplicitChallenge(
        title: String,
        subtitle: String,
        expectedCode: String,
        challenge: StepUpChallenge,
    ): StepUpProof
}

/**
 * Pure-Kotlin three-tier Step-Up policy coordinator (`INV-2273`):
 * 1. `hardware_biometric`: Attempts `BIOMETRIC_STRONG` first; if biometrics fail due to hardware
 *    error or temporary lockout (NEVER on explicit user cancellation!), seamlessly falls back to
 *    system `DEVICE_CREDENTIAL` (`PIN` / `Pattern` / `Password`).
 * 2. `device_credential`: Directly invokes system `PIN` / `Pattern` / `Password` unlock when no
 *    strong biometric is enrolled on the phone.
 * 3. `app_explicit_challenge`: When the phone has no screen lock at all (`UNSECURED`), blocks with
 *    [StepUpScreenLockRequiredException] under organisation policy (`requireSystemScreenLock = true`),
 *    or verifies the 2-digit explicit confirmation code in personal mode (`requireSystemScreenLock = false`).
 */
class StepUpPolicyCoordinator(
    private val platformGate: StepUpPlatformGate,
    private val settingsActionHint: String = "android.app.action.SET_NEW_PASSWORD",
) {
    suspend fun authorizeAndSign(
        title: String,
        subtitle: String,
        challenge: StepUpChallenge,
        policy: StepUpSecurityPolicy = StepUpSecurityPolicy.ORGANISATION_DEFAULT,
        registeredSlot: StepUpKeySlot? = null,
    ): StepUpProof {
        val capability = platformGate.probeCapability()
        return when (registeredSlot) {
            StepUpKeySlot.BIOMETRIC_STRONG -> {
                if (capability != DeviceAuthCapability.BIOMETRIC_STRONG) {
                    throw StepUpAuthenticationException(
                        StepUpProblem.AUTHENTICATION_FAILED,
                        detail = "Registered biometric step-up key requires strong biometric authentication",
                    )
                }
                val proof = platformGate.signWithStrongBiometric(title, subtitle, challenge)
                proof.copy(
                    assuranceLevel = OpenEnum.Known(
                        StepUpAssuranceLevel.HARDWARE_BIOMETRIC,
                        StepUpAssuranceLevel.HARDWARE_BIOMETRIC.wireName,
                    ),
                    challengeConfirmationCode = null,
                )
            }

            StepUpKeySlot.DEVICE_CREDENTIAL -> {
                if (capability == DeviceAuthCapability.UNSECURED) {
                    if (policy.requireSystemScreenLock) {
                        throw StepUpScreenLockRequiredException(settingsActionHint = settingsActionHint)
                    }
                    throw StepUpAuthenticationException(
                        StepUpProblem.KEY_ENTRY_MISSING,
                        detail = "Registered device-credential step-up key requires a system screen lock",
                    )
                }
                val proof = platformGate.signWithDeviceCredential(title, subtitle, challenge)
                proof.copy(
                    assuranceLevel = OpenEnum.Known(
                        StepUpAssuranceLevel.DEVICE_CREDENTIAL,
                        StepUpAssuranceLevel.DEVICE_CREDENTIAL.wireName,
                    ),
                    challengeConfirmationCode = null,
                )
            }

            StepUpKeySlot.UNSECURED_EXPLICIT -> {
                if (policy.requireSystemScreenLock) {
                    throw StepUpScreenLockRequiredException(settingsActionHint = settingsActionHint)
                }
                if (capability != DeviceAuthCapability.UNSECURED) {
                    throw StepUpAuthenticationException(
                        StepUpProblem.KEY_ENTRY_MISSING,
                        detail = "Device now has a screen lock; re-pair to register a lock-protected step-up key",
                    )
                }
                authorizeWithExplicitChallenge(title, subtitle, challenge)
            }

            null -> when (capability) {
                DeviceAuthCapability.BIOMETRIC_STRONG -> {
                    try {
                        val proof = platformGate.signWithStrongBiometric(title, subtitle, challenge)
                        proof.copy(
                            assuranceLevel = OpenEnum.Known(
                                StepUpAssuranceLevel.HARDWARE_BIOMETRIC,
                                StepUpAssuranceLevel.HARDWARE_BIOMETRIC.wireName,
                            ),
                            challengeConfirmationCode = null,
                        )
                    } catch (cancelled: StepUpCancelledException) {
                        // Explicit user dismissal must NEVER auto-fallback or send network traffic.
                        throw cancelled
                    } catch (_: Throwable) {
                        // Sensor unavailable or lockout mid-flight: seamlessly fall back to PIN/Pattern/Password!
                        val fallbackProof = platformGate.signWithDeviceCredential(title, subtitle, challenge)
                        fallbackProof.copy(
                            assuranceLevel = OpenEnum.Known(
                                StepUpAssuranceLevel.DEVICE_CREDENTIAL,
                                StepUpAssuranceLevel.DEVICE_CREDENTIAL.wireName,
                            ),
                            challengeConfirmationCode = null,
                        )
                    }
                }

                DeviceAuthCapability.DEVICE_CREDENTIAL_ONLY -> {
                    val proof = platformGate.signWithDeviceCredential(title, subtitle, challenge)
                    proof.copy(
                        assuranceLevel = OpenEnum.Known(
                            StepUpAssuranceLevel.DEVICE_CREDENTIAL,
                            StepUpAssuranceLevel.DEVICE_CREDENTIAL.wireName,
                        ),
                        challengeConfirmationCode = null,
                    )
                }

                DeviceAuthCapability.UNSECURED -> {
                    if (policy.requireSystemScreenLock) {
                        throw StepUpScreenLockRequiredException(settingsActionHint = settingsActionHint)
                    }
                    authorizeWithExplicitChallenge(title, subtitle, challenge)
                }
            }
        }
    }

    private suspend fun authorizeWithExplicitChallenge(
        title: String,
        subtitle: String,
        challenge: StepUpChallenge,
    ): StepUpProof {
        val expectedCode = challenge.expectedExplicitConfirmationCode()
        val proof = platformGate.promptAndSignExplicitChallenge(
            title = title,
            subtitle = subtitle,
            expectedCode = expectedCode,
            challenge = challenge,
        )
        if (proof.challengeConfirmationCode?.trim() != expectedCode) {
            throw StepUpExplicitChallengeMismatchException()
        }
        return proof.copy(
            assuranceLevel = OpenEnum.Known(
                StepUpAssuranceLevel.APP_EXPLICIT_CHALLENGE,
                StepUpAssuranceLevel.APP_EXPLICIT_CHALLENGE.wireName,
            ),
            challengeConfirmationCode = expectedCode,
        )
    }
}

/** Server-side-style verification used by unit tests (and the desktop companion). */
object StepUpVerifier {
    fun publicKeyFromSpki(spkiDer: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spkiDer))

    fun privateKeyFromPkcs8(pkcs8Der: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8Der))

    /**
     * True when the proof is the key's signature over the challenge's text, as the server's
     * `verifyStepUp` sees it, and the explicit confirmation code is the challenge's when the key was
     * unlocked that way (the server is not told how the key was unlocked; this is the app's own check).
     */
    fun verify(publicKey: PublicKey, challenge: StepUpChallenge, proof: StepUpProof): Boolean {
        if (proof.keyId.isEmpty() || proof.signatureBase64Url.isBlank()) return false
        if (proof.assuranceLevel?.rawValue == StepUpAssuranceLevel.APP_EXPLICIT_CHALLENGE.wireName &&
            proof.challengeConfirmationCode != challenge.expectedExplicitConfirmationCode()
        ) {
            return false
        }
        val signature = try {
            Signature.getInstance(JcaP256StepUpSigner.SIGNATURE_ALGORITHM)
        } catch (_: java.security.GeneralSecurityException) {
            return false
        }
        return try {
            signature.initVerify(publicKey)
            signature.update(challenge.canonicalPayload())
            signature.verify(Base64.getUrlDecoder().decode(proof.signatureBase64Url))
        } catch (_: Exception) {
            false
        }
    }
}
