package app.siliconear

import android.app.Application
import android.util.Log
import app.siliconear.model.ModelStore

/** Štart appky: modely nahrané cez adb do Android/data/…/files/import nainštaluje do vnútorného úložiska. */
class SiliconEarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Installer.runStartup(this) { ModelStore.installPending(this) { Log.i("SiliconEar", it) } }
    }
}
