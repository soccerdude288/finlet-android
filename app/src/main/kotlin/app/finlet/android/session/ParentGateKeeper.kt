package app.finlet.android.session

import app.finlet.android.data.SecureStore
import app.finlet.core.parental.GateLockout
import app.finlet.core.parental.ParentPin

/**
 * The real [ParentGate]: PIN blobs and the shared gate-lockout counter live
 * in the vault's blob namespace (surviving sign-out, like the iOS Keychain
 * blobs). Keys mirror iOS: "parentPIN|<serverID>", "gateLock|<serverID>".
 */
class ParentGateKeeper(private val vault: SecureStore) : ParentGate {

    private val pin = ParentPin()

    private fun pinKey(serverId: String) = "parentPIN|$serverId"
    private fun lockKey(serverId: String) = "gateLock|$serverId"
    private fun declinedKey(serverId: String) = "pinSetupDeclined|$serverId"

    private fun lockout(serverId: String): GateLockout =
        GateLockout.decode(vault.blob(lockKey(serverId))?.encodeToByteArray())

    private fun persist(serverId: String, lockout: GateLockout) {
        val blob = lockout.encode()
        if (blob == null) {
            vault.removeBlob(lockKey(serverId))
        } else {
            vault.setBlob(lockKey(serverId), blob.decodeToString())
        }
    }

    override fun pinIsSet(serverId: String): Boolean = vault.blob(pinKey(serverId)) != null

    override fun verifyPin(serverId: String, pin: String): Boolean {
        val lockout = lockout(serverId)
        if (lockout.isLockedOut) return false
        val blob = vault.blob(pinKey(serverId)) ?: return false
        val result = this.pin.verify(pin, blob.encodeToByteArray())
        // Legacy plaintext blobs re-store hashed on any verify.
        result.migratedBlob?.let { vault.setBlob(pinKey(serverId), it.decodeToString()) }
        return when (result.check) {
            ParentPin.Check.MATCH -> {
                lockout.reset()
                persist(serverId, lockout)
                true
            }
            ParentPin.Check.MISMATCH -> {
                lockout.registerFailure()
                persist(serverId, lockout)
                false
            }
            // Unreadable blob: neither a match nor a strike.
            ParentPin.Check.UNREADABLE -> false
        }
    }

    /** Millis until gate submissions are accepted again (0 = not locked). */
    override fun lockoutRemainingMillis(serverId: String): Long = lockout(serverId).remainingMillis

    /** One math-gate answer, sharing the PIN's strike counter. */
    override fun registerMathAttempt(serverId: String, correct: Boolean): Boolean {
        val lockout = lockout(serverId)
        val accepted = lockout.attempt(correct)
        persist(serverId, lockout)
        return accepted
    }

    override fun setPin(serverId: String, pin: String): Boolean {
        val blob = this.pin.encode(pin) ?: return false
        vault.setBlob(pinKey(serverId), blob.decodeToString())
        vault.removeBlob(declinedKey(serverId))
        return true
    }

    override fun clearPin(serverId: String) = vault.removeBlob(pinKey(serverId))

    override fun pinSetupDeclined(serverId: String): Boolean = vault.blob(declinedKey(serverId)) != null

    override fun declinePinSetup(serverId: String) = vault.setBlob(declinedKey(serverId), "1")
}
