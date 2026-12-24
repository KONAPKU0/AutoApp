package com.konpaku.autoapp.ui

import android.content.Intent
import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.graphics.drawable.toBitmap
import com.konpaku.autoapp.*
import com.konpaku.autoapp.R
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AutoTheme(content:@Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme=if(dark) darkColorScheme(
        primary=Color(0xffa9e3c2), onPrimary=Color(0xff093c2e), primaryContainer=Color(0xff234939),
        onPrimaryContainer=Color(0xffd6f5de), surface=Color(0xff1a2521), background=Color(0xff101815),
        onSurface=Color(0xffe8f2ea), onBackground=Color(0xffeef5f1),
        onSurfaceVariant=Color(0xffb2c2ba), outlineVariant=Color(0xff35443d), secondaryContainer=Color(0xff314c40)
    ) else lightColorScheme(
        primary=Color(0xff17694e), onPrimary=Color.White, primaryContainer=Color(0xffe1f2e7),
        onPrimaryContainer=Color(0xff15503d), background=Color(0xfff5f7f5), surface=Color.White,
        onSurface=Color(0xff192b24), onBackground=Color(0xff192b24),
        onSurfaceVariant=Color(0xff62726c), outlineVariant=Color(0xffdce5df), secondaryContainer=Color(0xffd9f2e0)
    ),content=content)
}

private val classicPages = listOf("游戏" to Icons.Default.Home,"流程" to Icons.Default.PlayArrow,
    "托管" to Icons.Default.DateRange,
    "脚本" to Icons.AutoMirrored.Filled.List,"设置" to Icons.Default.Settings)
private val simplePages = listOf("今日" to Icons.Default.Home,"游戏" to Icons.Default.PlayArrow,
    "托管" to Icons.Default.DateRange,"设置" to Icons.Default.Settings)

/** Only a visible preview owns the phone orientation. A background game must not rotate the UI. */
internal fun windowOrientation(preview: Game?, manualLandscape: Boolean?, portrait: Boolean): Int {
    if (preview != null) {
        val landscape = manualLandscape ?: (preview.width > preview.height)
        return if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    return if (portrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_USER
}

@Composable
fun AppUi(host:AutoApp,askNotifications:()->Unit) {
    val bar = remember { SnackbarHostState() }
    val game = host.game
    var run by remember { mutableStateOf<Script?>(null) }
    var config by remember { mutableStateOf<Game?>(null) }
    val screen = host.screen
    val pages = if (host.simpleHome) simplePages else classicPages
    var requestedCheck by remember { mutableStateOf<TaskRecord?>(null) }
    var reportOrigin by remember { mutableStateOf("托管") }
    LaunchedEffect(screen) {
        if (screen == "托管") requestedCheck = null
        if (screen != "执行报告") reportOrigin = screen
    }
    val preview = game?.takeIf { screen == "预览" }
    val activity = LocalContext.current as Activity
    val prefs = host.displayPrefs
    val compact = LocalConfiguration.current.smallestScreenWidthDp < 600
    var portrait by remember { mutableStateOf(prefs.getBoolean("portrait",compact)) }
    // Manual rotation lasts for this preview only, including a temporary stay in the idle screen.
    var overrideLandscape by remember(preview) { mutableStateOf<Boolean?>(null) }
    val orientation = windowOrientation(preview, overrideLandscape, portrait)
    LaunchedEffect(activity,orientation) {
        if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
    }
    val colors = MaterialTheme.colorScheme
    val back: () -> Unit = {
        when (screen) {
            "预览" -> host.foldPreview()
            "编排流程" -> host.leaveFlow()
            "执行报告" -> host.screen=if (reportOrigin == "今日" && host.simpleHome) "今日" else "托管"
            "添加游戏" -> host.screen="游戏"
            else -> {
                host.screen = host.homeScreen
                if (screen=="编辑") host.editing = null
            }
        }
    }
    val idle = host.showingIdle
    val warning = host.service?.power?.message.orEmpty()
    val statusLine = if (warning.isEmpty()) host.status else "$warning · ${host.status}"
    BackHandler(screen!=host.homeScreen && !idle) { back() }
    if (preview != null || idle) FullscreenWindow()
    if (idle) {
        // Unmount the game SurfaceView, dialogs and navigation so taps never reach the game.
        IdleScreen(game?.name ?: host.inProgress?.game?.name.orEmpty(), statusLine,
            prefs.getBoolean(IDLE_BLACK, false), host.idle::dismiss)
        return
    }
    LaunchedEffect(host.notice) {
        val info = host.notice
        if(info.isNotBlank()) { bar.showSnackbar(info); host.notice="" }
    }
    LaunchedEffect(host.link.access) {
        if(host.link.access == DeviceLink.Access.READY && Build.VERSION.SDK_INT>=33 &&
            host.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            val p = host.getSharedPreferences("onboarding",0)
            if(!p.contains("notifications")) {
                p.edit().putBoolean("notifications",true).apply()
                askNotifications()
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        if(preview != null) {
            Preview(host,preview) { overrideLandscape = it }
            SnackbarHost(bar,Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        } else Scaffold(
            snackbarHost={SnackbarHost(bar)},
            topBar={
                Column(Modifier.statusBarsPadding().padding(horizontal=20.dp)) {
                    Row(Modifier.fillMaxWidth().height(70.dp),verticalAlignment=Alignment.CenterVertically) {
                        if(pages.none { it.first == screen }) {
                            IconButton(onClick=back){Icon(Icons.AutoMirrored.Filled.ArrowBack,"返回")}
                        } else {
                            Image(painterResource(R.drawable.autoapp),null, Modifier.size(32.dp))
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(if(screen==host.homeScreen) "AutoApp" else if(screen=="编辑") "编辑脚本" else screen,
                            Modifier.weight(1f), fontWeight=FontWeight.Bold,fontSize=23.sp)
                        if (host.canIdle && screen in setOf("今日","游戏","托管","流程","脚本")) {
                            FilledTonalButton(onClick = host::enterIdle) { Text("息屏挂机") }
                        } else if(screen=="游戏" || screen=="今日") AccessPill(host)
                    }
                    if(game!=null) {
                        Row(Modifier.fillMaxWidth().padding(bottom=10.dp).clip(RoundedCornerShape(17.dp))
                            .background(colors.primaryContainer).clickable { host.screen="预览" }.padding(start=16.dp,end=6.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical=10.dp)) {
                                Text(game.name,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                Text(statusLine,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            if(host.active) TextButton(onClick=host::togglePause) { Text(if(host.paused)"继续" else "暂停") }
                            TextButton(onClick=host::closeGame) { Text(if(host.active)"停止" else "关闭") }
                        }
                    }
                }
            },
            bottomBar={
                if(pages.any { it.first==screen }) NavigationBar(containerColor=colors.surface,tonalElevation=0.dp) {
                    pages.forEach { (name,image) ->
                        NavigationBarItem(selected=screen==name,onClick={host.screen=name;host.editing=null},
                            icon={Icon(image,null)},label={Text(name)})
                    }
                }
            }) { insets ->
            Box(Modifier.fillMaxSize().padding(insets)) {
                when(screen) {
                    "今日" -> TodayScreen(host) { task -> requestedCheck = task; host.screen = "托管" }
                    "托管" -> BatchScreen(host,initialCheck = requestedCheck,onReport = { host.screen="执行报告" })
                    "执行报告" -> RunReports(host)
                    "流程" -> Flows(host)
                    "编排流程" -> host.draftFlow?.let { FlowEditor(host,it) }
                    "添加游戏" -> GamePicker(host)
                    "设置" -> Settings(host,askNotifications,portrait) {
                        portrait = it
                        prefs.edit().putBoolean("portrait",it).apply()
                    }
                    "编辑" -> host.editing?.let { Editor(host,it) }
                    "脚本" -> ScriptLibrary(host) { run = it }
                    else -> GameLibrary(host) { config = it }
                }
            }
        }
    }
    if(host.busy.isNotEmpty()) Dialog(onDismissRequest={}) {
        Surface(shape=RoundedCornerShape(23.dp)) {
            Row(Modifier.padding(24.dp),verticalAlignment=Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
                Spacer(Modifier.width(16.dp)); Text(host.busy)
            }
        }
    }
    run?.let { s -> RunDialog(s,{run=null}) { count, values ->
        run=null
        host.playWithArguments(s,count,null,values)
    } }
    host.argumentRun?.let { request ->
        RunDialog(request.script,{host.argumentRun=null},request.rounds,request.trial) { count, values ->
            host.argumentRun=null
            host.playWithArguments(request.script,count,request.trial,values)
        }
    }
    config?.let { g -> Configuration(g,{config=null}) { host.saveGame(it); config=null } }
    if (host.askDiscard) {
        AlertDialog(onDismissRequest={ host.askDiscard=false },title={ Text("放弃本次编排？") },
            text={ Text("还没保存的顺序和星期设置将丢失。已经录制的脚本会保留。") },
            confirmButton={ TextButton(onClick=host::discardFlow) { Text("放弃更改") } },
            dismissButton={ TextButton(onClick={host.askDiscard=false}) { Text("继续编辑") } })
    }
    host.renameRecorded?.let { id ->
        host.scripts.find { it.id == id }?.let { script ->
            var name by remember(id) { mutableStateOf(script.name) }
            fun finish(recording: Script) {
                host.renameRecorded = null
                if (host.assistant.options.review) {
                    host.reviewAfterRecording = recording.id
                    host.openEditor(recording)
                } else host.editing = null
            }
            AlertDialog(onDismissRequest={ finish(script) },title={ Text("给新脚本起个名字") },
                text={
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("脚本已独立保存。可在流程中调整顺序和日期，完成后记得保存流程。")
                        val pending = remember(script) { script.deferredReviews().size }
                        if (pending > 0) Text("有 $pending 条稍后处理的提示，已保存到集中检查。")
                        OutlinedTextField(name,{name=it.take(60)}, label={Text("脚本名称")},singleLine=true)
                        RecordingAdvice(host,script,!host.active && host.busy.isBlank())
                    }
                },
                confirmButton={ TextButton(enabled=name.isNotBlank(),onClick={
                    val renamed = script.copy(name = name.trim())
                    host.save(renamed)
                    finish(renamed)
                }) { Text("确定") } },
                dismissButton={ TextButton(onClick={ finish(script) }) { Text("保留原名") } })
        }
    }
}

@Composable internal fun AccessPill(host:AutoApp) {
    val state = host.link.access
    val ready = state==DeviceLink.Access.READY
    val base = if(ready) MaterialTheme.colorScheme.primary else Color(0xffa4580d)
    Row(Modifier.clip(CircleShape).background(base.copy(alpha=.10f)).clickable {
        when(state) {
            DeviceLink.Access.NO_SERVICE -> {
                val launch = host.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if(launch!=null) host.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else host.notice="请先安装并启动 Shizuku"
            }
            DeviceLink.Access.READY -> host.notice="Shizuku 已授权，可在虚拟屏中运行游戏"
            DeviceLink.Access.DENIED -> host.link.request()
        }
    }.padding(horizontal=12.dp,vertical=8.dp), verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(base))
        Spacer(Modifier.width(6.dp));Text(state.label,fontSize=12.sp,color=base,fontWeight=FontWeight.SemiBold)
    }
}

@Composable internal fun Hint(title:String,body:String) {
    Column(Modifier.fillMaxWidth().padding(6.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Text(title,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
        Text(body,fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,lineHeight=23.sp)
    }
}

@Composable internal fun GameIcon(host:AutoApp,pkg:String) {
    val icon by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null,pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching { host.packageManager.getApplicationIcon(pkg).toBitmap(156,156).asImageBitmap() }.getOrNull()
        }
    }
    Box(Modifier.size(54.dp).clip(RoundedCornerShape(15.dp))) {
        if (icon == null) Icon(Icons.Default.PlayArrow,null,Modifier.align(Alignment.Center))
        else Image(requireNotNull(icon),null,Modifier.fillMaxSize())
    }
}

@Composable internal fun GameCard(host:AutoApp,g:Game,config:()->Unit,record:()->Unit,run:(Script)->Unit) {
    val scripts = host.scripts.filter { it.game.pkg==g.pkg }
    val plans = host.flows.filter { it.game.pkg==g.pkg }
    var showScripts by remember(g.pkg) { mutableStateOf(false) }
    var recovery by remember(g.pkg) { mutableStateOf(false) }
    if (recovery) GameRecovery(host,g) { recovery=false }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),
        border=BorderStroke(1.dp,colors.outlineVariant)) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                GameIcon(host,g.pkg)
                Column(Modifier.padding(start=14.dp).weight(1f)) {
                    Text(g.name,fontSize=19.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text((if(g.width>g.height) "横屏" else "竖屏") +
                        " · " + g.width + " × " + g.height, fontSize=13.sp,color=colors.onSurfaceVariant)
                }
                IconButton(onClick=config) {Icon(Icons.Default.MoreVert,"游戏设置",tint=colors.onSurfaceVariant)}
            }
            Column {
                HorizontalDivider(color=colors.outlineVariant)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("流程", Modifier.weight(1f), fontWeight=FontWeight.SemiBold, color=colors.primary)
                    TextButton(onClick={ recovery=true }, enabled=!host.active) { Text("主页与弹窗") }
                    TextButton(onClick={host.newFlow(g)}, enabled=!host.active) {
                        Icon(Icons.Default.Add,null,Modifier.size(17.dp))
                        Text("新建流程")
                    }
                }
                plans.forEach { FlowRow(host,it) }
                if(plans.isNotEmpty() && scripts.isNotEmpty()) {
                    HorizontalDivider(color=colors.outlineVariant)
                    TextButton(onClick={showScripts = !showScripts}) {
                        Text((if(showScripts) "收起" else "查看") + "单个脚本（${scripts.size}）")
                        Icon(if(showScripts) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,null)
                    }
                }
                if(plans.isEmpty() || showScripts) scripts.forEach { ScriptRow(it,host,run) }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                OutlinedButton(modifier=Modifier.weight(1f).heightIn(min=46.dp),onClick={host.editing=null;host.open(g)},
                    contentPadding=PaddingValues(horizontal=8.dp,vertical=10.dp),
                    border=BorderStroke(1.dp,colors.outlineVariant)) { Text("启动游戏") }
                Button(modifier=Modifier.weight(1.25f).heightIn(min=46.dp),onClick=record,
                    enabled=!host.active && host.busy.isBlank(),
                    contentPadding=PaddingValues(horizontal=8.dp,vertical=10.dp)) {
                    Box(Modifier.size(11.dp).clip(CircleShape).background(colors.onPrimary))
                    Spacer(Modifier.width(8.dp));Text("录制脚本")
                }
            }
        }
    }
}

@Composable internal fun ScriptRow(s:Script,host:AutoApp,run:(Script)->Unit) {
    Row(Modifier.fillMaxWidth().clickable {host.openEditor(s)}.padding(top=12.dp,bottom=6.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.name,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
            val pending = remember(s) { s.deferredReviews().size }
            if (pending > 0) Text("集中检查 · $pending 条待办", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.tertiary)
            Text(("${s.steps.size} 步 · " + host.last[s.id].orEmpty().ifEmpty { "尚未执行" }),
                fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2)
        }
        IconButton(onClick={host.openEditor(s)}) { Icon(Icons.Default.Edit,"编辑",Modifier.size(18.dp)) }
        FilledTonalButton(onClick={run(s)},contentPadding=PaddingValues(horizontal=14.dp),enabled=!host.active) {
            Icon(Icons.Default.PlayArrow,null,Modifier.size(18.dp));Text("运行")
        }
    }
}

@Composable internal fun RunDialog(s:Script,close:()->Unit,rounds:Int=1,trial:Int?=null,
                                   start:(Int,Map<String,String>)->Unit) {
    var count by remember(s) { mutableIntStateOf(rounds.coerceIn(1,99)) }
    var values by remember(s) { mutableStateOf(emptyMap<String,String>()) }
    val error = s.parameterProblem(values)
    AlertDialog(onDismissRequest=close,title={Text(s.name)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("在虚拟屏后台按脚本执行，找不到目标时按步骤的超时设置处理。")
            Spacer(Modifier.height(12.dp))
            if (trial != null) Text("仅试跑第 ${trial+1} 步") else Row(verticalAlignment=Alignment.CenterVertically) {
                Text("执行次数",Modifier.weight(1f))
                TextButton(enabled=count>1,onClick={count--}) { Text("−",fontSize=22.sp) }
                Text(count.toString())
                TextButton(enabled=count<99,onClick={count++}) { Text("+",fontSize=22.sp) }
            }
            ArgumentFields(s,values) { values=it }
            if (error!=null) Text(error,color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={Button(enabled=error==null,onClick={start(count,values)}) {Text("开始运行")}},
        dismissButton={TextButton(onClick=close){Text("取消")}})
}

@Suppress("DEPRECATION")
@Composable private fun GamePicker(host:AutoApp) {
    var query by remember {mutableStateOf("")}
    val options by produceState<List<Game>?>(null) {
        value=withContext(Dispatchers.IO) {
            host.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                .filter { it.activityInfo.packageName!=host.packageName && it.activityInfo.packageName!="moe.shizuku.privileged.api" }
                .map { Game(it.activityInfo.packageName,it.loadLabel(host.packageManager).toString()) }
                .distinctBy{it.pkg}.sortedBy{it.name}
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp)) {
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),placeholder={Text("搜索名称或包名")},singleLine=true,
            leadingIcon={Icon(Icons.Default.Search,null)},shape=RoundedCornerShape(18.dp))
        if(options==null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn {
            items(options.orEmpty().filter { it.pkg.contains(query,true) || it.name.contains(query,true) },key={it.pkg}) { g ->
                val added = host.games.any { it.pkg==g.pkg }
                Row(Modifier.fillMaxWidth().clickable(enabled=!added) {host.saveGame(g);host.screen="游戏"}.padding(vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    GameIcon(host,g.pkg)
                    Column(Modifier.weight(1f).padding(horizontal=14.dp)) {
                        Text(g.name,fontWeight=FontWeight.SemiBold); Text(g.pkg,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if(added) Text("已添加",fontSize=12.sp) else Icon(Icons.Default.Add,"添加")
                }
            }
        }
    }
}

@Composable private fun Configuration(game:Game,close:()->Unit,save:(Game)->Unit) {
    var g by remember {mutableStateOf(game)}
    AlertDialog(onDismissRequest=close,title={Text("游戏画面")},text={
        Column {
            Text("已有脚本会沿用录制时的分辨率。")
            listOf(1280 to 720,720 to 1280,1920 to 1080,1080 to 1920).forEach { (w,h) ->
                val change = {g=game.copy(width=w,height=h,dpi=if(maxOf(w,h)>1280)240 else 160)}
                Row(Modifier.fillMaxWidth().clickable(onClick=change),verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(g.width==w,change);Text((if(w>h)"横屏" else "竖屏")+"  $w × $h")
                }
            }
        }
    },confirmButton={TextButton(onClick={save(g)}) {Text("保存")}},
        dismissButton={TextButton(onClick=close){Text("取消")}})
}
