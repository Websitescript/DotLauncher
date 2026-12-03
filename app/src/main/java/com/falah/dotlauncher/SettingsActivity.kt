package com.falah.dotlauncher

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = "Launcher settings"
        if (b == null) supportFragmentManager.beginTransaction().replace(android.R.id.content, Frag()).commit()
    }

    class Frag : PreferenceFragmentCompat() {
        private val saveL = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) try {
                requireContext().contentResolver.openOutputStream(uri)!!.use { it.write(Store.backup(requireContext()).toByteArray()) }
                toast("Backup saved")
            } catch (e: Exception) { toast("Backup failed") }
        }
        private val openL = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) try {
                val s = requireContext().contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                toast(if (Store.restore(requireContext(), s)) "Layout restored" else "Not a valid backup file")
            } catch (e: Exception) { toast("Restore failed") }
        }

        private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

        override fun onCreatePreferences(b: Bundle?, key: String?) {
            setPreferencesFromResource(R.xml.prefs, key)
            on("backup") { saveL.launch("dot-launcher-backup.json") }
            on("restore") { openL.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            on("reset") { Store.reset(requireContext()); toast("Home layout reset") }
            on("default") { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        }

        private fun on(k: String, f: () -> Unit) {
            findPreference<Preference>(k)?.setOnPreferenceClickListener { f(); true }
        }
    }
}
