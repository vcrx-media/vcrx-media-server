package api

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	osexec "os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/household"
	"github.com/pete-builds/vcrx-media-server/server/internal/live"
)

// liveStreamHost is in every stream URL the fixture's playlist names; no
// answer to a client may ever contain it.
const liveStreamHost = "streams.example"

// withLive gives the fixture a playlist with two channels, the first with a
// cached logo and a programme on now with artwork the server holds already,
// and returns that channel's id.
func withLive(t *testing.T, f *fixture) int64 {
	t.Helper()
	ctx := context.Background()
	store := &live.Store{DB: f.db}
	logos := t.TempDir()
	src, err := store.EnsureSource(ctx, "Walk", "https://playlists.example/walk.m3u?token=s3cret", "")
	if err != nil {
		t.Fatal(err)
	}
	if err := store.Sync(ctx, src, []live.Entry{
		{Name: "Walk News", TvgID: "walk.news", Number: "3", URL: "https://" + liveStreamHost + "/news.m3u8", Logo: "https://img.example/news.png"},
		{Name: "Walk Weather", Number: "4", URL: "https://" + liveStreamHost + "/wx.m3u8"},
	}); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(logos, "news.png"), []byte("\x89PNG\r\n\x1a\nlogo"), 0o600); err != nil {
		t.Fatal(err)
	}
	var id int64
	if err := f.db.QueryRow(`UPDATE channels SET logo_file = 'news.png' WHERE name = 'Walk News' RETURNING id`).Scan(&id); err != nil {
		t.Fatal(err)
	}
	// On now, for the guide and the channel list's now, with artwork the
	// server already holds: the production fetcher reaches public addresses
	// only, so the test puts the picture where a fetch would have.
	artLink := "https://" + liveArtHost + liveArtPath
	now := time.Now()
	if _, err := f.db.Exec(`INSERT INTO programs (channel_id, start_ms, stop_ms, title, icon_url) VALUES (?, ?, ?, 'Walk Bulletin', ?)`,
		id, now.Add(-10*time.Minute).UnixMilli(), now.Add(50*time.Minute).UnixMilli(), artLink); err != nil {
		t.Fatal(err)
	}
	art := live.NewArt(t.TempDir())
	if err := os.WriteFile(filepath.Join(art.Dir, live.ArtName(artLink)+".jpg"), []byte("\xff\xd8\xffbulletin"), 0o600); err != nil {
		t.Fatal(err)
	}
	f.srv.Live = &Live{Store: store, LogoDir: logos, Art: art}
	return id
}

// liveArtHost and liveArtPath are the Walk Bulletin's artwork link; no
// answer to a client may ever contain them.
const liveArtHost = "art.example"

const liveArtPath = "/guide-art/s3cret/bulletin.jpg"

// bulletinStart is when the Walk Bulletin started, for its artwork's URL.
func bulletinStart(t *testing.T, f *fixture) int64 {
	t.Helper()
	var start int64
	if err := f.db.QueryRow(`SELECT start_ms FROM programs WHERE title = 'Walk Bulletin'`).Scan(&start); err != nil {
		t.Fatal(err)
	}
	return start
}

// withLiveStream makes a channel watchable: its stream is ffmpeg drawing a
// test pattern in real time on this machine, and its playlist becomes the
// admin's own file, which may name a stream on loopback. Segments are 1 s, so
// a playlist is ready about 3 s after the first viewer asks.
func withLiveStream(t *testing.T, f *fixture, channel int64) {
	t.Helper()
	srv, ff := testStreamServer(t)
	if _, err := f.db.Exec(`UPDATE channels SET stream_url = ? WHERE id = ?`, srv.URL+"/live.ts", channel); err != nil {
		t.Fatal(err)
	}
	if _, err := f.db.Exec(`UPDATE live_sources SET url = '/config/walk.m3u'`); err != nil {
		t.Fatal(err)
	}
	f.srv.Live.Streams = testStreams(t, ff)
}

// testStreams pulls with 1 s segments into a temporary folder.
func testStreams(t *testing.T, ff string) *live.Streams {
	t.Helper()
	streams := &live.Streams{FFmpeg: ff, Root: t.TempDir(), SegmentSeconds: 1, Ready: 30 * time.Second}
	t.Cleanup(streams.Close)
	return streams
}

// testStreamServer is a channel's stream on loopback: every request gets
// ffmpeg drawing a test pattern in real time. It returns ffmpeg's path too,
// and skips the test where ffmpeg is missing (never in CI).
func testStreamServer(t *testing.T) (*httptest.Server, string) {
	t.Helper()
	ff, err := osexec.LookPath("ffmpeg")
	if err != nil {
		if os.Getenv("CI") != "" {
			t.Fatal("ffmpeg must be installed in CI")
		}
		t.Skip("ffmpeg not on PATH")
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		cmd := osexec.CommandContext(r.Context(), ff, "-loglevel", "error", "-re", "-f", "lavfi", "-i", "testsrc=size=160x90:rate=10",
			"-f", "lavfi", "-i", "sine=frequency=440", "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-g", "10",
			"-c:a", "mp2", "-f", "mpegts", "pipe:1")
		out, err := cmd.StdoutPipe()
		if err != nil || cmd.Start() != nil {
			http.Error(w, "no ffmpeg", http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "video/mp2t")
		fl, _ := w.(http.Flusher)
		buf := make([]byte, 32<<10)
		for {
			n, err := out.Read(buf)
			if n > 0 {
				if _, werr := w.Write(buf[:n]); werr != nil {
					break
				}
				if fl != nil {
					fl.Flush()
				}
			}
			if err != nil {
				break
			}
		}
		_ = cmd.Wait()
	}))
	t.Cleanup(srv.Close)
	return srv, ff
}

// startLiveWatch asks to watch a channel and waits for its playlist, and
// returns the run.
func startLiveWatch(t *testing.T, f *fixture, tok string, channel int64) string {
	t.Helper()
	r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch", channel), tok, nil)
	var out struct{ Run, Playlist string }
	r.json(t, &out)
	if r.code != 200 || out.Run == "" || out.Playlist != fmt.Sprintf("/api/v1/live/channels/%d/hls/%s/index.m3u8", channel, out.Run) {
		t.Fatalf("watch: %d %s", r.code, r.body)
	}
	if r := f.do("GET", out.Playlist, tok, nil); r.code != 200 || !strings.Contains(string(r.body), "#EXTINF") {
		t.Fatalf("live playlist: %d %s", r.code, r.body)
	}
	return out.Run
}

func TestLiveWatch(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	withLiveStream(t, f, news)
	friend := f.userID("friend")
	watch := fmt.Sprintf("/api/v1/live/channels/%d/watch", news)
	if r := f.do("POST", watch, f.friendTok, nil); r.code != 404 {
		t.Fatalf("watch without the grant: %d %s", r.code, r.body)
	}
	if r := f.do("GET", "/api/v1/me", f.friendTok, nil); !strings.Contains(string(r.body), `"live_tv":false`) {
		t.Errorf("me without the grant: %s", r.body)
	}
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", friend), f.adminTok, map[string]any{"allow_transcode": true, "allow_live_tv": true}); r.code != 204 {
		t.Fatalf("grant: %d %s", r.code, r.body)
	}
	run := startLiveWatch(t, f, f.friendTok, news)
	// The admin joins the same pull.
	if again := startLiveWatch(t, f, f.adminTok, news); again != run || f.srv.Live.Streams.Running() != 1 {
		t.Errorf("a second viewer got run %s with %d pulls, want %s with one", again, f.srv.Live.Streams.Running(), run)
	}
	base := fmt.Sprintf("/api/v1/live/channels/%d/hls/%s/", news, run)
	r := f.do("GET", base+"index.m3u8", f.friendTok, nil)
	if r.hdr.Get("Content-Type") != "application/vnd.apple.mpegurl" || strings.Contains(string(r.body), "127.0.0.1") || strings.Contains(string(r.body), "live.ts") {
		t.Errorf("playlist %q:\n%s", r.hdr.Get("Content-Type"), r.body)
	}
	if r := f.do("GET", base+"init.mp4", f.friendTok, nil); r.code != 200 || r.hdr.Get("Content-Type") != "video/mp4" || len(r.body) == 0 {
		t.Errorf("init segment: %d %q", r.code, r.hdr.Get("Content-Type"))
	}
	if r := f.do("GET", base+"..%2F..%2Fvcrx.db", f.friendTok, nil); r.code != 404 {
		t.Errorf("a path for a segment: %d", r.code)
	}
	// Browsers without HLS: one fragmented MP4, read for a moment.
	srv := httptest.NewServer(f.h)
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, srv.URL+base+"stream.mp4", nil)
	req.Header.Set("Authorization", "Bearer "+f.friendTok)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	head := make([]byte, 64<<10)
	n, _ := io.ReadAtLeast(resp.Body, head, 32<<10)
	cancel()
	_ = resp.Body.Close()
	if resp.StatusCode != 200 || resp.Header.Get("Content-Type") != "video/mp4" || n < 8 || string(head[4:8]) != "ftyp" || !bytes.Contains(head[:n], []byte("moof")) {
		t.Errorf("stream.mp4: %d %q, %d bytes", resp.StatusCode, resp.Header.Get("Content-Type"), n)
	}
	// /me tells the web app to show IPTV.
	if r := f.do("GET", "/api/v1/me", f.friendTok, nil); !strings.Contains(string(r.body), `"live_tv":true`) {
		t.Errorf("me: %s", r.body)
	}
	// The admin leaves: the friend is still watching, so the pull stays.
	if r := f.do("POST", base+"leave", f.adminTok, nil); r.code != 204 || f.srv.Live.Streams.Running() != 1 {
		t.Errorf("admin left: %d, %d pulls, want the friend's still running", r.code, f.srv.Live.Streams.Running())
	}
	// The admin turns the channel off: the stream stops for everyone.
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/live/channels/%d", news), f.adminTok, map[string]any{"enabled": false}); r.code != 204 {
		t.Fatalf("disable: %d", r.code)
	}
	if n := f.srv.Live.Streams.Running(); n != 0 {
		t.Errorf("%d pulls still running after the channel was turned off", n)
	}
	if r := f.do("GET", base+"index.m3u8", f.adminTok, nil); r.code != 404 {
		t.Errorf("playlist of a channel turned off: %d", r.code)
	}
}

// Split-screen size is a conversion, so it follows the account's permission
// to convert, whoever else is watching. Full size never asks for it.
func TestSplitScreenFollowsTheConvertingPermission(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	withLiveStream(t, f, news)
	streams := f.srv.Live.Streams
	streams.Shrink = true
	friend := f.userID("friend")
	may := func(convert bool) {
		t.Helper()
		if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", friend), f.adminTok, map[string]any{"allow_transcode": convert, "allow_live_tv": true}); r.code != 204 {
			t.Fatalf("policy: %d %s", r.code, r.body)
		}
	}
	watch := func(tok, query string) resp {
		return f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch%s", news, query), tok, nil)
	}
	may(false)
	wantError(t, "split screen without the permission", watch(f.friendTok, "?size=small"), 403, "playback_refused")
	if n := streams.Running(); n != 0 {
		t.Errorf("a refused split screen started %d pulls", n)
	}
	if got := liveNames(t, f.do("GET", "/api/v1/live/recent", f.friendTok, nil)); got != "" {
		t.Errorf("recently watched after a refusal: %q", got)
	}
	// An admin has no such limit, and their pull opens it to nobody else.
	if r := watch(f.adminTok, "?size=small"); r.code != 200 {
		t.Fatalf("admin's split screen: %d %s", r.code, r.body)
	}
	wantError(t, "joining a running split screen", watch(f.friendTok, "?size=small"), 403, "playback_refused")
	if r := watch(f.friendTok, ""); r.code != 200 {
		t.Errorf("full size without the permission: %d %s", r.code, r.body)
	}
	may(true)
	r := watch(f.friendTok, "?size=small")
	if r.code != 200 {
		t.Fatalf("split screen with the permission: %d %s", r.code, r.body)
	}
	var on struct{ Run, Playlist string }
	r.json(t, &on)
	base := strings.TrimSuffix(on.Playlist, "index.m3u8")
	if r := f.do("GET", on.Playlist, f.friendTok, nil); r.code != 200 {
		t.Fatalf("split screen's playlist: %d %s", r.code, r.body)
	}
	// Taken away while it plays, it ends at the next request, for them only.
	may(false)
	for _, file := range []string{"index.m3u8", "init.mp4", "stream.mp4"} {
		wantError(t, file+" after losing the permission", f.do("GET", base+file, f.friendTok, nil), 403, "playback_refused")
	}
	if r := f.do("GET", on.Playlist, f.adminTok, nil); r.code != 200 {
		t.Errorf("the admin's split screen went too: %d %s", r.code, r.body)
	}
	// The last viewer to lose it stops the conversion.
	may(true)
	if r := f.do("GET", on.Playlist, f.friendTok, nil); r.code != 200 {
		t.Fatalf("back with the permission: %d %s", r.code, r.body)
	}
	if r := f.do("POST", base+"leave", f.adminTok, nil); r.code != 204 {
		t.Fatalf("admin leaves: %d", r.code)
	}
	may(false)
	wantError(t, "the last viewer after losing the permission", f.do("GET", on.Playlist, f.friendTok, nil), 403, "playback_refused")
	if streams.IsSmall(news, on.Run) {
		t.Error("the conversion runs on with nobody allowed to watch it")
	}
	// A server that does not shrink answers with the full stream: no conversion.
	may(false)
	streams.Shrink = false
	if r := watch(f.friendTok, "?size=small"); r.code != 200 {
		t.Errorf("a small request where nothing is converted: %d %s", r.code, r.body)
	}
}

// The endless stream is one request, so it reads the policy again as it goes:
// losing the converting permission ends a split-screen one, and losing IPTV
// ends any.
func TestAnOpenLiveStreamEndsWithItsPermission(t *testing.T) {
	t.Parallel()
	for name, tc := range map[string]struct {
		query string
		after map[string]any
	}{
		"split screen, converting taken away": {"?size=small", map[string]any{"allow_transcode": false, "allow_live_tv": true}},
		"full size, IPTV taken away":          {"", map[string]any{"allow_transcode": true, "allow_live_tv": false}},
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t)
			news := withLive(t, f)
			withLiveStream(t, f, news)
			f.srv.Live.Streams.Shrink = true
			set := func(p map[string]any) {
				t.Helper()
				if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", f.userID("friend")), f.adminTok, p); r.code != 204 {
					t.Fatalf("policy: %d %s", r.code, r.body)
				}
			}
			set(map[string]any{"allow_transcode": true, "allow_live_tv": true})
			var on struct{ Playlist string }
			f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch%s", news, tc.query), f.friendTok, nil).json(t, &on)
			ended := make(chan resp, 1)
			go func() {
				ended <- f.do("GET", strings.TrimSuffix(on.Playlist, "index.m3u8")+"stream.mp4", f.friendTok, nil)
			}()
			// The admin's request waits for the first segments, so the stream is under way.
			if r := f.do("GET", on.Playlist, f.adminTok, nil); r.code != 200 {
				t.Fatalf("playlist: %d %s", r.code, r.body)
			}
			select {
			case r := <-ended:
				t.Fatalf("the stream ended by itself: %d, %d bytes", r.code, len(r.body))
			default:
			}
			if r := f.do("POST", strings.TrimSuffix(on.Playlist, "index.m3u8")+"leave", f.adminTok, nil); r.code != 204 {
				t.Fatalf("admin leaves: %d", r.code)
			}
			set(tc.after)
			select {
			case r := <-ended:
				if r.code != 200 || len(r.body) == 0 {
					t.Errorf("the stream had not begun: %d %s", r.code, r.body)
				}
				if n := f.srv.Live.Streams.Running(); n != 0 {
					t.Errorf("%d pulls run on with nobody watching", n)
				}
			case <-time.After(20 * time.Second):
				t.Error("the stream still runs 20 seconds after the permission went")
				f.srv.Live.Streams.Close()
				<-ended
			}
		})
	}
}

func TestLiveChannelsFollowTheGrant(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	friend := f.userID("friend")

	// No grant: nothing listed, no logo.
	if r := f.do("GET", "/api/v1/live/channels", f.friendTok, nil); r.code != 200 || strings.Contains(string(r.body), "Walk") {
		t.Fatalf("ungranted list: %d %s", r.code, r.body)
	}
	if r := f.do("GET", fmt.Sprintf("/api/v1/live/channels/%d/logo", news), f.friendTok, nil); r.code != 404 {
		t.Fatalf("ungranted logo: %d", r.code)
	}
	// The admin sees them without a grant, numbered, and without a stream URL.
	r := f.do("GET", "/api/v1/live/channels", f.adminTok, nil)
	if r.code != 200 || !strings.Contains(string(r.body), `"name":"Walk News"`) || !strings.Contains(string(r.body), `"number":"3"`) {
		t.Fatalf("admin list: %d %s", r.code, r.body)
	}
	if strings.Contains(string(r.body), "source_id") {
		t.Errorf("the viewer's list carries admin fields: %s", r.body)
	}

	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", friend), f.adminTok, map[string]any{"allow_transcode": true, "allow_live_tv": true}); r.code != 204 {
		t.Fatalf("grant: %d %s", r.code, r.body)
	}
	if r := f.do("GET", "/api/v1/admin/users", f.adminTok, nil); !strings.Contains(string(r.body), `"allow_live_tv":true`) {
		t.Errorf("the users list does not show the grant: %.300s", r.body)
	}
	if r := f.do("GET", "/api/v1/live/channels", f.friendTok, nil); r.code != 200 || !strings.Contains(string(r.body), "Walk Weather") {
		t.Fatalf("granted list: %d %s", r.code, r.body)
	}
	r = f.do("GET", fmt.Sprintf("/api/v1/live/channels/%d/logo", news), f.friendTok, nil)
	if r.code != 200 || r.hdr.Get("Content-Type") != "image/png" || !strings.HasPrefix(string(r.body), "\x89PNG") {
		t.Fatalf("granted logo: %d %q", r.code, r.hdr.Get("Content-Type"))
	}

	// The admin turns News off and renumbers Weather.
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/live/channels/%d", news), f.adminTok, map[string]any{"enabled": false}); r.code != 204 {
		t.Fatalf("disable: %d %s", r.code, r.body)
	}
	r = f.do("GET", "/api/v1/live/channels", f.friendTok, nil)
	if strings.Contains(string(r.body), "Walk News") {
		t.Errorf("a disabled channel is still listed: %s", r.body)
	}
	if r := f.do("GET", fmt.Sprintf("/api/v1/live/channels/%d/logo", news), f.friendTok, nil); r.code != 404 {
		t.Errorf("a disabled channel's logo: %d", r.code)
	}
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/live/channels/%d", news), f.adminTok, map[string]any{"number": strings.Repeat("9", 17)}); r.code != 400 {
		t.Errorf("a 17-character number: %d", r.code)
	}
	if r := f.do("PUT", "/api/v1/admin/live/channels/99999", f.adminTok, map[string]any{"enabled": true}); r.code != 404 {
		t.Errorf("a missing channel: %d", r.code)
	}

	// The admin lists: disabled channels too, with the admin's fields; the
	// source without its URL or token.
	r = f.do("GET", "/api/v1/admin/live/channels", f.adminTok, nil)
	if !strings.Contains(string(r.body), "Walk News") || !strings.Contains(string(r.body), `"enabled":false`) {
		t.Errorf("admin channels: %s", r.body)
	}
	all := string(r.body)
	r = f.do("GET", "/api/v1/admin/live/sources", f.adminTok, nil)
	// The playlist shows as its host only: no path, no query, no token.
	if !strings.Contains(string(r.body), `"name":"Walk"`) || !strings.Contains(string(r.body), `"playlist":"https://playlists.example/…"`) ||
		strings.Contains(string(r.body), "s3cret") || strings.Contains(string(r.body), "walk.m3u") {
		t.Errorf("admin sources: %s", r.body)
	}
	all += string(r.body)
	// Not from any answer: no stream URL.
	if strings.Contains(all, liveStreamHost) {
		t.Errorf("a stream URL reached a client: %s", all)
	}
	// The friend may not use the admin routes.
	if r := f.do("GET", "/api/v1/admin/live/channels", f.friendTok, nil); r.code != 403 {
		t.Errorf("friend on the admin list: %d", r.code)
	}
}

func TestLiveGuide(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	withLive(t, f)
	friend := f.userID("friend")
	if r := f.do("GET", "/api/v1/live/guide", f.friendTok, nil); r.code != 200 || strings.Contains(string(r.body), "Walk") {
		t.Fatalf("ungranted guide: %d %s", r.code, r.body)
	}
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", friend), f.adminTok, map[string]any{"allow_transcode": true, "allow_live_tv": true}); r.code != 204 {
		t.Fatalf("grant: %d %s", r.code, r.body)
	}
	r := f.do("GET", "/api/v1/live/guide", f.friendTok, nil)
	var g struct {
		From, To int64
		Channels []struct {
			Name     string
			Programs []struct{ Title string }
		}
	}
	r.json(t, &g)
	if r.code != 200 || g.To-g.From != int64(3*time.Hour/time.Millisecond) || len(g.Channels) != 2 ||
		len(g.Channels[0].Programs) != 1 || g.Channels[0].Programs[0].Title != "Walk Bulletin" || len(g.Channels[1].Programs) != 0 {
		t.Fatalf("guide: %d %s", r.code, r.body)
	}
	// The channel list carries what is on now.
	if r := f.do("GET", "/api/v1/live/channels", f.friendTok, nil); !strings.Contains(string(r.body), `"now":{`) || !strings.Contains(string(r.body), "Walk Bulletin") {
		t.Errorf("channels without now: %s", r.body)
	}
	// An hour from now, the bulletin has ended.
	later := time.Now().Add(time.Hour).UnixMilli()
	if r := f.do("GET", fmt.Sprintf("/api/v1/live/guide?from=%d", later), f.friendTok, nil); strings.Contains(string(r.body), "Walk Bulletin") {
		t.Errorf("guide an hour on: %s", r.body)
	}
	// channels narrows the answer to the ids named, in channel order.
	var all struct{ Channels []struct{ ID int64 } }
	r.json(t, &all)
	first, second := all.Channels[0].ID, all.Channels[1].ID
	for q, want := range map[string]int{
		fmt.Sprint(second):                  1,
		fmt.Sprintf("%d,%d", second, first): 2,
		fmt.Sprintf("%d,%d", first, 999999): 1,
		"999999":                            0,
	} {
		var named struct {
			Channels []struct {
				ID       int64
				Programs []struct{ Title string }
			}
		}
		r := f.do("GET", "/api/v1/live/guide?channels="+q, f.friendTok, nil)
		r.json(t, &named)
		if r.code != 200 || len(named.Channels) != want {
			t.Errorf("guide?channels=%s: %d %s", q, r.code, r.body)
		}
		if want == 2 && (named.Channels[0].ID != first || len(named.Channels[0].Programs) != 1) {
			t.Errorf("guide?channels=%s not in channel order with programmes: %s", q, r.body)
		}
	}
	tooMany := strings.Repeat("1,", live.MaxGuideChannels) + "1"
	for _, q := range []string{"channels=", "channels=news", "channels=1,,2", "channels=" + tooMany, "from=soon", "to=later", fmt.Sprintf("from=%d&to=%d", later, later), fmt.Sprintf("from=%d&to=%d", later, later+int64(25*time.Hour/time.Millisecond))} {
		if r := f.do("GET", "/api/v1/live/guide?"+q, f.friendTok, nil); r.code != 400 {
			t.Errorf("guide?%s: %d, want 400", q, r.code)
		}
	}
}

// Without live_tv in vcrx.yaml (Live unset), the viewer's list is empty and
// the rest answer 404, rather than failing.
func TestLiveOffAnswersEmpty(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	if r := f.do("GET", "/api/v1/live/channels", f.adminTok, nil); r.code != 200 || string(r.body) != `{"channels":[]}`+"\n" {
		t.Errorf("list: %d %q", r.code, r.body)
	}
	if r := f.do("GET", "/api/v1/live/channels/1/logo", f.adminTok, nil); r.code != 404 {
		t.Errorf("logo: %d", r.code)
	}
	if r := f.do("POST", "/api/v1/admin/live/sources/1/refresh", f.adminTok, nil); r.code != 404 {
		t.Errorf("refresh: %d", r.code)
	}
}

// liveNames are the channel names in a GET /live/favourites or /live/recent answer.
func liveNames(t *testing.T, r resp) string {
	t.Helper()
	var out struct{ Channels []struct{ Name string } }
	r.json(t, &out)
	if r.code != 200 {
		t.Fatalf("%d %s", r.code, r.body)
	}
	var names []string
	for _, c := range out.Channels {
		names = append(names, c.Name)
	}
	return strings.Join(names, ",")
}

// Favourites and recently watched are each person's own: an account and a
// household profile never see each other's. Recent comes from the server's
// own watch path, not from anything the client says.
func TestLiveFavouritesAndRecentArePerPerson(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	withLiveStream(t, f, news)
	// One pull at a time, so a second channel is refused as busy.
	f.srv.Live.Streams.MaxStreams = 1
	friend := f.userID("friend")
	grant := func(user int64) {
		t.Helper()
		if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", user), f.adminTok, map[string]any{"allow_transcode": true, "allow_live_tv": true}); r.code != 204 {
			t.Fatalf("grant: %d %s", r.code, r.body)
		}
	}
	grant(friend)
	var weather int64
	if err := f.db.QueryRow(`SELECT id FROM channels WHERE name = 'Walk Weather'`).Scan(&weather); err != nil {
		t.Fatal(err)
	}
	fav := func(tok string, id int64, method string) int {
		t.Helper()
		return f.do(method, fmt.Sprintf("/api/v1/live/channels/%d/favourite", id), tok, nil).code
	}

	// A household profile of the admin's, granted IPTV too.
	f.srv.Household = &household.Store{DB: f.db, AvatarDir: filepath.Join(t.TempDir(), "avatars")}
	f.srv.PINs = household.NewLimiter(household.PINWindow)
	r := f.do("POST", "/api/v1/admin/profiles", f.adminTok, map[string]any{"name": "Kid"})
	var p struct{ ID int64 }
	r.json(t, &p)
	if r.code != 201 {
		t.Fatalf("create profile: %d %s", r.code, r.body)
	}
	grant(p.ID)
	r = f.do("POST", "/api/v1/auth/switch", f.login("pete", "adminpass1"), map[string]any{"user_id": p.ID})
	var sw struct{ Token string }
	r.json(t, &sw)
	if r.code != 200 || sw.Token == "" {
		t.Fatalf("switch: %d %s", r.code, r.body)
	}
	kid := sw.Token

	if c := fav(f.friendTok, weather, "PUT"); c != 204 {
		t.Fatalf("favourite: %d", c)
	}
	if c := fav(f.friendTok, news, "PUT"); c != 204 {
		t.Fatalf("favourite: %d", c)
	}
	if c := fav(kid, weather, "PUT"); c != 204 {
		t.Fatalf("kid's favourite: %d", c)
	}
	if c := fav(f.friendTok, weather, "DELETE"); c != 204 {
		t.Fatalf("unfavourite: %d", c)
	}
	if got := liveNames(t, f.do("GET", "/api/v1/live/favourites", f.friendTok, nil)); got != "Walk News" {
		t.Errorf("friend's favourites %q", got)
	}
	if got := liveNames(t, f.do("GET", "/api/v1/live/favourites", kid, nil)); got != "Walk Weather" {
		t.Errorf("kid's favourites %q", got)
	}
	if got := liveNames(t, f.do("GET", "/api/v1/live/favourites", f.adminTok, nil)); got != "" {
		t.Errorf("admin's favourites %q, want none", got)
	}
	if c := fav(f.friendTok, 9999, "PUT"); c != 404 {
		t.Errorf("favourite of no channel: %d", c)
	}

	// Nothing watched yet; then the friend starts News, and only they have it.
	if got := liveNames(t, f.do("GET", "/api/v1/live/recent", f.friendTok, nil)); got != "" {
		t.Errorf("recent before watching: %q", got)
	}
	startLiveWatch(t, f, f.friendTok, news)
	if got := liveNames(t, f.do("GET", "/api/v1/live/recent", f.friendTok, nil)); got != "Walk News" {
		t.Errorf("friend's recent after watching: %q", got)
	}
	for name, tok := range map[string]string{"kid": kid, "admin": f.adminTok} {
		if got := liveNames(t, f.do("GET", "/api/v1/live/recent", tok, nil)); got != "" {
			t.Errorf("%s's recent %q, want none: the friend watched", name, got)
		}
	}
	// The split-screen cap says so in its own words: other streams are free.
	f.srv.Live.Streams.MaxStreams, f.srv.Live.Streams.MaxSmall, f.srv.Live.Streams.Shrink = 0, 1, true
	if r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch?size=small", news), f.friendTok, nil); r.code != 200 {
		t.Fatalf("small watch: %d %s", r.code, r.body)
	}
	if r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch?size=small", weather), f.friendTok, nil); r.code != 409 || !strings.Contains(string(r.body), "split_screen_busy") {
		t.Errorf("small watch past the cap: %d %s", r.code, r.body)
	}
	f.srv.Live.Streams.MaxStreams = 1
	// A watch that is refused is not a watch: every stream busy (the
	// friend's pull of News holds the one) ...
	if r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch", weather), kid, nil); r.code != 409 || !strings.Contains(string(r.body), "streams_busy") {
		t.Fatalf("watch with every stream busy: %d %s", r.code, r.body)
	}
	if got := liveNames(t, f.do("GET", "/api/v1/live/recent", kid, nil)); got != "" {
		t.Errorf("kid's recent after a busy refusal: %q", got)
	}
	// ... or the channel turned off.
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/live/channels/%d", weather), f.adminTok, map[string]any{"enabled": false}); r.code != 204 {
		t.Fatalf("disable: %d", r.code)
	}
	if r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/watch", weather), kid, nil); r.code != 404 {
		t.Fatalf("watch a channel turned off: %d %s", r.code, r.body)
	}
	if got := liveNames(t, f.do("GET", "/api/v1/live/recent", kid, nil)); got != "" {
		t.Errorf("kid's recent after a refused watch: %q", got)
	}

	// The grant taken away: both lists empty, and no changes.
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", friend), f.adminTok, map[string]any{"allow_transcode": true}); r.code != 204 {
		t.Fatalf("revoke: %d", r.code)
	}
	for _, path := range []string{"/api/v1/live/favourites", "/api/v1/live/recent"} {
		if got := liveNames(t, f.do("GET", path, f.friendTok, nil)); got != "" {
			t.Errorf("%s without the grant: %q", path, got)
		}
	}
	if c := fav(f.friendTok, news, "DELETE"); c != 404 {
		t.Errorf("unfavourite without the grant: %d", c)
	}
}

// Programme artwork comes through the server: the channel list says has_art,
// the picture is at /art?start=, and the guide's link never reaches a client.
func TestLiveProgrammeArt(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	start := bulletinStart(t, f)
	art := fmt.Sprintf("/api/v1/live/channels/%d/art?start=%d", news, start)
	r := f.do("GET", "/api/v1/live/channels", f.adminTok, nil)
	g := f.do("GET", "/api/v1/live/guide", f.adminTok, nil)
	if !strings.Contains(string(r.body), `"has_art":true`) {
		t.Errorf("channels: %s", r.body)
	}
	if strings.Contains(string(r.body)+string(g.body), liveArtPath) || strings.Contains(string(r.body)+string(g.body), liveArtHost) {
		t.Errorf("the artwork's link reached a client: %s %s", r.body, g.body)
	}
	r = f.do("GET", art, f.adminTok, nil)
	if r.code != 200 || r.hdr.Get("Content-Type") != "image/jpeg" || !strings.HasSuffix(string(r.body), "bulletin") {
		t.Fatalf("art: %d %q %q", r.code, r.hdr.Get("Content-Type"), r.body)
	}
	if r.hdr.Get("X-Content-Type-Options") != "nosniff" {
		t.Errorf("art without nosniff: %v", r.hdr)
	}
	for path, want := range map[string]int{
		fmt.Sprintf("/api/v1/live/channels/%d/art", news):                   400,
		fmt.Sprintf("/api/v1/live/channels/%d/art?start=x", news):           400,
		fmt.Sprintf("/api/v1/live/channels/%d/art?start=%d", news, start+1): 404,
	} {
		if r := f.do("GET", path, f.adminTok, nil); r.code != want {
			t.Errorf("%s: %d, want %d", path, r.code, want)
		}
	}
	// The friend has no IPTV grant.
	if r := f.do("GET", art, f.friendTok, nil); r.code != 404 {
		t.Errorf("art without the grant: %d", r.code)
	}
}
