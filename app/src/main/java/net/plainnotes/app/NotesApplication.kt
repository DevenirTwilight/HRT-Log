package net.plainnotes.app
import android.app.Application
import android.content.*
import android.os.UserManager
import androidx.core.content.ContextCompat
import androidx.work.*
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import net.plainnotes.app.data.AutomaticBackup
import net.plainnotes.app.data.DatabaseAccess
import net.plainnotes.app.reminder.ReminderEntryPoint
import java.util.concurrent.TimeUnit

@HiltAndroidApp class NotesApplication:Application(), Configuration.Provider {
    override val workManagerConfiguration:Configuration get()=Configuration.Builder().build()
    override fun onCreate() {
        super.onCreate()
        val receiver=object:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){if(i.action==Intent.ACTION_USER_UNLOCKED) startMaintenance()}}
        ContextCompat.registerReceiver(this,receiver,IntentFilter(Intent.ACTION_USER_UNLOCKED),ContextCompat.RECEIVER_NOT_EXPORTED)
        if(getSystemService(UserManager::class.java).isUserUnlocked)startMaintenance()
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            AutomaticBackup.changes.collect { AutomaticBackupWorker.enqueue(this@NotesApplication) }
        }
    }
    private fun startMaintenance() {
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("reminder-maintenance",ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MaintenanceWorker>(6,TimeUnit.HOURS).build())
        AutomaticBackupWorker.enqueue(this)
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("automatic-backup-retry",ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AutomaticBackupWorker>(1,TimeUnit.HOURS).build())
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            net.plainnotes.app.privacy.TransMemoImportCopies.startup({noBackupFilesDir},true)
            runCatching{EntryPointAccessors.fromApplication(this@NotesApplication,ReminderEntryPoint::class.java).coordinator().sync()} }
    }
}
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface AutomaticBackupEntryPoint {fun database():DatabaseAccess}

class AutomaticBackupWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters) {
    override suspend fun doWork():Result=try {
        if(!applicationContext.getSystemService(UserManager::class.java).isUserUnlocked) {
            Result.retry()
        } else {
            if(AutomaticBackup(applicationContext).enabled) {
                EntryPointAccessors.fromApplication(applicationContext,AutomaticBackupEntryPoint::class.java)
                    .database().deliverAutomaticBackups()
            }
            Result.success()
        }
    }catch(e:CancellationException){throw e}
    catch(_:Exception){Result.retry()}

    companion object {
        fun enqueue(context:Context) {
            if(AutomaticBackup(context).enabled)WorkManager.getInstance(context).enqueueUniqueWork(
                "automatic-backup",ExistingWorkPolicy.APPEND_OR_REPLACE,OneTimeWorkRequestBuilder<AutomaticBackupWorker>().build()
            )
        }
    }
}
class MaintenanceWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=try{
        EntryPointAccessors.fromApplication(applicationContext,ReminderEntryPoint::class.java).coordinator().sync();Result.success()
    }catch(_:Exception){Result.retry()}
}
