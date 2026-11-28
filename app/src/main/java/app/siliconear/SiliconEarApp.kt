package app.siliconear

import android.app.Application
import android.util.Log
import app.siliconear.model.ModelStore

/** App start: installs models pushed over adb into Android/data/…/files/import into internal storage. */
class SiliconEarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Installer.runStartup(this) { ModelStore.installPending(this) { Log.i("SiliconEar", it) } }
    }
}
