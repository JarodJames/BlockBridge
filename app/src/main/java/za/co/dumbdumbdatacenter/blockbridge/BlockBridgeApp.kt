package za.co.dumbdumbdatacenter.blockbridge

import android.app.Application
import za.co.dumbdumbdatacenter.blockbridge.bridge.BridgeLog
import za.co.dumbdumbdatacenter.blockbridge.data.PresetStore

class BlockBridgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        BridgeLog.init(this)
        BridgeLog.debug = PresetStore.get(this).settings.value.debug
    }
}
