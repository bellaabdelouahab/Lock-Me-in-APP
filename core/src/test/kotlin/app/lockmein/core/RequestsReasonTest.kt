package app.lockmein.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RequestsReasonTest {
    private val req = ChangeRequest(RequestKind.BLOCKED_REMOVE, "com.x", 1_000L)

    @Test
    fun aReasonIsKeptWhenAskedAgainAndGoesIntoHistory() {
        var list = Requests.withReason(Requests.add(emptyList(), req), req.id, "  need it for the bank OTP  ")
        assertEquals("need it for the bank OTP", list.single().reason)
        list = Requests.add(list, req.copy(requestedAtMillis = 2_000L), 2_000L)
        assertEquals(2, list.single().count)
        assertEquals("need it for the bank OTP", list.single().reason)
        val (_, resolved) = Requests.resolve(list, req.id, RequestResolution.DISMISSED, Instant.ofEpochMilli(3_000L))
        assertEquals("need it for the bank OTP", resolved!!.reason)
        assertNull(Requests.withReason(list, req.id, " ").single().reason)
    }
}
