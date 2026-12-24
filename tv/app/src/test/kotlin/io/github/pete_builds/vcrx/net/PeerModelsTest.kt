package io.github.pete_builds.vcrx.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A friend's server's answers as this server relays them (openapi.yaml, /peers). */
class PeerModelsTest {
    @Test
    fun homeRowAndServerStates() {
        val home = ApiJson.decodeFromString(
            PeersHome.serializer(),
            """{"peers":[{"id":2,"name":"Robin's server","state":"offline","error":"not answering","count":0}],
              "items":[{"id":7,"kind":"movie","title":"The Paper Kite","year":null,"resolution":"4K","content_rating":null,
                "has_poster":true,"has_backdrop":false,"added_at":1,"peer_id":2,"peer_name":"Robin's server"}]}""",
        )
        assertEquals("offline", home.peers.single().state)
        assertEquals("Robin's server", home.items.single().peerName)
        assertNull(home.items.single().year)
    }

    @Test
    fun aFriendsVersionAndSessionReadThoughItsTracksNameNoKind() {
        val version = """{"id":5,"label":null,"resolution":"1080p","video_codec":"h264","hdr_type":null,"duration_ms":6000,"width":1920,"height":1080,
          "audio_tracks":[{"id":9,"index":1,"codec":"aac","language":"en","title":null,"channels":2,"is_default":true,"is_forced":false}]}"""
        val item = ApiJson.decodeFromString(
            Item.serializer(),
            """{"id":7,"kind":"movie","title":"The Paper Kite","genres":[],"versions":[$version],"next_episode":null,"peer":{"id":2,"name":"Robin's server"}}""",
        )
        assertEquals("aac", item.versions.single().audioTracks.single().codec)
        val session = ApiJson.decodeFromString(
            PlaybackSession.serializer(),
            """{"session_id":"0123456789abcdef0123456789abcdef","decision":"direct_play","reason":"","item_id":7,"version":$version,
              "stream":{"url":"/api/v1/peers/2/playback/sessions/0123456789abcdef0123456789abcdef/file","protocol":"progressive","mime_type":"video/mp4"},
              "subtitles":[],"webvtt_subtitles":[],"resume_position_ms":0,"heartbeat_interval_ms":10000,"peer":{"id":2,"name":"Robin's server"}}""",
        )
        assertEquals("progressive", session.stream.protocol)
        assertEquals(9L, session.version.audioTracks.single().id)
    }
}
