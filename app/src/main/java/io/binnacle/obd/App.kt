package io.binnacle.obd

import android.app.Application
import io.binnacle.obd.data.Db

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Db.get(this).writableDatabase // create + seed the Wrangler profile on first launch
    }
}
