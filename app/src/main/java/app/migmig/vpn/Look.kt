package app.migmig.vpn

/** The colors of one visit. [text] is a little darker than [letters] where small text needs it. */
class Look private constructor(val letters: Int, val lines: Int, val text: Int) {
    companion object {
        private val ALL = listOf(
            Look(0xFF5E3519.toInt(), 0xFFE79A1B.toInt(), 0xFF5E3519.toInt()), // brown with honey
            Look(0xFFC8611A.toInt(), 0xFFC8611A.toInt(), 0xFFAD4E0E.toInt()), // burnt orange
            Look(0xFF22405F.toInt(), 0xFF22405F.toInt(), 0xFF22405F.toInt()), // dark blue
        )

        /** Random, but never the same as last time, also after the phone was restarted. */
        fun next(store: Store): Look {
            val i = ALL.indices.filter { it != store.lastLook }.random()
            store.lastLook = i
            return ALL[i]
        }
    }
}
