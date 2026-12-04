package pl.jardol.e2stream.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import uk.co.caprica.vlcj.player.base.MediaPlayer
import java.io.File

/** VLC 3 exposes the automatic deinterlace state through its core object variables. */
internal object VlcAutoDeinterlace {
    fun configure(player: MediaPlayer, mode: String) {
        check(System.getProperty("os.name").startsWith("Windows") && Native.POINTER_SIZE == 8 &&
            VlcRuntime.version?.startsWith("3.") == true) {
            "Automatyczne wykrywanie przeplotu wymaga VLC 3.x dla Windows 64-bit."
        }
        try {
            val directory = VlcRuntime.loaded?.dir
            val library = NativeLibrary.getInstance(if (directory != null) File(directory, "libvlccore.dll").path else "libvlccore")
            val setter = library.getFunction("var_SetChecked")
            val name = Memory((mode.toByteArray(Charsets.UTF_8).size + 1).toLong())
            name.setString(0, mode, "UTF-8")
            // On Windows x64 the eight-byte VLC 3 union is passed in an integer register.
            val pointer = player.mediaPlayerInstance().pointer
            check(setter.invokeInt(arrayOf(pointer, "deinterlace-mode", 0x40, name)) == 0) {
                "VLC nie przyjął metody usuwania przeplotu."
            }
            check(setter.invokeInt(arrayOf(pointer, "deinterlace", 0x30, -1L)) == 0) {
                "VLC nie przyjął automatycznego wykrywania przeplotu."
            }
        } catch (e: LinkageError) {
            throw IllegalStateException("VLC nie obsługuje automatycznego wykrywania przeplotu.", e)
        }
    }
}
