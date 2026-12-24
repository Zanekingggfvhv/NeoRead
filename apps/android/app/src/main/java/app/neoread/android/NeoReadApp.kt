package app.neoread.android

import android.app.Application

class NeoReadApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NeoReadServer.init(this)
        AndroidOCRBridge.init(this)
    }
}
