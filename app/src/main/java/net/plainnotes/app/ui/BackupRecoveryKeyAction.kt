package net.plainnotes.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.plainnotes.app.R
import net.plainnotes.app.data.BackupRecoveryKey
import net.plainnotes.app.security.Session
import net.plainnotes.app.security.launchPicker

/** The document picker belongs to the same authorization as the open backup dialog. */
@Composable
internal fun BackupRecoveryKeyAction(
    export:Boolean,
    beforePicker:()->Boolean={true},
    afterPicker:()->Unit={},
    onKey:(CharArray)->Unit
) {
    val context=LocalContext.current
    val keys=remember(context) { BackupRecoveryKey(context) }
    val scope=rememberCoroutineScope()
    val deliver by rememberUpdatedState(onKey)
    var owner by remember { mutableStateOf<Session.Authorization?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun load(source:Uri?,authorization:Session.Authorization) {
        busy=true
        failed=false
        scope.launch {
            var secret:CharArray?=null
            try {
                withContext(Dispatchers.IO) { secret=source?.let(keys::read) ?: keys.password() }
                if(Session.authorization.value==authorization) {
                    deliver(checkNotNull(secret))
                    secret=null
                }
            } catch(e:CancellationException) {
                throw e
            } catch(_:Exception) {
                failed=true
            } finally {
                secret?.fill('\u0000')
                busy=false
            }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val authorization=owner
        owner=null
        authorization?.generation?.let(Session::consumePicker)
        if(authorization!=null)afterPicker()
        if(authorization!=null && Session.authorization.value==authorization && uri?.scheme=="content")load(uri,authorization)
    }
    DisposableEffect(Unit) {
        onDispose {
            owner?.let {Session.consumePicker(it.generation);afterPicker()}
        }
    }
    if(!export || keys.available) {
        Button(enabled=!busy && owner==null,onClick={
            val authorization=Session.authorization.value
            if(export)load(null,authorization) else if(beforePicker()) {
                failed=false
                owner=authorization
                try {picker.launchPicker(arrayOf("*/*"))}
                catch(_:Exception) {owner=null;afterPicker();failed=true}
            }
        }) {Text(stringResource(if(export)R.string.backup_use_saved_key else R.string.backup_select_key))}
        if(failed)Text(stringResource(R.string.backup_key_failed))
    }
}
