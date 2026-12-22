package io.hkmario.monologue.data

import android.content.ContentUris
import android.content.Context
import android.Manifest
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.net.Uri
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.hkmario.monologue.domain.*

class MediaScanner(private val context: Context, private val dao: MusicDao, private val settings: SettingsRepository) {
    private val mutex=Mutex()
    private val readGuard=NativeReadGuard(PrefsAttemptLog(context.getSharedPreferences("scan-attempts",Context.MODE_PRIVATE)))
    suspend fun scan() = mutex.withLock { withContext(Dispatchers.IO) {
        val generation=System.currentTimeMillis()
        val prefs=settings.snapshot()
        val hidden=prefs.text("hiddenFolders").split('\n').filter { it.isNotBlank() }
        val minimum=(prefs.number("minDuration",0f)*1000).toLong()
        val projection=arrayOf(MediaStore.Audio.Media._ID,MediaStore.Audio.Media.TITLE,MediaStore.Audio.Media.ARTIST,MediaStore.Audio.Media.ALBUM,MediaStore.Audio.Media.ALBUM_ID,MediaStore.Audio.Media.DURATION,MediaStore.Audio.Media.DATA,MediaStore.Audio.Media.SIZE,MediaStore.Audio.Media.MIME_TYPE,MediaStore.Audio.Media.DATE_ADDED)
        val mediaPermission=if(Build.VERSION.SDK_INT>=33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        if(ContextCompat.checkSelfPermission(context,mediaPermission)==PackageManager.PERMISSION_GRANTED) context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,projection,null,null,null)?.use { c ->
            val rows=mutableListOf<TrackRow>()
            while(c.moveToNext()) {
                val mediaId=c.getLong(0); val duration=c.getLong(5); val folder=(c.getString(6) ?: "").substringBeforeLast('/',"")
                if(duration < minimum || hidden.any { folder.contains(it,ignoreCase=true) }) continue
                val id="local:$mediaId"; val old=dao.track(id)
                rows += TrackRow(id,c.getString(1) ?: "未命名",c.getString(2) ?: "未知歌手",c.getString(3) ?: "未知專輯",folder,ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,mediaId).toString(),duration,"content://media/external/audio/albumart/${c.getLong(4)}","Local",favorite=old?.favorite ?: false,bytes=c.getLong(7),mime=c.getString(8) ?: "audio/*",scanGeneration=generation,addedMs=c.getLong(9)*1000)
            }
            dao.putTracks(rows)
        } ?: error("無法讀取音樂索引")
        context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.forEach { permission -> scanTree(permission.uri,generation,minimum,hidden) }
        dao.finishScan(generation)
    } }
    private suspend fun scanTree(tree: Uri, generation: Long, minimum: Long, hidden: List<String>) {
        val visited=mutableSetOf<String>()
        suspend fun walk(document: String, path: String) {
            if(!visited.add(document)) return
            val audioByStem=mutableMapOf<String,String>()
            val localLyrics=mutableListOf<Pair<String,Uri>>()
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,document)
            context.contentResolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED),null,null,null)?.use { c ->
                while(c.moveToNext()) {
                    val id=c.getString(0); val name=c.getString(1); val mime=c.getString(2)
                    if(hidden.any { "$path/$name".contains(it,true) }) continue
                    if(mime==DocumentsContract.Document.MIME_TYPE_DIR) walk(id,"$path/$name")
                    else if(name.endsWith(".lrc",true)) localLyrics+=name.substringBeforeLast('.').lowercase() to DocumentsContract.buildDocumentUriUsingTree(tree,id)
                    else if(mime.startsWith("audio/")) {
                        val uri=DocumentsContract.buildDocumentUriUsingTree(tree,id)
                        val key="saf:$uri"; val old=dao.track(key)
                        val size=c.getLong(3); val modified=c.getLong(4); val stem=name.substringBeforeLast('.').lowercase()
                        // Unchanged file (same uri, size, mtime): reuse the cached row; no native read and no marker write.
                        if(old!=null && old.uri==uri.toString() && old.bytes==size && old.addedMs==modified) {
                            if(!meetsMinimumDuration(old.durationMs,minimum)) continue
                            audioByStem[stem]=key
                            dao.putTrack(old.copy(folder=path,scanGeneration=generation))
                            continue
                        }
                        // A file whose native tag read aborted the process earlier (same uri, size and mtime) is listed by file name, untagged.
                        val attempt="$uri|$size|$modified"
                        if(readGuard.has(attempt)) {
                            val knownDuration=old?.durationMs ?: 0
                            if(!meetsMinimumDuration(knownDuration,minimum)) continue
                            audioByStem[stem]=key
                            dao.putTrack(TrackRow(key,name.substringBeforeLast('.'),old?.artist ?: "未知歌手",old?.album ?: "未知專輯",path,uri.toString(),knownDuration,null,"Local",favorite=old?.favorite ?: false,bytes=size,mime=mime,scanGeneration=generation,addedMs=modified))
                            continue
                        }
                        val retriever=MediaMetadataRetriever()
                        try {
                            readGuard.run(attempt,clearOnReturn=true) {
                                retriever.setDataSource(context,uri)
                                val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                                if(duration >= minimum) {
                                    audioByStem[name.substringBeforeLast('.').lowercase()]=key
                                    dao.putTrack(TrackRow(key,retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: name,retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "未知歌手",retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "未知專輯",path,uri.toString(),duration,embeddedArtwork(uri.toString()),"Local",favorite=old?.favorite ?: false,bytes=c.getLong(3),mime=mime,scanGeneration=generation,addedMs=c.getLong(4)))
                                }
                            }
                        } catch(e: RuntimeException) { readGuard.clear(attempt) /* Unsupported or corrupt audio is excluded from this scan; a Java exception means the process survived. */ } finally { retriever.release() }
                    }
                }
            }
            for((stem,uri) in localLyrics) {
                val trackId=audioByStem[stem] ?: continue
                val old=dao.lyrics(trackId)
                if(old?.source?.startsWith("使用者授權")==true) continue
                runCatching {
                    val words=context.contentResolver.openInputStream(uri)?.bufferedReader()?.use {it.readText().take(1_000_000)}
                    if(words!=null) dao.lyrics(LyricsRow(trackId,words,old?.translation,"本機授權資料夾 LRC",old?.translationSource))
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree),"授權資料夾")
    }
}
