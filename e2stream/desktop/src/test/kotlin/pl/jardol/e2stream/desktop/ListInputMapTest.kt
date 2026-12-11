package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class ListInputMapTest {
    @Test
    fun fixedKeysCannotBeRemapped() {
        val parsed = ListInputMap.parse("OK=UP,BACK=DOWN,DIGIT_1=WATCH,UP=NEXT,INFO=EVENT")
        assertEquals(mapOf(VirtualRemoteKey.UP to ListInputAction.NEXT, VirtualRemoteKey.INFO to ListInputAction.EVENT), parsed)
        assertEquals(parsed, ListInputMap.parse(ListInputMap.encode(parsed)))
    }
}
