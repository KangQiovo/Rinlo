package io.github.kangqiovo.rinlo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Only system broadcasts. A package replacement cannot exercise boot consent. */
class MessageContinuityBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (action == Intent.ACTION_BOOT_COMPLETED) BackgroundDelivery.afterBoot(app)
                else BackgroundDelivery.afterPackageReplacement(app)
            } catch (_: Exception) {
                // An inaccessible store must not start a receiver or invalidate the login.
            } finally {
                pending.finish()
            }
        }
    }
}
