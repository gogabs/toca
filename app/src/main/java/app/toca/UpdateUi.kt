package app.toca

import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

object UpdateUi {
    private var pendingApk: File? = null

    fun check(act: AppCompatActivity, silent: Boolean) {
        act.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Updater.check(act) } }
            if (act.isFinishing || act.isDestroyed) return@launch
            r.onSuccess { up ->
                Updater.markChecked(act)
                if (up == null) { if (!silent) toast(act, act.getString(R.string.upd_latest)) } else prompt(act, up)
            }
            r.onFailure { e ->
                if (!silent) toast(act, (e as? Updater.UpdateException)?.message ?: act.getString(R.string.upd_failed, e.message ?: ""))
            }
        }
    }

    private fun prompt(act: AppCompatActivity, up: Updater.Update) {
        val notes = up.notes.take(400)
        AlertDialog.Builder(act)
            .setTitle(R.string.upd_available)
            .setMessage(act.getString(R.string.upd_message, up.name, notes))
            .setPositiveButton(R.string.upd_install) { _, _ -> download(act, up) }
            .setNegativeButton(R.string.upd_later, null)
            .show()
    }

    private fun download(act: AppCompatActivity, up: Updater.Update) {
        val dlg = AlertDialog.Builder(act).setMessage(act.getString(R.string.upd_downloading, 0)).setCancelable(false).show()
        act.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.download(act, up) { p -> act.runOnUiThread { dlg.setMessage(act.getString(R.string.upd_downloading, p)) } }
                }
            }
            dlg.dismiss()
            r.onSuccess { f ->
                pendingApk = f
                if (!Updater.install(act, f)) toast(act, act.getString(R.string.upd_allow_unknown))
            }
            r.onFailure { e -> toast(act, (e as? Updater.UpdateException)?.message ?: act.getString(R.string.upd_failed, e.message ?: "")) }
        }
    }

    /** Se o usuário acabou de liberar "instalar apps desconhecidos", segue a instalação pendente. */
    fun resumePending(act: AppCompatActivity) {
        val f = pendingApk ?: return
        if (f.exists() && act.packageManager.canRequestPackageInstalls()) {
            pendingApk = null
            Updater.install(act, f)
        }
    }

    fun tokenDialog(act: AppCompatActivity) {
        val input = EditText(act).apply {
            hint = act.getString(R.string.upd_token_hint)
            setSingleLine()
            setText(Updater.token(act))
            minHeight = act.dp(48)
        }
        val box = android.widget.FrameLayout(act).apply { setPadding(act.dp(24), act.dp(8), act.dp(24), 0); addView(input) }
        AlertDialog.Builder(act)
            .setTitle(R.string.upd_token_title)
            .setMessage(R.string.upd_token_msg)
            .setView(box)
            .setPositiveButton(R.string.upd_token_save) { _, _ -> Updater.setToken(act, input.text.toString()) }
            .setNegativeButton(R.string.link_cancel, null)
            .show()
    }

    private fun toast(act: AppCompatActivity, s: String) = Toast.makeText(act, s, Toast.LENGTH_LONG).show()
}
