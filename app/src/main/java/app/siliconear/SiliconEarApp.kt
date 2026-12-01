package app.siliconear

import android.app.Application
import app.siliconear.model.ModelStore

/** App start: installs models pushed over adb into Android/data/…/files/import into internal storage. */
class SiliconEarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        Installer.runStartup(this) { ModelStore.installPending(this) { AppLog.i(it) } }
    }
}
