package com.beamjason.xiaorichang

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import com.beamjason.xiaorichang.data.AppTheme
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.data.SecureCredentialStore
import com.beamjason.xiaorichang.data.ThemeStore
import com.beamjason.xiaorichang.net.SchoolAccount
import com.beamjason.xiaorichang.security.SecureStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal data class TimetableAuthSnapshot(
    val account: SchoolAccount?,
    val theme: AppTheme
)

/**
 * Main-process-only private bound service that supplies a read-only snapshot of saved
 * school credentials and the current app theme to the isolated `:timetable` WebView process
 * over same-UID Binder IPC, eliminating cross-process SharedPreferences access.
 */
class TimetableAuthService : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (Binder.getCallingUid() != Process.myUid()) {
                throw SecurityException("Unauthorized caller UID for TimetableAuthService")
            }
            return when (code) {
                TRANSACTION_READ_SNAPSHOT -> {
                    data.enforceInterface(DESCRIPTOR)
                    val account = runCatching {
                        SchoolSessionRenewer(
                            SecureCredentialStore(SecureStore(applicationContext))
                        ).savedAccount()
                    }.getOrNull()
                    val themeRaw = runCatching {
                        ThemeStore(applicationContext).theme.value.raw
                    }.getOrDefault(AppTheme.CLEAR.raw)
                    reply?.writeNoException()
                    if (account != null) {
                        reply?.writeInt(1)
                        reply?.writeString(account.account)
                        reply?.writeString(account.password)
                        reply?.writeInt(if (account.paused) 1 else 0)
                    } else {
                        reply?.writeInt(0)
                    }
                    reply?.writeString(themeRaw)
                    true
                }
                else -> super.onTransact(code, data, reply, flags)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        private const val DESCRIPTOR = "com.beamjason.xiaorichang.ITimetableAuthService"
        private const val TRANSACTION_READ_SNAPSHOT = IBinder.FIRST_CALL_TRANSACTION
        private const val BIND_TIMEOUT_MS = 5_000L

        internal suspend fun fetchSnapshot(context: Context): TimetableAuthSnapshot {
            val appContext = context.applicationContext
            val connected = CompletableDeferred<IBinder>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service != null) {
                        connected.complete(service)
                    } else {
                        connected.completeExceptionally(IllegalStateException("TimetableAuthService returned null binder"))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    connected.completeExceptionally(IllegalStateException("TimetableAuthService disconnected"))
                }

                override fun onBindingDied(name: ComponentName?) {
                    connected.completeExceptionally(IllegalStateException("TimetableAuthService binding died"))
                }

                override fun onNullBinding(name: ComponentName?) {
                    connected.completeExceptionally(IllegalStateException("TimetableAuthService returned null binding"))
                }
            }
            val intent = Intent(appContext, TimetableAuthService::class.java)
            val bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
                runCatching { appContext.unbindService(connection) }
                throw IllegalStateException("Unable to bind TimetableAuthService")
            }
            return try {
                val remote = withTimeout(BIND_TIMEOUT_MS) { connected.await() }
                withContext(Dispatchers.IO) {
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(DESCRIPTOR)
                        if (!remote.transact(TRANSACTION_READ_SNAPSHOT, data, reply, 0)) {
                            throw IllegalStateException("TimetableAuthService IPC transaction failed")
                        }
                        reply.readException()
                        val account = if (reply.readInt() == 1) {
                            val name = reply.readString().orEmpty()
                            val password = reply.readString()
                            val paused = reply.readInt() == 1
                            if (name.isNotEmpty()) {
                                SchoolAccount(account = name, password = password, paused = paused)
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                        val theme = AppTheme.fromRaw(reply.readString())
                        TimetableAuthSnapshot(account = account, theme = theme)
                    } finally {
                        data.recycle()
                        reply.recycle()
                    }
                }
            } finally {
                runCatching { appContext.unbindService(connection) }
            }
        }
    }
}
