package api

import (
	"fmt"
	"os"
	osexec "os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

type burnSession struct {
	SessionID        string `json:"session_id"`
	Decision         string
	Reason           string
	Version          struct{ ID int64 }
	SubtitleBurn     bool  `json:"subtitle_burn"`
	BurnedSubtitleID int64 `json:"burned_subtitle_id"`
	Stream           struct {
		URL, Protocol string
		SeekURL       string `json:"seek_url"`
	}
}

// Picking a picture subtitle converts the video, under the same rules as any
// conversion; anything else is decided as it was.
func TestPictureSubtitleDecision(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	f.srv.Playback.CanRemux, f.srv.Playback.CanTranscode = true, true
	f.srv.Remux = remux.New("ffmpeg", "ffprobe", 2, nil)
	track := func(version int64, index int, codec string, image int) int64 {
		res, err := f.db.Exec(`INSERT INTO media_streams (version_id, stream_index, kind, codec, is_image_based) VALUES (?, ?, 'subtitle', ?, ?)`,
			version, index, codec, image)
		if err != nil {
			t.Fatal(err)
		}
		id, _ := res.LastInsertId()
		return id
	}
	pgs := track(f.v1080, 2, "hdmv_pgs_subtitle", 1)
	pgs4k := track(f.v4k, 2, "hdmv_pgs_subtitle", 1)
	text := track(f.v1080, 3, "subrip", 0)

	web := browserCaps(true)
	web["video_codecs"] = []map[string]any{{"codec": "h264"}, {"codec": "hevc", "max_bit_depth": 10}}
	tv := tclCaps()
	tv["subtitle_codecs"] = []string{"subrip", "hdmv_pgs_subtitle"}
	tv["fmp4_stream"] = true

	start := func(token string, body map[string]any, want int) burnSession {
		t.Helper()
		body["item_id"] = f.movieID
		r := f.do("POST", "/api/v1/playback/sessions", token, body)
		if r.code != want {
			t.Fatalf("%v: %d %s", body, r.code, r.body)
		}
		var s burnSession
		if want == 201 {
			r.json(t, &s)
		}
		return s
	}

	plain := start(f.adminTok, map[string]any{"version_id": f.v1080, "capabilities": web}, 201)
	if plain.Decision == "transcode" || plain.BurnedSubtitleID != 0 || !plain.SubtitleBurn {
		t.Fatalf("no subtitle picked: %+v", plain)
	}
	got := start(f.adminTok, map[string]any{"version_id": f.v1080, "subtitle_track_id": pgs, "capabilities": web}, 201)
	if got.Decision != "transcode" || got.BurnedSubtitleID != pgs || got.Stream.Protocol != "fmp4" || !strings.Contains(got.Reason, "drawn into the video") {
		t.Fatalf("browser picking PGS: %+v", got)
	}
	// A text track is the player's to show: the decision does not move.
	got = start(f.adminTok, map[string]any{"version_id": f.v1080, "subtitle_track_id": text, "capabilities": web}, 201)
	if got.Decision != plain.Decision || got.Reason != plain.Reason || got.BurnedSubtitleID != 0 {
		t.Fatalf("text track: %+v, without: %+v", got, plain)
	}
	// A player that has the file and draws PGS itself keeps direct play.
	got = start(f.adminTok, map[string]any{"version_id": f.v1080, "subtitle_track_id": pgs, "capabilities": tv}, 201)
	if got.Decision != "direct_play" || got.BurnedSubtitleID != 0 {
		t.Fatalf("TV direct play: %+v", got)
	}
	// The track says which version, when the request does not.
	if got = start(f.adminTok, map[string]any{"subtitle_track_id": pgs, "capabilities": web}, 201); got.Version.ID != f.v1080 {
		t.Fatalf("version %d, want the track's %d", got.Version.ID, f.v1080)
	}
	start(f.adminTok, map[string]any{"version_id": f.v1080, "subtitle_track_id": pgs4k, "capabilities": web}, 404)
	start(f.adminTok, map[string]any{"subtitle_track_id": 999999, "capabilities": web}, 404)
	// The friend's ceiling is 1080p: a 4K version's track does not exist for them.
	start(f.friendTok, map[string]any{"subtitle_track_id": pgs4k, "capabilities": web}, 404)

	// A player that takes no converted stream plays as before and is not
	// offered the subtitle; asking anyway is refused.
	if got := start(f.adminTok, map[string]any{"version_id": f.v1080, "capabilities": tclCaps()}, 201); got.SubtitleBurn {
		t.Fatalf("offered to a player that takes no converted stream: %+v", got)
	}
	start(f.adminTok, map[string]any{"version_id": f.v1080, "subtitle_track_id": pgs, "capabilities": tclCaps()}, 422)

	// An account that may not convert keeps direct play and is told why.
	var friend int64
	if err := f.db.QueryRow(`SELECT id FROM users WHERE username = 'friend'`).Scan(&friend); err != nil {
		t.Fatal(err)
	}
	res := "1080p"
	if err := f.srv.Admin.SetPolicy(t.Context(), friend, admin.UserPolicy{MaxResolution: &res, AllowTranscode: false}); err != nil {
		t.Fatal(err)
	}
	if s := start(f.friendTok, map[string]any{"version_id": f.v1080, "capabilities": tv}, 201); s.SubtitleBurn || s.Decision != "direct_play" {
		t.Fatalf("no conversion allowed: %+v", s)
	}
	r := f.do("POST", "/api/v1/playback/sessions", f.friendTok, map[string]any{"item_id": f.movieID, "version_id": f.v1080, "subtitle_track_id": pgs, "capabilities": web})
	if r.code != 403 || !strings.Contains(string(r.body), "not allowed") {
		t.Fatalf("no conversion allowed: %d %s", r.code, r.body)
	}
}

// A sidecar picture subtitle is drawn into the served stream, on both kinds of
// stream, and only from inside the library.
func TestPictureSubtitleSidecarStream(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	ff, err1 := osexec.LookPath("ffmpeg")
	fp, err2 := osexec.LookPath("ffprobe")
	if err1 != nil || err2 != nil {
		t.Skip("ffmpeg or ffprobe not on PATH")
	}
	rmx := remux.New(ff, fp, 2, nil)
	if x, err := rmx.Detect(t.Context()); err != nil || !x.X264 {
		t.Skip("ffmpeg has no libx264")
	}
	withHLS(t, f, rmx)
	f.srv.Playback.CanTranscode = true
	var epPath string
	if err := f.db.QueryRow(`SELECT path FROM media_versions WHERE id = ?`, f.episodeVerID).Scan(&epPath); err != nil {
		t.Fatal(err)
	}
	if msg, err := osexec.Command(ff, "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=320x180:r=24:d=10",
		"-c:v", "libx264", "-pix_fmt", "yuv420p", "-f", "matroska", "-y", epPath).CombinedOutput(); err != nil {
		t.Fatalf("fixture: %v %s", err, msg)
	}
	sup := strings.TrimSuffix(epPath, filepath.Ext(epPath)) + ".en.sup"
	res, err := f.db.Exec(`INSERT INTO media_streams (version_id, kind, codec, is_external, external_path, is_image_based)
		VALUES (?, 'subtitle', 'hdmv_pgs_subtitle', 1, ?, 1)`, f.episodeVerID, sup)
	if err != nil {
		t.Fatal(err)
	}
	id, _ := res.LastInsertId()
	// An empty display set on a 1080p canvas: enough for ffmpeg to open.
	empty := []byte{'P', 'G', 0, 0, 0, 90, 0, 0, 0, 0, 0x16, 0, 11, 0x07, 0x80, 0x04, 0x38, 0x10, 0, 0, 0x80, 0, 0, 0,
		'P', 'G', 0, 0, 0, 90, 0, 0, 0, 0, 0x80, 0, 0}
	if err := os.WriteFile(sup, empty, 0o644); err != nil {
		t.Fatal(err)
	}
	for _, hls := range []bool{false, true} {
		caps := browserCaps(!hls)
		caps["hls_stream"] = hls
		r := f.do("POST", "/api/v1/playback/sessions", f.adminTok, map[string]any{"item_id": f.episodeID, "subtitle_track_id": id, "capabilities": caps})
		var sess burnSession
		r.json(t, &sess)
		if r.code != 201 || sess.Decision != "transcode" {
			t.Fatalf("start hls=%v: %d %s", hls, r.code, r.body)
		}
		var seek struct{ URL string }
		r = f.do("GET", sess.Stream.SeekURL+"?position_ms="+strconv.Itoa(1000), f.adminTok, nil)
		if r.code != 200 {
			t.Fatalf("seek hls=%v: %d %s", hls, r.code, r.body)
		}
		r.json(t, &seek)
		r = f.do("GET", seek.URL, f.adminTok, nil)
		want := "tfhd"
		if hls {
			want = "#EXTINF"
		}
		if r.code != 200 || !strings.Contains(string(r.body), want) {
			t.Fatalf("stream hls=%v: %d %d bytes %.200s", hls, r.code, len(r.body), r.body)
		}

		// A path that left the library is not opened.
		if _, err := f.db.Exec(`UPDATE media_streams SET external_path = ? WHERE id = ?`, f.outsidePath, id); err != nil {
			t.Fatal(err)
		}
		url := seek.URL
		if hls {
			url = sess.Stream.SeekURL
		}
		if r := f.do("GET", url, f.adminTok, nil); r.code != 404 || !strings.Contains(string(r.body), "file_unavailable") {
			t.Fatalf("outside the library, hls=%v: %d %s", hls, r.code, r.body)
		}
		if _, err := f.db.Exec(`UPDATE media_streams SET external_path = ? WHERE id = ?`, sup, id); err != nil {
			t.Fatal(err)
		}
		if r := f.do("POST", "/api/v1/playback/sessions/"+sess.SessionID+"/events", f.adminTok, map[string]any{"type": "stop", "position_ms": 0}); r.code != 204 {
			t.Fatalf("stop: %d %s", r.code, fmt.Sprint(string(r.body)))
		}
	}
}
