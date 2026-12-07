package com.yunsmall.usbipdcpp

import android.app.Activity
import android.content.Intent
import com.limelight.binding.PlatformBinding
import com.limelight.computers.ComputerDatabaseManager
import com.limelight.computers.IdentityManager
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.utils.ServerHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun desktopIntent(activity: Activity, host: String, showPin: (String?) -> Unit): Intent =
    withContext(Dispatchers.IO) {
        val address = ComputerDetails.AddressTuple(host, NvHTTP.DEFAULT_HTTP_PORT)
        val id = IdentityManager(activity).uniqueId
        val crypto = PlatformBinding.getCryptoProvider(activity)
        val discovery = NvHTTP(address,0,id,null,crypto)
        val discovered = discovery.getComputerDetails(true)
        val db = ComputerDatabaseManager(activity)
        try {
            val saved = db.getComputerByUUID(discovered.uuid)
            var http = NvHTTP(address,discovered.httpsPort,id,saved?.serverCert,crypto)
            var computer = http.getComputerDetails(true)
            var certificate = saved?.serverCert
            if (certificate == null || computer.pairState != PairingManager.PairState.PAIRED) {
                val pin = PairingManager.generatePinString()
                withContext(Dispatchers.Main) { showPin(pin) }
                val pairing = http.pairingManager
                val result = try { pairing.pair(http.getServerInfo(true),pin) }
                    finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { showPin(null) } }
                check(result == PairingManager.PairState.PAIRED) { "Sunshine 配对未完成，请确认主机中的 PIN 后重试。" }
                certificate = requireNotNull(pairing.pairedCert)
                http = NvHTTP(address,discovered.httpsPort,id,certificate,crypto)
                computer = http.getComputerDetails(true)
                computer.serverCert=certificate
                computer.manualAddress=address
                check(db.updateComputer(computer)) { "无法保存电脑配对信息" }
            }
            check(computer.uuid==discovered.uuid && computer.pairState==PairingManager.PairState.PAIRED) { "请重新配对这台电脑" }
            computer.serverCert=certificate
            computer.activeAddress=address
            val desktop=http.appList.firstOrNull { it.appName.trim().equals("Desktop",true) || it.appName.trim()=="桌面" }
                ?: error("Sunshine 未发布 Desktop 或「桌面」应用，请在电脑端检查应用列表。")
            check(computer.runningGameId==0 || computer.runningGameId==desktop.appId) { "电脑正在串流其他应用，请结束该会话后再进入桌面。" }
            ServerHelper.createStartIntent(activity,desktop,computer,id)
        } finally { db.close() }
    }
