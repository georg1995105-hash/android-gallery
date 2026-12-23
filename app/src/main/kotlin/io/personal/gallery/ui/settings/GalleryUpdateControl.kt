package io.personal.gallery.ui.settings

import android.content.Intent
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.personal.gallery.ui.common.GalleryDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.personal.gallery.core.GalleryUpdatePolicy.Release
import io.personal.gallery.data.update.GalleryInstallEvents
import io.personal.gallery.data.update.GalleryUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

@Composable
internal fun GalleryUpdateControl(){
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick={open=true}) { Text("Проверить обновления") }
    if(open) UpdateDialog { open=false }
}

private enum class Step { CHECK, CURRENT, AVAILABLE, DOWNLOAD, READY, PERMISSION, STAGE, WAIT, SYSTEM, RESULT, ERROR }
@Composable private fun UpdateDialog(close:()->Unit){
    val ctx=LocalContext.current
    val updater=remember(ctx){GalleryUpdater(ctx)}
    val scope=rememberCoroutineScope()
    var step by rememberSaveable { mutableStateOf(Step.CHECK) }
    var fields by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val release=remember(fields){fields.takeIf{it.size==5}?.let{Release(it[0].toLong(),it[1],it[2],it[3].toLong(),it[4])}}
    var message by rememberSaveable {mutableStateOf("")}
    var work by remember {mutableStateOf<Job?>(null)}
    var sid by rememberSaveable {mutableIntStateOf(-1)}
    val events by GalleryInstallEvents.state.collectAsState()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var resumed by remember {mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    DisposableEffect(lifecycle){val obs=LifecycleEventObserver{_,_->resumed=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}
        lifecycle.addObserver(obs);onDispose{lifecycle.removeObserver(obs)} }
    fun fail(e:Exception){
        if(e is CancellationException)throw e
        val safe=e.localizedMessage.orEmpty()
        message=when {
            e is java.net.UnknownHostException -> "Нет соединения с сервером обновлений."
            e is java.net.SocketTimeoutException -> "Сервер не ответил вовремя. Повторите позже."
            safe.none { it in 'А'..'я' } || "://" in safe || "?" in safe -> "Не удалось завершить обновление. Проверьте соединение и повторите."
            else -> safe.take(160)
        };step=Step.ERROR
    }
    suspend fun checkRelease(){
        try{step=Step.CHECK;val next=updater.check()
            fields=if(next==null)arrayListOf() else arrayListOf(next.code.toString(),next.name,next.url,next.size.toString(),next.sha)
            step=if(next==null)Step.CURRENT else Step.AVAILABLE}catch(e:Exception){fail(e)}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(updater.installAllowed)step=Step.READY else {message="Установка не разрешена. Обновление не установлено.";step=Step.RESULT}
    }
    val installer=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        // An Activity result is not proof of installation. Wait for PackageInstaller's final result.
    }
    LaunchedEffect(Unit){
        when(step){
            Step.CHECK->work=scope.launch{checkRelease()}
            Step.DOWNLOAD,Step.STAGE->{message="Обновление прервано. Проверьте обновления ещё раз.";step=Step.ERROR}
            else->Unit
        }
    }
    // One "Обновить" starts this foreground flow; no background launch, silent install or retry on denial.
    LaunchedEffect(step,resumed){
        if(step==Step.READY && resumed){
            val r=release?:return@LaunchedEffect
            if(!updater.installAllowed)step=Step.PERMISSION else {
                step=Step.STAGE;work=scope.launch{try{sid=updater.stage(r);step=Step.WAIT}catch(e:Exception){fail(e)}}
            }
        }
    }
    LaunchedEffect(sid,step,resumed){if(sid>=0 && resumed && step==Step.WAIT){delay(45_000);message="Android не открыл окно установки. Повторите попытку.";step=Step.ERROR}}
    LaunchedEffect(events,sid,resumed,step){
        val ev=events?:return@LaunchedEffect
        if(sid<0 || ev.id!=sid)return@LaunchedEffect
        if(ev.confirmation!=null && step==Step.WAIT && resumed) {
            try{step=Step.SYSTEM;installer.launch(ev.confirmation)}catch(e:Exception){fail(e)}
        }else if(ev.text!=null && step in setOf(Step.WAIT,Step.SYSTEM)){
            message=ev.text;step=Step.RESULT
        }
    }
    fun dismiss(){
        val active=work
        val waiting=if(step==Step.WAIT) sid else -1
        message="Отменено";step=Step.RESULT;active?.cancel()
        scope.launch {active?.cancelAndJoin();updater.discard(waiting);close()}
    }
    val detail=when(step){
        Step.CHECK->"Проверяю стабильную версию…"
        Step.CURRENT->"Установлена актуальная версия."
        Step.AVAILABLE->"Доступна Галерея ${release?.name}. Загрузка: ${(release?.size?:0)/1_048_576} МБ."
        Step.DOWNLOAD->"Скачиваю и проверяю обновление…"
        Step.READY->"APK проверен. Подготавливаю подтверждение Android…"
        Step.PERMISSION->"Android требует разрешить установку обновлений из Галереи. Разрешение меняешь ты в системных настройках."
        Step.STAGE->"Передаю проверенный APK системному установщику…"
        Step.WAIT->"Ожидаю подтверждения Android…"
        Step.SYSTEM->"Запрос передан Android. Установку можно отменить в системном окне."
        Step.RESULT,Step.ERROR->message
    }
    GalleryDialog(onDismissRequest={dismiss()},title={Text("Обновление Галереи")},text={
            androidx.compose.foundation.layout.Column {
                Text(detail)
                if (step in setOf(Step.CHECK, Step.DOWNLOAD, Step.READY, Step.STAGE, Step.WAIT)) {
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(12.dp))
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                        color = io.personal.gallery.ui.theme.GalleryColors.Accent)
                }
            }
        },
        dismissButton={TextButton(onClick={dismiss()}){Text(if(step in setOf(Step.CHECK,Step.DOWNLOAD,Step.STAGE))"Отмена" else "Закрыть")}},
        confirmButton={
            when(step){
                Step.AVAILABLE->TextButton(onClick={val r=release?:return@TextButton;step=Step.DOWNLOAD
                    work=scope.launch{try{updater.download(r);step=Step.READY}catch(e:Exception){fail(e)}}}){Text("Обновить")}
                Step.PERMISSION->TextButton(onClick={try{
                    permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+ctx.packageName)))
                }catch(e:Exception){fail(e)}}){Text("Открыть настройки")}
                Step.ERROR->TextButton(onClick={work=scope.launch{checkRelease()}}){Text("Повторить")}
                else->Unit
            }
        })
}
