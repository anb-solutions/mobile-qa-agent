package com.anbsolutions.mobileqa.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScopeGateTest {
    private val myApp = "com.example.myapp"
    private val whoop = "com.whoop.android"
    private val tracker = "com.example.tracker"
    private val bank = "com.bank.mobile"
    private val permissionPrompt = "com.google.android.permissioncontroller"

    private val policy = Policy(mapOf(myApp to Mode.FULL, whoop to Mode.VIEW_ONLY, tracker to Mode.NAVIGATE))
    private val gate = ScopeGate(policy)

    private fun denied(d: Decision): Decision.Deny = assertIs<Decision.Deny>(d)

    @Test
    fun `every app is off unless granted`() {
        assertEquals(Mode.OFF, Policy().modeFor(bank))
        assertEquals(Mode.OFF, policy.modeFor(bank))
        assertEquals(Mode.OFF, policy.modeFor(null))
    }

    @Test
    fun `listing apps is always allowed`() {
        assertTrue(gate.decide(Action.LIST_APPS, foreground = bank).allowed)
    }

    @Test
    fun `an app that is not granted cannot be opened, read, or touched`() {
        denied(gate.decide(Action.OPEN_APP, foreground = myApp, target = bank))
        for (action in listOf(Action.READ_SCREEN, Action.SCREENSHOT, Action.SCROLL, Action.BACK, Action.TAP, Action.TYPE_TEXT)) {
            denied(gate.decide(action, foreground = bank))
        }
    }

    @Test
    fun `refusals never name the app in front`() {
        for (action in Action.entries) {
            val d = gate.decide(action, foreground = bank, target = myApp)
            if (d is Decision.Deny) assertFalse(d.reason.contains(bank), "Leaked package in: ${d.reason}")
        }
    }

    @Test
    fun `the gate uses the app actually in front, not the one the agent opened`() {
        // The agent opened an allowed app, but something else is now in front.
        assertTrue(gate.decide(Action.OPEN_APP, foreground = null, target = myApp).allowed)
        denied(gate.decide(Action.READ_SCREEN, foreground = bank, target = myApp))
    }

    @Test
    fun `unknown foreground is refused`() {
        denied(gate.decide(Action.READ_SCREEN, foreground = null))
    }

    @Test
    fun `view only allows looking and scrolling but not tapping or typing`() {
        for (action in listOf(Action.READ_SCREEN, Action.SCREENSHOT, Action.SCROLL, Action.BACK)) {
            assertTrue(gate.decide(action, foreground = whoop).allowed, "$action should be allowed")
        }
        val tap = denied(gate.decide(Action.TAP, foreground = whoop))
        assertTrue(tap.reason.contains("navigate"))
        denied(gate.decide(Action.TYPE_TEXT, foreground = whoop))
    }

    @Test
    fun `navigate adds tapping but not typing`() {
        assertTrue(gate.decide(Action.TAP, foreground = tracker).allowed)
        val type = denied(gate.decide(Action.TYPE_TEXT, foreground = tracker))
        assertTrue(type.reason.contains("full"))
    }

    @Test
    fun `full allows everything in that app`() {
        for (action in Action.entries.filter { it != Action.OPEN_APP }) {
            assertTrue(gate.decide(action, foreground = myApp).allowed, "$action should be allowed")
        }
        assertTrue(gate.decide(Action.OPEN_APP, foreground = null, target = myApp).allowed)
    }

    @Test
    fun `invalid package names are refused`() {
        denied(gate.decide(Action.OPEN_APP, foreground = null, target = "not a package"))
        denied(gate.decide(Action.OPEN_APP, foreground = null, target = null))
        denied(gate.decide(Action.OPEN_APP, foreground = null, target = "$myApp; rm -rf /"))
    }

    @Test
    fun `permission prompts can be answered by apps that may tap`() {
        assertTrue(gate.decide(Action.READ_SCREEN, foreground = permissionPrompt, lastAllowed = myApp).allowed)
        assertTrue(gate.decide(Action.TAP, foreground = permissionPrompt, lastAllowed = tracker).allowed)
        assertTrue(gate.decide(Action.BACK, foreground = permissionPrompt, lastAllowed = myApp).allowed)
    }

    @Test
    fun `permission prompts cannot be typed into or answered by view only apps`() {
        denied(gate.decide(Action.TYPE_TEXT, foreground = permissionPrompt, lastAllowed = myApp))
        denied(gate.decide(Action.TAP, foreground = permissionPrompt, lastAllowed = whoop))
        denied(gate.decide(Action.READ_SCREEN, foreground = permissionPrompt, lastAllowed = bank))
        denied(gate.decide(Action.READ_SCREEN, foreground = permissionPrompt, lastAllowed = null))
    }

    @Test
    fun `scope check after an action`() {
        assertTrue(gate.inScope(myApp))
        assertTrue(gate.inScope(whoop))
        assertTrue(gate.inScope(permissionPrompt))
        assertFalse(gate.inScope(bank))
        assertFalse(gate.inScope("com.android.systemui"))
        assertFalse(gate.inScope(null))
    }
}

class PolicyTest {
    @Test
    fun `round trips through its stored form`() {
        val p = Policy().with("com.a.b", Mode.FULL).with("com.c.d", Mode.VIEW_ONLY)
        assertEquals(p, Policy.decode(p.encode()))
    }

    @Test
    fun `turning an app off removes it`() {
        val p = Policy().with("com.a.b", Mode.FULL).with("com.a.b", Mode.OFF)
        assertTrue(p.apps.isEmpty())
        assertEquals("", p.encode())
    }

    @Test
    fun `malformed or unknown entries are dropped, leaving the app off`() {
        val p = Policy.decode("com.a.b=full\ncom.c.d=admin\nnot a package=full\n=full\ncom.e.f\ncom.g.h=off")
        assertEquals(mapOf("com.a.b" to Mode.FULL), p.apps)
    }

    @Test
    fun `empty or missing policy grants nothing`() {
        assertTrue(Policy.decode(null).apps.isEmpty())
        assertTrue(Policy.decode("").apps.isEmpty())
    }

    @Test
    fun `modes are cumulative`() {
        for ((i, mode) in Mode.entries.withIndex()) {
            for (higher in Mode.entries.drop(i)) {
                for (action in Action.entries) {
                    if (mode.allows(action)) assertTrue(higher.allows(action), "$higher should allow $action")
                }
            }
        }
    }
}

class CoordinateSpaceTest {
    // A 1080x2400 phone with a 100px status bar and 60px navigation bar, scaled to 720 wide.
    private val space = CoordinateSpace(screenWidth = 1080, screenHeight = 2400, cropTop = 100, cropBottom = 60)

    @Test
    fun `scales to the maximum width and removes the bars`() {
        assertEquals(720, space.agentWidth)
        assertEquals(1493, space.agentHeight) // (2400 - 160) * 2/3
    }

    @Test
    fun `round trips points`() {
        val p = space.toScreen(360, 500)!!
        assertEquals(360, space.toAgentX(p.x))
        assertEquals(500, space.toAgentY(p.y))
    }

    @Test
    fun `the top of agent space is just below the status bar`() {
        assertEquals(ScreenPoint(0, 100), space.toScreen(0, 0))
    }

    @Test
    fun `points outside the visible app area are refused`() {
        assertNull(space.toScreen(-1, 10))
        assertNull(space.toScreen(10, -1))
        assertNull(space.toScreen(720, 10))
        assertNull(space.toScreen(10, 1493))
    }

    @Test
    fun `no agent point can reach the status bar or navigation bar`() {
        for (x in 0 until space.agentWidth step 37) {
            for (y in 0 until space.agentHeight step 41) {
                val p = space.toScreen(x, y)!!
                assertTrue(space.isInAppArea(p), "($x,$y) mapped to $p")
            }
        }
        assertTrue(space.isInAppArea(space.toScreen(space.agentWidth - 1, space.agentHeight - 1)!!))
        assertFalse(space.isInAppArea(ScreenPoint(10, 50)))
        assertFalse(space.isInAppArea(ScreenPoint(10, 2350)))
    }

    @Test
    fun `small screens are not scaled`() {
        val small = CoordinateSpace(screenWidth = 600, screenHeight = 1000, cropTop = 0, cropBottom = 0)
        assertEquals(1.0, small.scale)
        assertEquals(ScreenPoint(10, 20), small.toScreen(10, 20))
    }
}
