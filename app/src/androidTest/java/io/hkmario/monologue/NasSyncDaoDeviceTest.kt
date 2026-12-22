package io.hkmario.monologue

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.hkmario.monologue.data.*
import io.hkmario.monologue.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** What a NAS sync may delete, on a throwaway database: never favourites, playlist songs or downloads. */
@RunWith(AndroidJUnit4::class)
class NasSyncDaoDeviceTest {
    @Test fun syncKeepsFavouritesPlaylistSongsAndDownloads() = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="qa-nas-sync-${UUID.randomUUID()}.db"
        val db=Room.databaseBuilder(context,MusicDatabase::class.java,name).build()
        try {
            val dao=db.dao()
            fun nas(id: String, folder: String = "nas:old", favorite: Boolean = false, offline: String? = null) = Track("nas:$id",id,"a","b",folder,"jellyfin://$id",1000,"jellyfin://$id/image",Source.Nas,favorite,offline)
            dao.putTracks(listOf(
                nas("plain").row(1), nas("fav",favorite=true).row(1), nas("listed").row(1), nas("saved",offline="/x.audio").row(1),
                nas("waiting",folder="nas:held").row(1), nas("fresh").row(2),
                Track("local","l","a","b","f","file:///l.mp3",1000,null,Source.Local).row(1)))
            dao.putPlaylist(PlaylistRow("p","list")); dao.putPlaylistEntries(listOf(PlaylistEntryRow("e","p","nas:listed",0)))
            dao.finishNasSync(2,listOf("nas:held"))
            assertEquals(setOf("nas:fav","nas:listed","nas:saved","nas:waiting","nas:fresh","local"),dao.tracks().map { it.id }.toSet())
            // A playlist entry no longer points at a song: the next sync may drop it.
            dao.clearPlaylistEntries("p"); dao.finishNasSync(3,emptyList())
            assertEquals(setOf("nas:fav","nas:saved","local"),dao.tracks().map { it.id }.toSet())
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
