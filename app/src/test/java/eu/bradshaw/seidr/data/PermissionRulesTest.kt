package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.PermissionRules.Next
import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionRulesTest {
    private fun next(missing: Boolean = true, answered: Boolean = false, refused: Boolean = false, silent: Boolean = false) =
        PermissionRules.next(missing, answered, refused, silent)

    @Test fun `explained before Android asks`() = assertEquals(Next.EXPLAIN, next())

    @Test fun `nothing to ask for`() {
        assertEquals(Next.NOTHING, next(missing = false))
        assertEquals(Next.NOTHING, next(missing = false, silent = true))
    }

    @Test fun `brought up once, whatever they said`() {
        assertEquals(Next.NOTHING, next(answered = true))
        assertEquals(Next.NOTHING, next(answered = true, silent = true))
    }

    @Test fun `a no from before Seiðr explained counts`() = assertEquals(Next.NOTHING, next(refused = true))

    @Test fun `nothing to explain when Android won't show anything`() = assertEquals(Next.JUST_ASK, next(silent = true))
}
