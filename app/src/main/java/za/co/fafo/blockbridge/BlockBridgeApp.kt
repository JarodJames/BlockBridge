package za.co.fafo.blockbridge

import android.app.Application
import za.co.fafo.blockbridge.bridge.BridgeLog
import za.co.fafo.blockbridge.data.PresetStore
import za.co.fafo.blockbridge.service.BridgeService

class BlockBridgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        BridgeLog.init(this)
        BridgeLog.debug = PresetStore.get(this).settings.value.debug
        BridgeService.ensureChannel(this)
    }
}
