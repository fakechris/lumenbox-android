package com.lumenopen.lumenbox.security

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.contract.StepUpAssuranceLevel
import com.lumenopen.lumenbox.contract.StepUpProof
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class StepUpSignerTest {
    private fun challenge(
        deviceId: String = "dev_1",
        itemId: String = "ap-1",
        decision: String = "allow:once",
        detail: String = StepUpChallenge.DEFAULT_DETAIL,
    ) = StepUpChallenge(deviceId = deviceId, itemId = itemId, decision = decision, detail = detail)

    @Test
    fun `valid ECDSA P-256 signature verifies against exported SPKI public key`() {
        val (signer, _) = JcaP256StepUpSigner.generate("key-1")
        val spki = signer.publicKeySpki()
        val serverSidePublic = StepUpVerifier.publicKeyFromSpki(spki)

        val ch = challenge()
        val proof = signer.sign(ch)

        assertEquals("key-1", proof.keyId)
        assertTrue(proof.signatureBase64Url.isNotBlank())
        assertTrue(StepUpVerifier.verify(serverSidePublic, ch, proof))
    }

    @Test
    fun `the signed text is the server's, line for line`() {
        // `stepUpText("dev_1", "ap-1", "allow:once")` in src/web/client-api/inbox.test.ts.
        val text = String(challenge().canonicalPayload(), StandardCharsets.UTF_8)
        assertEquals("lumenbox-step-up/1\ndev_1\nap-1\nallow:once\n-", text)

        // A saved secret binds the SHA-256 of its value (inbox.test.ts: stepUpText(device, "secret:…", "save", sha256(words))).
        val secret = challenge(itemId = "secret:GITHUB_TOKEN", decision = "save", detail = StepUpChallenge.wordsDigest("hello"))
        assertEquals("lumenbox-step-up/1\ndev_1\nsecret:GITHUB_TOKEN\nsave\nLPJNul-wow4m6DsqxbninhsWHlwfp0JecwQzYpOLmCQ", String(secret.canonicalPayload(), StandardCharsets.UTF_8))

        // An edited draft binds the words sent instead.
        val edit = challenge(itemId = "outbox:dr-1", decision = "edit", detail = StepUpChallenge.wordsDigest("Deploy v2.3 to production"))
        assertEquals("lumenbox-step-up/1\ndev_1\noutbox:dr-1\nedit\nC2VLgEE3aUn7D-6lIJ6dUuTVxbVdOB9lRxske-EzJGM", String(edit.canonicalPayload(), StandardCharsets.UTF_8))

        // `wordsDigest` is Node's `createHash("sha256").update(words, "utf8").digest("base64url")`: unpadded.
        assertEquals("HHybaMLisgr9MDSy17kyK67hMqUA2sJVqj8w4oUWMYw", StepUpChallenge.wordsDigest("sk-live-0000"))
        assertFalse(StepUpChallenge.wordsDigest("x").endsWith("="))
    }

    @Test
    fun `a proof for one decision is no proof for another device, item, decision or words`() {
        val (signer, pub) = JcaP256StepUpSigner.generate("key-1")
        val original = challenge()
        val proof = signer.sign(original)

        assertFalse(StepUpVerifier.verify(pub, challenge(deviceId = "dev_2"), proof), "another device")
        assertFalse(StepUpVerifier.verify(pub, challenge(itemId = "ap-2"), proof), "another item")
        assertFalse(StepUpVerifier.verify(pub, challenge(decision = "allow:session"), proof), "allow:once is not allow:session")
        assertFalse(
            StepUpVerifier.verify(pub, challenge(decision = "edit", detail = StepUpChallenge.wordsDigest("other words")), proof),
            "other words",
        )

        // Corrupted signature bytes and malformed base64url
        val rawSig = Base64.getUrlDecoder().decode(proof.signatureBase64Url)
        rawSig[rawSig.lastIndex] = (rawSig.last().toInt() xor 0x01).toByte()
        val corrupted = proof.copy(
            signatureBase64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(rawSig),
        )
        assertFalse(StepUpVerifier.verify(pub, original, corrupted))
        assertFalse(StepUpVerifier.verify(pub, original, proof.copy(signatureBase64Url = "%%%not-base64%%%")))

        // Signature from a different keypair fails against the registered SPKI
        val (rogueSigner, _) = JcaP256StepUpSigner.generate("key-1")
        assertFalse(StepUpVerifier.verify(pub, original, rogueSigner.sign(original)))
    }

    @Test
    fun `what goes on the wire is keyId and signature, and nothing about how the key was unlocked`() {
        val (signer, _) = JcaP256StepUpSigner.generate("key-wire")
        val proof = signer.signWithMetadata(challenge(), StepUpAssuranceLevel.DEVICE_CREDENTIAL, confirmationCode = "42")
        val wire = proof.toWire()
        val encoded = LumenBoxJson.default.encodeToString(com.lumenopen.lumenbox.generated.models.StepUpProof.serializer(), wire)
        assertEquals(setOf("keyId", "signature"), LumenBoxJson.default.parseToJsonElement(encoded).jsonObject.keys)
        assertEquals(proof.signatureBase64Url, wire.signature)
    }

    @Test
    fun `user cancellation surfaces StepUpCancelledException without producing a proof`() {
        val cancellingSigner = object : StepUpSigner {
            override val keyId: String = "key-cancel"
            override fun publicKeySpki(): ByteArray = ByteArray(0)
            override fun sign(challenge: StepUpChallenge): StepUpProof {
                throw StepUpCancelledException("User tapped Cancel on BiometricPrompt")
            }
        }
        assertThrows(StepUpCancelledException::class.java) {
            cancellingSigner.sign(challenge())
        }
    }

    @Test
    fun `a challenge refuses empty identifiers and a line break in any of them, and StepUpProof round-trips JSON`() {
        assertThrows(IllegalArgumentException::class.java) { challenge(deviceId = "") }
        assertThrows(IllegalArgumentException::class.java) { challenge(itemId = "") }
        assertThrows(IllegalArgumentException::class.java) { challenge(decision = "") }
        // A line break would let a value pass for two lines of the server's text.
        assertThrows(IllegalArgumentException::class.java) { challenge(itemId = "ap-1\nallow:session") }
        assertThrows(IllegalArgumentException::class.java) { challenge(detail = "-\nx") }

        val (signer, pub) = JcaP256StepUpSigner.generate("key-json")
        val ch = challenge()
        val wire = LumenBoxJson.default.encodeToString(StepUpProof.serializer(), signer.sign(ch))
        val decoded = LumenBoxJson.default.decodeFromString(StepUpProof.serializer(), wire)
        assertEquals(setOf("keyId", "signatureBase64Url"), LumenBoxJson.default.parseToJsonElement(wire).jsonObject.keys)
        assertTrue(StepUpVerifier.verify(pub, ch, decoded))
    }

    @Test
    fun `three-tier StepUpPolicyCoordinator covers biometric, DEVICE_CREDENTIAL fallback, cancellation non-fallback, and unsecured policy`() = runTest {
        val (signer, pub) = JcaP256StepUpSigner.generate("key-tier")
        val ch = challenge(itemId = "ap_2273")

        var bioCalls = 0
        var credCalls = 0
        var explicitCalls = 0
        var capability = DeviceAuthCapability.BIOMETRIC_STRONG
        var bioThrowable: Throwable? = null
        var enteredExplicitCode: String? = null

        val fakeGate = object : StepUpPlatformGate {
            override fun probeCapability(): DeviceAuthCapability = capability

            override suspend fun signWithStrongBiometric(
                title: String,
                subtitle: String,
                challenge: StepUpChallenge,
            ): StepUpProof {
                bioCalls += 1
                bioThrowable?.let { throw it }
                return signer.signWithMetadata(challenge, StepUpAssuranceLevel.HARDWARE_BIOMETRIC)
            }

            override suspend fun signWithDeviceCredential(
                title: String,
                subtitle: String,
                challenge: StepUpChallenge,
            ): StepUpProof {
                credCalls += 1
                return signer.signWithMetadata(challenge, StepUpAssuranceLevel.DEVICE_CREDENTIAL)
            }

            override suspend fun promptAndSignExplicitChallenge(
                title: String,
                subtitle: String,
                expectedCode: String,
                challenge: StepUpChallenge,
            ): StepUpProof {
                explicitCalls += 1
                val code = enteredExplicitCode ?: expectedCode
                return signer.signWithMetadata(
                    challenge = challenge,
                    assuranceLevel = StepUpAssuranceLevel.APP_EXPLICIT_CHALLENGE,
                    confirmationCode = code,
                )
            }
        }

        val coordinator = StepUpPolicyCoordinator(fakeGate)

        // 1. Strong biometric available -> signs with hardware_biometric
        val bioProof = coordinator.authorizeAndSign("Approve", "Deploy", ch)
        assertEquals(1, bioCalls)
        assertEquals(0, credCalls)
        assertEquals(
            OpenEnum.Known(StepUpAssuranceLevel.HARDWARE_BIOMETRIC, "hardware_biometric"),
            bioProof.assuranceLevel,
        )
        assertNull(bioProof.challengeConfirmationCode)
        assertTrue(StepUpVerifier.verify(pub, ch, bioProof))

        // 2. Device without fingerprint hardware / biometric not enrolled, PIN set -> DEVICE_CREDENTIAL
        capability = DeviceAuthCapability.DEVICE_CREDENTIAL_ONLY
        val credProof = coordinator.authorizeAndSign("Approve", "Deploy", ch)
        assertEquals(1, bioCalls)
        assertEquals(1, credCalls)
        assertEquals(
            OpenEnum.Known(StepUpAssuranceLevel.DEVICE_CREDENTIAL, "device_credential"),
            credProof.assuranceLevel,
        )
        assertTrue(StepUpVerifier.verify(pub, ch, credProof))

        // 3. Biometric sensor fails/locks out mid-attempt -> seamlessly falls back to DEVICE_CREDENTIAL
        capability = DeviceAuthCapability.BIOMETRIC_STRONG
        bioThrowable = StepUpAuthenticationException(StepUpProblem.AUTHENTICATION_FAILED, detail = "sensor locked out")
        val lockoutFallback = coordinator.authorizeAndSign("Approve", "Deploy", ch)
        assertEquals(2, bioCalls)
        assertEquals(2, credCalls)
        assertEquals("device_credential", lockoutFallback.assuranceLevel?.rawValue)
        assertTrue(StepUpVerifier.verify(pub, ch, lockoutFallback))

        // 4. Explicit user cancellation NEVER falls back to DEVICE_CREDENTIAL!
        bioThrowable = StepUpCancelledException("User pressed Cancel")
        var cancelledThrown = false
        try {
            coordinator.authorizeAndSign("Approve", "Deploy", ch)
        } catch (_: StepUpCancelledException) {
            cancelledThrown = true
        }
        assertTrue(cancelledThrown)
        assertEquals(2, credCalls)

        // 5. Unsecured phone (no screen lock): blocked in organisation mode, 2-digit code in personal mode
        capability = DeviceAuthCapability.UNSECURED
        var blockedByOrgPolicy = false
        try {
            coordinator.authorizeAndSign(
                title = "Approve",
                subtitle = "Org",
                challenge = ch,
                policy = StepUpSecurityPolicy.ORGANISATION_DEFAULT,
            )
        } catch (_: StepUpScreenLockRequiredException) {
            blockedByOrgPolicy = true
        }
        assertTrue(blockedByOrgPolicy)
        assertEquals(0, explicitCalls)

        // Wrong 2-digit code in personal mode -> rejected
        enteredExplicitCode = "00"
        var mismatchThrown = false
        try {
            coordinator.authorizeAndSign(
                title = "Approve",
                subtitle = "Personal",
                challenge = ch,
                policy = StepUpSecurityPolicy.PERSONAL_DEFAULT,
            )
        } catch (_: StepUpExplicitChallengeMismatchException) {
            mismatchThrown = true
        }
        assertTrue(mismatchThrown)

        // Correct 2-digit code in personal mode -> app_explicit_challenge proof verifies
        enteredExplicitCode = ch.expectedExplicitConfirmationCode()
        val personalProof = coordinator.authorizeAndSign(
            title = "Approve",
            subtitle = "Personal",
            challenge = ch,
            policy = StepUpSecurityPolicy.PERSONAL_DEFAULT,
        )
        assertEquals("app_explicit_challenge", personalProof.assuranceLevel?.rawValue)
        assertEquals(ch.expectedExplicitConfirmationCode(), personalProof.challengeConfirmationCode)
        assertTrue(StepUpVerifier.verify(pub, ch, personalProof))
        assertFalse(StepUpVerifier.verify(pub, ch, personalProof.copy(challengeConfirmationCode = "00")))
    }
}
