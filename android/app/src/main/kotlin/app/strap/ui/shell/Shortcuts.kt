package app.strap.ui.shell

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.strap.MainActivity
import app.strap.R

/**
 * The launcher's long-press shortcuts. Published from code rather than `shortcuts.xml`, so the
 * demo build (another package) gets them too. Each opens [MainActivity] with [EXTRA] set.
 */
enum class Shortcut(val label: String, val icon: Int) {
    COFFEE("Log coffee", R.drawable.ic_shortcut_coffee),
    SESSION("Add session", R.drawable.ic_shortcut_add),
    SYNC("Sync now", R.drawable.ic_shortcut_sync),
    FIND("Find strap", R.drawable.ic_shortcut_find),
    ;

    companion object {
        const val EXTRA: String = "shortcut"

        fun of(intent: Intent?): Shortcut? = intent?.getStringExtra(EXTRA)?.let { n -> entries.firstOrNull { it.name == n } }

        /** Sets the four shortcuts; cheap, so the app does it on every start. */
        fun publish(context: Context) {
            val shortcuts = entries.mapIndexed { i, s ->
                ShortcutInfoCompat.Builder(context, s.name.lowercase())
                    .setShortLabel(s.label)
                    .setIcon(IconCompat.createWithResource(context, s.icon))
                    .setRank(i)
                    .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA, s.name)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    .build()
            }
            runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts) }
        }
    }
}
