package app.finlet.android.session

import app.finlet.android.FakeSecureStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentGateKeeperTest {
    @Test fun pinVerifyAcceptsCorrectPinAndClearsDeclinedSetupMarker() {
        val vault = FakeSecureStore()
        val gate = ParentGateKeeper(vault)

        gate.declinePinSetup("server")
        assertTrue(gate.pinSetupDeclined("server"))

        assertTrue(gate.setPin("server", "1234"))

        assertTrue(gate.pinIsSet("server"))
        assertFalse(gate.pinSetupDeclined("server"))
        assertTrue(gate.verifyPin("server", "1234"))
    }

    @Test fun pinAndMathShareTheThreeStrikeLockout() {
        val gate = ParentGateKeeper(FakeSecureStore())
        assertTrue(gate.setPin("server", "1234"))

        assertFalse(gate.verifyPin("server", "0000"))
        assertFalse(gate.registerMathAttempt("server", correct = false))
        assertFalse(gate.verifyPin("server", "1111"))

        assertTrue(gate.lockoutRemainingMillis("server") > 0)
        assertFalse(gate.verifyPin("server", "1234"))
        assertFalse(gate.registerMathAttempt("server", correct = true))
    }
}
