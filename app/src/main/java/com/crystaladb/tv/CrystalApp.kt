package com.crystaladb.tv

import android.app.Application
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.adb.NsdDiscovery
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ir.IrTransmitter

object Services {
    lateinit var repo: Repository
    lateinit var ir: IrTransmitter
    lateinit var adb: AdbManager
    lateinit var nsd: NsdDiscovery

    fun init(app: Application) {
        repo = Repository(app)
        ir = IrTransmitter(app)
        adb = AdbManager(app, repo)
        nsd = NsdDiscovery(app)
    }
}

class CrystalApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Services.init(this)
    }
}
