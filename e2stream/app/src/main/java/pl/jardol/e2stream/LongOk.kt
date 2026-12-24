package pl.jardol.e2stream

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.AdapterView
import android.widget.ListView

/**
 * Krótkie i długie OK z czasem z ustawień zamiast systemowego progu przytrzymania.
 * Krótka akcja wykonuje się dopiero po puszczeniu klawisza, długa — po upływie czasu
 * przytrzymania; puszczenie bez wcześniejszego naciśnięcia (np. resztka OK z innego okna) jest ignorowane.
 */
class LongOk(
    private val delayMs: () -> Long,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private var pending: Runnable? = null
    private var down = false

    /** Obsługuje zdarzenie klawisza OK; zawsze je pochłania. */
    fun onKey(event: KeyEvent, onShort: () -> Unit, onLong: () -> Unit): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                cancel()
                down = true
                val task = Runnable {
                    pending = null
                    down = false
                    onLong()
                }
                pending = task
                handler.postDelayed(task, delayMs())
            }
            KeyEvent.ACTION_UP -> {
                val shortPress = pending != null && down && !event.isCanceled
                cancel()
                if (shortPress) onShort()
            }
        }
        return true
    }

    fun cancel() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        down = false
    }

    companion object {
        const val DEFAULT_MS = 800
        val CHOICES_MS = listOf(500, 800, 1000, 1500)

        fun isOk(keyCode: Int) =
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

        /** Krótkie OK na liście: kliknięcie zaznaczonego wiersza. */
        fun clickSelected(list: ListView) {
            val pos = list.selectedItemPosition
            if (pos == AdapterView.INVALID_POSITION) return
            list.performItemClick(list.selectedView, pos, list.getItemIdAtPosition(pos))
        }

        /** Długie OK na liście: akcja przytrzymania zaznaczonego wiersza (jak systemowe długie kliknięcie). */
        fun longClickSelected(list: ListView) {
            val pos = list.selectedItemPosition
            if (pos == AdapterView.INVALID_POSITION || !list.isLongClickable) return
            if (!list.isAttachedToWindow || !list.isShown) return
            list.onItemLongClickListener?.onItemLongClick(list, list.selectedView, pos, list.getItemIdAtPosition(pos))
        }
    }
}
