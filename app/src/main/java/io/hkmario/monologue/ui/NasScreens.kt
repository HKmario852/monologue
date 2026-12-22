@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package io.hkmario.monologue.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.hkmario.monologue.domain.*
import kotlinx.collections.immutable.toPersistentList

private const val NAS_HOME_HINT = "http://192.168.0.7:8096"

/** The 雲端 page when 雲端歌庫 is NAS (and the NAS row in 資料夾): connect form, library list, song list. */
@Composable fun NasScreen(state: NasLibraryUiState,settings: AppSettingsUiState,downloads: DownloadManagerUiState,onEvent: (UiEvent)->Unit,onDownloads: ()->Unit,onMore: (Track)->Unit,openSettings: ()->Unit={},openLibrary: ()->Unit={}) {
    // Looks for new songs whenever the page opens; the rows already known stay on screen meanwhile.
    LaunchedEffect(Unit) { onEvent(UiEvent.NasRefresh(force=false)) }
    Box(Modifier.fillMaxSize()) {
        if(state.connection==Connection.Unconfigured) NasIntro(state,settings,onEvent,openLibrary)
        else NasLibrary(state,settings,downloads,onEvent,onDownloads,onMore,openSettings)
        state.quickCode?.let { NasQuickCode(it) { onEvent(UiEvent.NasCancel) } }
    }
}

@Composable private fun NasIntro(state: NasLibraryUiState,settings: AppSettingsUiState,onEvent: (UiEvent)->Unit,openLibrary: ()->Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp)) {
        Spacer(Modifier.height(24.dp)); Eyebrow("NAS")
        Text("把你的唱片櫃\n接上 NAS。",Modifier.padding(top=8.dp),style=MaterialTheme.typography.displaySmall.copy(fontWeight=FontWeight.Bold,lineHeight=44.sp),color=Ink)
        Text("登入你的 Jellyfin 後，Monologue 會讀取 NAS 上的音樂庫，可即時串流（用數據時自動轉 320k），也可下載原檔離線收聽。",Modifier.padding(top=16.dp),style=MaterialTheme.typography.bodyLarge.copy(fontFamily=FontFamily.Serif),color=Muted)
        HorizontalDivider(Modifier.padding(top=24.dp),color=Ink)
        NasConnectForm(state,settings,onEvent)
        TextButton(onClick=openLibrary,modifier=Modifier.align(Alignment.CenterHorizontally).padding(vertical=8.dp)) { Text("稍後再說，先聽本機音樂",style=MaterialTheme.typography.bodyMedium.copy(textDecoration=TextDecoration.Underline),color=Muted) }
    }
}

/** Addresses, account and password, or Quick Connect. The password lives only in this field, which is cleared when it is sent. */
@Composable private fun NasConnectForm(state: NasLibraryUiState,settings: AppSettingsUiState,onEvent: (UiEvent)->Unit) {
    val savedHome=settings.text("nasHome"); val savedAway=settings.text("nasAway")
    var home by rememberSaveable(savedHome) { mutableStateOf(savedHome.ifBlank { NAS_HOME_HINT }) }
    var away by rememberSaveable(savedAway) { mutableStateOf(savedAway) }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val busy=state.phase==Phase.Loading
    fun saveAddresses() = onEvent(UiEvent.NasSaveAddresses(home,away))
    Column(Modifier.fillMaxWidth().padding(top=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(home,{home=it},Modifier.fillMaxWidth(),label={Text("家中地址")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
        OutlinedTextField(away,{away=it},Modifier.fillMaxWidth(),label={Text("外出地址（選填，例如 Tailscale）")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
        OutlinedButton(onClick=::saveAddresses,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoundedCornerShape(2.dp),enabled=!busy) { Text("儲存地址",color=Ink) }
        Text("只可以用 http 連接私人網絡或 Tailscale 的地址；其他地址請用 https。",style=SerifItalic.copy(fontSize=12.sp),color=Muted)
        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
        OutlinedTextField(user,{user=it},Modifier.fillMaxWidth(),label={Text("Jellyfin 帳戶")},singleLine=true)
        OutlinedTextField(password,{password=it},Modifier.fillMaxWidth(),label={Text("密碼")},singleLine=true,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false))
        InkButton("登入",Icons.Outlined.Dns,Modifier.fillMaxWidth(),enabled=!busy && user.isNotBlank() && password.isNotEmpty()) {
            saveAddresses(); onEvent(UiEvent.NasSignIn(user,password)); password=""
        }
        OutlinedButton(onClick={ saveAddresses(); onEvent(UiEvent.NasQuickConnect) },modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(2.dp),enabled=!busy) { Text("用 Quick Connect 登入",color=Ink) }
        if(busy && state.quickCode==null) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
        state.error?.let { Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error) }
    }
    Spacer(Modifier.height(16.dp))
}

/** The code to approve in Jellyfin while Quick Connect waits; closes itself when approved or after five minutes. */
@Composable private fun NasQuickCode(code: String,cancel: ()->Unit) {
    androidx.activity.compose.BackHandler(onBack=cancel)
    Box(Modifier.fillMaxSize().background(Ink.copy(alpha=.45f)).clickable(interactionSource=remember { androidx.compose.foundation.interaction.MutableInteractionSource() },indication=null) {},contentAlignment=Alignment.Center) {
        Surface(Modifier.padding(24.dp).widthIn(max=420.dp).fillMaxWidth(),shape=RoundedCornerShape(2.dp),color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Text("Quick Connect",style=MaterialTheme.typography.titleLarge.copy(fontWeight=FontWeight.Bold),color=Ink)
                Text(code,Modifier.padding(top=20.dp),style=MaterialTheme.typography.displayMedium.copy(fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold,letterSpacing=6.sp),color=Accent)
                Text("喺 Jellyfin 批准呢個代碼",Modifier.padding(top=16.dp),style=MaterialTheme.typography.titleSmall.copy(fontFamily=FontFamily.Serif),color=Ink,textAlign=TextAlign.Center)
                Text("在 Jellyfin 網頁或 App 的「設定 › Quick Connect」輸入代碼。批准後會自動登入，最多等待 5 分鐘。",Modifier.padding(top=8.dp),style=MaterialTheme.typography.bodySmall,color=Muted,textAlign=TextAlign.Center)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=16.dp),color=Accent)
                TextButton(onClick=cancel,modifier=Modifier.padding(top=8.dp)) { Text("取消",color=Accent,style=MaterialTheme.typography.bodyMedium.copy(textDecoration=TextDecoration.Underline)) }
            }
        }
    }
}

private val nasSorts=linkedMapOf("name" to "名稱 A–Z","artist" to "歌手","added" to "加入時間，由新至舊")

/** Signed in (or needing to sign in again): library list, or the songs of one library with search, sort and download. */
@Composable private fun NasLibrary(state: NasLibraryUiState,settings: AppSettingsUiState,downloads: DownloadManagerUiState,onEvent: (UiEvent)->Unit,onDownloads: ()->Unit,onMore: (Track)->Unit,openSettings: ()->Unit) {
    val signedOut=state.connection==Connection.AuthorizationRequired
    var reconnect by rememberSaveable { mutableStateOf(false) }
    // The unavailable songs say why: signed out, or the NAS can't be reached.
    val unavailable=signedOut || !state.reachable
    val reason=if(signedOut) "需重新登入" else "連唔到 NAS"
    val open=state.open?.takeIf { id -> state.libraries.any { it.id==id } || state.libraries.isEmpty() }
    // One library shows all its songs; the flat list shows what 單曲 shows (no hidden duplicates).
    val inScope=remember(state.tracks,state.visible,open) { if(open==null) state.tracks.filter { it.id in state.visible || it.offlinePath!=null }.toPersistentList() else state.tracks.filter { it.folder=="nas:$open" }.toPersistentList() }
    val showLibraries=open==null && state.libraries.isNotEmpty()
    var sort by rememberSaveable { mutableStateOf("name") }
    var menu by remember { mutableStateOf(false) }; var sortMenu by remember { mutableStateOf(false) }
    val q=normalize(state.query)
    val listed=remember(inScope,q,sort) {
        val found=if(q.isEmpty()) inScope else inScope.filter { normalize(it.title).contains(q) || normalize(it.artist).contains(q) || normalize(it.album).contains(q) }
        when(sort) { "artist"->found.sortedBy { normalize(it.artist)+normalize(it.title) }; "added"->sortLibrary(found,"added"); else->found.sortedBy { normalize(it.title) } }
    }
    val unsaved=inScope.count { it.offlinePath==null }
    val jobs=remember(downloads.items) { downloads.items.associateBy { it.trackId } }
    val title=if(open==null) "NAS" else state.libraries.find { it.id==open }?.name ?: "NAS"
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=24.dp,end=24.dp,bottom=24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top=8.dp).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                    Text("NAS",Modifier.clickable(enabled=open!=null) { onEvent(UiEvent.NasOpen(null)) },style=MaterialTheme.typography.labelMedium.copy(letterSpacing=1.5.sp),color=if(open!=null) Accent else Muted)
                    if(open!=null) Text("  —  ${title.uppercase()}",style=MaterialTheme.typography.labelMedium.copy(letterSpacing=1.5.sp),color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(state.phase==Phase.Loading) CircularProgressIndicator(Modifier.padding(start=8.dp).size(18.dp),strokeWidth=2.dp,color=Accent)
                Box {
                    ActionIcon(Icons.Outlined.MoreVert,"NAS 選項") { menu=true }
                    DropdownMenu(menu,{menu=false}) {
                        state.account?.let { DropdownMenuItem(text={Text(it,style=MaterialTheme.typography.bodySmall,color=Muted)},onClick={},enabled=false) }
                        DropdownMenuItem(text={Text("重新整理")},onClick={menu=false;onEvent(UiEvent.NasRefresh())})
                        DropdownMenuItem(text={Text("下載中心")},onClick={menu=false;onDownloads()})
                        DropdownMenuItem(text={Text("NAS 設定")},onClick={menu=false;openSettings()})
                    }
                }
            }
        }
        if(signedOut) item {
            Column(Modifier.fillMaxWidth().padding(top=16.dp)) {
                HorizontalDivider(color=Accent,thickness=2.dp)
                Row(Modifier.padding(top=14.dp),verticalAlignment=Alignment.CenterVertically) { Icon(Icons.Outlined.ErrorOutline,null,Modifier.size(18.dp),tint=Accent); Text("需要重新登入 NAS",Modifier.padding(start=8.dp),style=MaterialTheme.typography.titleSmall.copy(fontWeight=FontWeight.Bold),color=Accent) }
                Text("Jellyfin 的登入已失效。已下載的 ${state.tracks.count { it.offlinePath!=null }} 首仍可離線播放；串流與新下載需重新登入。",Modifier.padding(vertical=8.dp),style=MaterialTheme.typography.bodySmall,color=Muted)
                OutlinedButton(onClick={reconnect=!reconnect},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoundedCornerShape(2.dp),border=BorderStroke(1.dp,Accent)) { Text(if(reconnect) "收起" else "重新登入",color=Accent) }
                if(reconnect) NasConnectForm(state,settings,onEvent)
            }
        } else if(!state.reachable) item {
            Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) { Text("連唔到 NAS · 已下載的歌曲仍可播放",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error); TextButton(onClick={onEvent(UiEvent.NasRefresh())}) { Text("重試",color=Accent) } }
        } else state.error?.let { message -> item {
            Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) { Text(message,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error); TextButton(onClick={onEvent(UiEvent.NasRefresh())}) { Text("重試",color=Accent) } }
        } }
        if(showLibraries) {
            item {
                Text(title,Modifier.padding(top=8.dp),style=MaterialTheme.typography.displaySmall.copy(fontWeight=FontWeight.Bold),color=Ink)
                Text("主歌庫只有一個；後備歌庫只補主歌庫沒有的歌（例如 MP3 版本），也可以不用。${if(state.roles.fallback==null) "目前：不用後備。" else ""}",Modifier.padding(top=4.dp,bottom=8.dp),style=SerifItalic.copy(fontSize=13.sp),color=Muted)
                HorizontalDivider(color=Ink)
            }
            items(state.libraries,key={ "lib:${it.id}" }) { lib ->
                val isMain=state.roles.main==lib.id; val isFallback=state.roles.fallback==lib.id
                Column(Modifier.fillMaxWidth().clickable { onEvent(UiEvent.NasOpen(lib.id)) }.padding(vertical=10.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Icon(Icons.Outlined.LibraryMusic,null,Modifier.size(22.dp),tint=Muted)
                        Column(Modifier.weight(1f).padding(start=16.dp)) {
                            Text(lib.name,style=SerifTitle,color=Ink,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text("${state.tracks.count { it.folder=="nas:${lib.id}" }} 首",style=SerifItalic.copy(fontSize=12.sp),color=Muted)
                        }
                        Icon(Icons.Outlined.ChevronRight,null,tint=Muted)
                    }
                    Row(Modifier.padding(start=38.dp,top=4.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        FilterChip(isMain,{ if(!isMain) onEvent(UiEvent.NasRoles(lib.id,state.roles.fallback?.takeIf { it!=lib.id })) },{Text("主歌庫")},enabled=!unavailable)
                        FilterChip(isFallback,{ state.roles.main?.let { main -> onEvent(UiEvent.NasRoles(main,if(isFallback) null else lib.id)) } },{Text("後備")},enabled=!unavailable && !isMain && state.roles.main!=null)
                    }
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            }
        } else {
            item {
                // The download button sits beside the library name; a long name pushes it onto the next line instead of overlapping.
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(title,Modifier.align(Alignment.CenterVertically).padding(end=12.dp),style=MaterialTheme.typography.displaySmall.copy(fontWeight=FontWeight.Bold),color=Ink,maxLines=2,overflow=TextOverflow.Ellipsis)
                    InkButton(if(unsaved>0) "下載未儲存的 $unsaved 首" else "已全部下載",if(unsaved>0) Icons.Outlined.Download else Icons.Outlined.DownloadDone,Modifier.align(Alignment.CenterVertically),enabled=!unavailable && unsaved>0,compact=true) { onEvent(UiEvent.NasDownloadOpen) }
                }
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text("${inScope.size} 首 · ${sizeLabel(inScope.sumOf { it.bytes })}",Modifier.weight(1f),style=SerifItalic.copy(fontSize=15.sp),color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                    // While unavailable only downloaded songs can play, so shuffle just those.
                    val shufflable=if(unavailable) inScope.filter { it.offlinePath!=null } else inScope
                    Row(Modifier.clickable(enabled=shufflable.isNotEmpty()) { onEvent(UiEvent.PlayList(shufflable.shuffled().toPersistentList())) }.heightIn(min=48.dp).padding(start=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text("隨機播放全部",style=MaterialTheme.typography.bodyMedium,color=if(shufflable.isNotEmpty()) Ink else Muted)
                        Icon(Icons.Outlined.Shuffle,null,Modifier.padding(start=6.dp).size(18.dp),tint=Accent)
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top=4.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min=44.dp).border(1.dp,MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(2.dp)).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Search,null,Modifier.size(18.dp),tint=Muted)
                        Box(Modifier.weight(1f).padding(start=8.dp)) {
                            if(state.query.isEmpty()) Text("搜尋 NAS・歌名、歌手或專輯",style=MaterialTheme.typography.bodyMedium,color=Muted,maxLines=1)
                            BasicTextField(state.query,{onEvent(UiEvent.NasQuery(it))},Modifier.fillMaxWidth(),singleLine=true,textStyle=MaterialTheme.typography.bodyMedium.copy(color=Ink),cursorBrush=SolidColor(Accent))
                        }
                        if(state.query.isNotEmpty()) ActionIcon(Icons.Outlined.Close,"清除搜尋") { onEvent(UiEvent.NasQuery("")) }
                    }
                    Box {
                        ActionIcon(Icons.Outlined.SwapVert,"排序：${nasSorts[sort]}") { sortMenu=true }
                        DropdownMenu(sortMenu,{sortMenu=false}) { nasSorts.forEach { (id,label) -> DropdownMenuItem(text={Text(label,color=if(sort==id) Accent else Ink)},onClick={sortMenu=false;sort=id}) } }
                    }
                }
                HorizontalDivider(Modifier.padding(top=4.dp),color=Ink)
            }
            itemsIndexed(listed,key={_,t->t.id}) { i,t -> DriveTrackRow(i+1,t,false,jobs[t.id],unavailable,onEvent,onMore,reason) }
            if(listed.isEmpty() && state.phase!=Phase.Loading) item {
                EmptyPanel(if(q.isNotEmpty()) "找不到「${state.query}」" else "這裡沒有歌曲",if(q.isNotEmpty()) "只搜尋目前顯示的歌庫" else if(unavailable) "連上 NAS 後會顯示歌曲。" else "按右上角選單「重新整理」，或確認 Jellyfin 已有音樂庫。")
            }
        }
    }
}
