package live

// Watching live (step 3): one ffmpeg per channel pulls its stream and writes
// a sliding HLS playlist of fragmented MP4 segments, video copied and audio
// converted to AAC, the same shape as the server's other HLS streams. Every
// viewer of a channel shares that one pull, so a provider that allows two
// connections serves the whole household two channels, not two viewers. A
// pull nobody has asked anything of for Idle is stopped and its files
// deleted. Stream URLs never leave the server: clients only see VCRX's own
// playlist and segments.

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

// ErrBusy is every stream slot in use: the source's max_streams, or the
// server's.
var ErrBusy = errors.New("all live streams are in use")

// ErrNoStream is a run that was never started, has ended, or was replaced.
var ErrNoStream = errors.New("no such live stream")

// ErrSmallBusy means the server already converts as many channels to
// split-screen size as it may (MaxSmall); a full-size stream may still be free.
var ErrSmallBusy = errors.New("every split-screen conversion is in use")

// ErrRefusedAddress is a stream whose host is not a public address while its
// playlist came from the internet.
var ErrRefusedAddress = errors.New("the stream's address is not a public one")

const (
	liveSegmentSeconds = 4
	liveListSize       = 8
	livePlaylist       = "index.m3u8"
	// A player starts a live playlist three target durations from its end.
	liveMinSegments = 3
)

var liveSegment = regexp.MustCompile(`^(init\.mp4|seg[0-9]{5,9}\.m4s)$`)

// Streams runs the live pulls.
type Streams struct {
	FFmpeg string
	Root   string
	Log    *slog.Logger
	// Idle stops a pull nobody has asked anything of for this long.
	Idle time.Duration
	// Ready is how long a playlist request waits for the first segments.
	Ready time.Duration
	// MaxStreams caps pulls across all sources; 0 is no cap.
	MaxStreams int
	// SegmentSeconds is the segment length, 4 by default (tests use 1).
	SegmentSeconds int
	// Resolve looks up a stream's host, for the address check. Nil uses DNS.
	Resolve func(ctx context.Context, host string) ([]netip.Addr, error)
	// Shrink lets a viewer ask for a channel at split-screen size (WatchRequest.Small):
	// video converted to 960x540 at 30 fps. It needs libx264, so main sets it only
	// when video transcoding is on; without it a Small request gets the full stream.
	Shrink bool
	// MaxSmall caps split-screen pulls: each is a video conversion, and they run
	// beside the converted streams max_transcodes counts. 0 is no cap.
	MaxSmall int

	mu     sync.Mutex
	jobs   map[jobKey]*watchJob
	closed bool
}

// jobKey is one pull: a channel at full size, or shrunk for split screen. The
// two are separate pulls, each a stream from the provider.
type jobKey struct {
	channel int64
	small   bool
}

type watchJob struct {
	channel, source int64
	small           bool
	run, dir        string
	cancel          context.CancelFunc
	done            chan struct{}
	err             error
	stderr          strings.Builder
	// viewers is each viewer's last request, by session; guarded by
	// Streams.mu. A pull with none left stops.
	viewers map[string]time.Time
}

// WatchRequest is one viewer asking for a channel.
type WatchRequest struct {
	Channel int64
	Source  int64
	// SourceMax is the source's max_streams; 0 is no cap.
	SourceMax int
	URL       string
	// Playlist is where the channel's playlist comes from. A file the admin
	// wrote, or a playlist served from the LAN, may name streams on the LAN;
	// one from the internet may name only public addresses.
	Playlist string
	// Viewer is who asks, one per signed-in device: the pull stops when the
	// last viewer leaves or stops asking.
	Viewer string
	// Small asks for the channel at split-screen size: a TV's second picture,
	// which its one full-size video decoder cannot play beside a first in 1080p.
	Small bool
}

// Watch joins the channel's pull, starting one if none is running, and
// returns its run id.
func (s *Streams) Watch(ctx context.Context, w WatchRequest) (string, error) {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return "", errors.New("the server is shutting down")
	}
	key := jobKey{channel: w.Channel, small: w.Small && s.Shrink}
	if j := s.jobs[key]; j != nil && !isDone(j) {
		j.viewers[w.Viewer] = time.Now()
		s.mu.Unlock()
		return j.run, nil
	}
	s.mu.Unlock()
	if err := s.overLimit(w); err != nil {
		return "", err
	}
	if err := s.checkAddress(ctx, w.URL, s.lanPlaylist(ctx, w.Playlist)); err != nil {
		return "", err
	}

	b := make([]byte, 8)
	_, _ = rand.Read(b)
	j := &watchJob{channel: w.Channel, source: w.Source, small: key.small, run: hex.EncodeToString(b), done: make(chan struct{}),
		viewers: map[string]time.Time{w.Viewer: time.Now()}}
	j.dir = filepath.Join(s.Root, fmt.Sprintf("ch%d-%s", w.Channel, j.run))
	if err := os.MkdirAll(j.dir, 0o700); err != nil {
		return "", fmt.Errorf("live stream directory: %w", err)
	}
	jctx, cancel := context.WithCancel(context.Background())
	seconds := s.SegmentSeconds
	if seconds <= 0 {
		seconds = liveSegmentSeconds
	}
	cmd := exec.CommandContext(jctx, s.FFmpeg, liveArgs(w.URL, j.dir, seconds, key.small)...) //nolint:gosec // the URL is an argument, never a shell
	cmd.Stderr = &limitedWriter{w: &j.stderr, n: 2000}
	if err := cmd.Start(); err != nil {
		cancel()
		_ = os.RemoveAll(j.dir)
		return "", fmt.Errorf("start ffmpeg: %w", err)
	}
	j.cancel = cancel
	started := time.Now()
	go func() {
		err := cmd.Wait()
		if jctx.Err() == nil && err != nil {
			// stderr can quote the stream URL, which a provider's carries its
			// account in: the log keeps each link's host only.
			j.err = fmt.Errorf("ffmpeg after %s: %w", time.Since(started).Round(time.Second), err)
			s.log().Warn("live stream ended", "channel", w.Channel, "small", j.small, "err", err, "ffmpeg", scrubLinks(strings.TrimSpace(j.stderr.String())))
		}
		close(j.done)
	}()

	s.mu.Lock()
	if s.jobs == nil {
		s.jobs = map[jobKey]*watchJob{}
	}
	prev := s.jobs[key]
	if prev != nil && !isDone(prev) {
		// Two viewers raced to start the same channel: keep the first pull.
		prev.viewers[w.Viewer] = time.Now()
		s.mu.Unlock()
		s.finish(j)
		return prev.run, nil
	}
	if err := s.overLimitLocked(w); err != nil {
		// Another channel took the last slot while this one started.
		s.mu.Unlock()
		s.finish(j)
		return "", err
	}
	s.jobs[key] = j
	s.mu.Unlock()
	if prev != nil {
		s.finish(prev)
	}
	return j.run, nil
}

func (s *Streams) overLimit(w WatchRequest) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.overLimitLocked(w)
}

// overLimitLocked counts the running pulls (all, from w's source, and small
// ones when w is small) against the caps. s.mu must be held.
func (s *Streams) overLimitLocked(w WatchRequest) error {
	total, fromSource, small := 0, 0, 0
	for _, j := range s.jobs {
		if isDone(j) {
			continue
		}
		total++
		if j.source == w.Source {
			fromSource++
		}
		if j.small {
			small++
		}
	}
	if (s.MaxStreams > 0 && total >= s.MaxStreams) || (w.SourceMax > 0 && fromSource >= w.SourceMax) {
		return ErrBusy
	}
	if w.Small && s.Shrink && s.MaxSmall > 0 && small >= s.MaxSmall {
		return ErrSmallBusy
	}
	return nil
}

// lanPlaylist reports whether a playlist location is the admin's own file or
// is served from a private address, so its streams may be on the LAN too.
func (s *Streams) lanPlaylist(ctx context.Context, loc string) bool {
	if !strings.HasPrefix(loc, "http://") && !strings.HasPrefix(loc, "https://") {
		return true
	}
	u, err := url.Parse(loc)
	if err != nil {
		return false
	}
	addrs, err := s.resolve(ctx, u.Hostname())
	if err != nil || len(addrs) == 0 {
		return false
	}
	for _, a := range addrs {
		if !lanAddr(a) {
			return false
		}
	}
	return true
}

// lanAddr is an address on a home network: private, loopback, link-local or
// carrier-grade NAT (Tailscale). A playlist from one may name LAN streams.
// This is asked positively, never as "not public": the public test refuses
// more than it calls LAN (translation and special ranges), and those are not
// the admin's network.
func lanAddr(a netip.Addr) bool {
	a = a.Unmap()
	return a.IsPrivate() || a.IsLoopback() || a.IsLinkLocalUnicast() || cgnatRange.Contains(a)
}

var cgnatRange = netip.MustParsePrefix("100.64.0.0/10")

func (s *Streams) resolve(ctx context.Context, host string) ([]netip.Addr, error) {
	if a, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{a}, nil
	}
	if s.Resolve != nil {
		return s.Resolve(ctx, host)
	}
	return net.DefaultResolver.LookupNetIP(ctx, "ip", host)
}

// liveArgs pulls url, copies its first video stream and converts its first
// audio stream to stereo AAC, and writes a sliding playlist of eight fMP4
// segments, seconds long each, deleting older ones. Only network protocols
// are allowed, so a stream (or an HLS playlist it points to) cannot make
// ffmpeg read a file. small converts the video to split-screen size instead
// of copying it (smallVideo).
func liveArgs(url, dir string, seconds int, small bool) []string {
	video := []string{"-c:v", "copy"}
	if small {
		video = smallVideo(seconds)
	}
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin",
		"-protocol_whitelist", "http,https,tcp,tls,crypto",
		"-user_agent", "VCRX",
		"-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5", "-rw_timeout", "15000000",
		"-i", url,
		"-map", "0:v:0?", "-map", "0:a:0?"}
	args = append(args, video...)
	return append(args, "-c:a", "aac", "-ac", "2", "-b:a", "160k",
		"-f", "hls", "-hls_time", fmt.Sprint(seconds), "-hls_list_size", fmt.Sprint(liveListSize),
		"-hls_flags", "delete_segments+temp_file+independent_segments+omit_endlist",
		"-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4",
		"-hls_segment_filename", filepath.Join(dir, "seg%05d.m4s"), "-start_number", "0",
		filepath.Join(dir, livePlaylist))
}

// Split-screen size: half a 1920x1080 screen, at most 30 fps, which a TV
// decodes beside a full-size 1080p stream (a TCL G08 cannot decode two 1080p
// H.264 streams at once: its first decoder fails when the second starts).
const (
	smallHeight = 540
	smallFPS    = 30
)

// smallVideo converts the video to H.264 at split-screen size, quickly. Local
// broadcasts come 1080i, so interlaced frames are deinterlaced before the
// scale (yadif leaves progressive ones alone); -fpsmax caps 59.94 at 30
// without a fixed rate stuttering a 29.97 source; a keyframe opens each
// segment so it starts cleanly, as remux's transcode does.
func smallVideo(seconds int) []string {
	return []string{"-vf", fmt.Sprintf("yadif=deint=interlaced,scale=-2:%d", smallHeight),
		"-fpsmax", fmt.Sprint(smallFPS),
		"-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-crf", "23",
		"-profile:v", "main", "-pix_fmt", "yuv420p",
		"-force_key_frames", fmt.Sprintf("expr:gte(t,n_forced*%d)", seconds), "-sc_threshold", "0"}
}

// checkAddress refuses a stream that is not http(s), or whose host resolves
// to anything but public addresses when its playlist came from the internet.
// ffmpeg resolves the host again itself, so a host that changes its answer
// in between is not caught; the protocol whitelist still keeps it to HTTP.
func (s *Streams) checkAddress(ctx context.Context, raw string, allowPrivate bool) error {
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" {
		return ErrRefusedAddress
	}
	if allowPrivate {
		return nil
	}
	addrs, err := s.resolve(ctx, u.Hostname())
	if err != nil || len(addrs) == 0 {
		return fmt.Errorf("look up the stream's host: %w", err)
	}
	for _, a := range addrs {
		if !publicAddr(a) {
			return ErrRefusedAddress
		}
	}
	return nil
}

func publicAddr(a netip.Addr) bool { return podcasts.CheckIP(a) == nil }

// lookup finds a channel's running pull by run id and counts the request as
// the viewer's.
func (s *Streams) lookup(channel int64, run, viewer string) (*watchJob, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, j := s.byRun(channel, run)
	if j == nil {
		return nil, ErrNoStream
	}
	j.viewers[viewer] = time.Now()
	return j, nil
}

// Leave takes a viewer off a pull, and stops the pull if nobody is left.
// Only the viewer's own place is taken: everyone else keeps watching.
func (s *Streams) Leave(channel int64, run, viewer string) error {
	s.mu.Lock()
	key, j := s.byRun(channel, run)
	if j == nil {
		s.mu.Unlock()
		return ErrNoStream
	}
	delete(j.viewers, viewer)
	last := len(j.viewers) == 0
	if last {
		delete(s.jobs, key)
	}
	s.mu.Unlock()
	if last {
		s.finish(j)
	}
	return nil
}

// Playlist returns the channel's live playlist once it lists three segments,
// waiting up to Ready for ffmpeg to write them.
func (s *Streams) Playlist(ctx context.Context, channel int64, run, viewer string) ([]byte, error) {
	return s.waitPlaylist(ctx, channel, run, viewer, liveMinSegments)
}

// waitPlaylist returns the playlist once it lists min segments.
func (s *Streams) waitPlaylist(ctx context.Context, channel int64, run, viewer string, min int) ([]byte, error) {
	j, err := s.lookup(channel, run, viewer)
	if err != nil {
		return nil, err
	}
	ready := s.Ready
	if ready <= 0 {
		ready = 20 * time.Second
	}
	deadline := time.Now().Add(ready)
	for {
		b, err := os.ReadFile(filepath.Join(j.dir, livePlaylist))
		if err == nil && strings.Count(string(b), "#EXTINF") >= min {
			return b, nil
		}
		select {
		case <-j.done:
			if b, err := os.ReadFile(filepath.Join(j.dir, livePlaylist)); err == nil && strings.Contains(string(b), "#EXTINF") {
				return b, nil
			}
			if j.err != nil {
				return nil, j.err
			}
			return nil, ErrNoStream
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(100 * time.Millisecond):
		}
		if time.Now().After(deadline) {
			return nil, fmt.Errorf("no segment after %s", ready)
		}
	}
}

// Segment returns the path of one of the pull's files by a name its playlist
// uses; any other name is ErrNoStream, so a request never reaches another file.
func (s *Streams) Segment(channel int64, run, viewer, name string) (string, error) {
	if !liveSegment.MatchString(name) {
		return "", ErrNoStream
	}
	j, err := s.lookup(channel, run, viewer)
	if err != nil {
		return "", err
	}
	return filepath.Join(j.dir, name), nil
}

// byRun is the channel's pull with this run id, at either size; s.mu must be held.
func (s *Streams) byRun(channel int64, run string) (jobKey, *watchJob) {
	for _, small := range []bool{false, true} {
		key := jobKey{channel: channel, small: small}
		if j := s.jobs[key]; j != nil && j.run == run {
			return key, j
		}
	}
	return jobKey{}, nil
}

// IsSmall reports whether a run is a split-screen conversion.
func (s *Streams) IsSmall(channel int64, run string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	key, j := s.byRun(channel, run)
	return j != nil && key.small
}

// Stop ends a channel's pulls, both sizes, for a channel turned off or a grant revoked.
func (s *Streams) Stop(channel int64) {
	s.mu.Lock()
	var stop []*watchJob
	for _, small := range []bool{false, true} {
		key := jobKey{channel: channel, small: small}
		if j := s.jobs[key]; j != nil {
			stop = append(stop, j)
			delete(s.jobs, key)
		}
	}
	s.mu.Unlock()
	for _, j := range stop {
		s.finish(j)
	}
}

// Running is how many pulls are running, for the admin and for tests.
func (s *Streams) Running() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := 0
	for _, j := range s.jobs {
		if !isDone(j) {
			n++
		}
	}
	return n
}

// Run stops idle and ended pulls every few seconds until ctx ends, then
// stops them all. It first removes what a previous process left in Root.
func (s *Streams) Run(ctx context.Context) {
	if entries, err := os.ReadDir(s.Root); err == nil {
		for _, e := range entries {
			if strings.HasPrefix(e.Name(), "ch") && e.IsDir() {
				_ = os.RemoveAll(filepath.Join(s.Root, e.Name()))
			}
		}
	}
	t := time.NewTicker(5 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			s.Close()
			return
		case <-t.C:
			s.sweep()
		}
	}
}

func (s *Streams) sweep() {
	idle := s.Idle
	if idle <= 0 {
		idle = time.Minute
	}
	s.mu.Lock()
	var stale []*watchJob
	for ch, j := range s.jobs {
		// A viewer whose player stopped asking (the TV lost power) leaves.
		for v, seen := range j.viewers {
			if time.Since(seen) > idle {
				delete(j.viewers, v)
			}
		}
		if isDone(j) || len(j.viewers) == 0 {
			delete(s.jobs, ch)
			stale = append(stale, j)
		}
	}
	s.mu.Unlock()
	for _, j := range stale {
		s.finish(j)
	}
}

// Close stops every pull and refuses new ones.
func (s *Streams) Close() {
	s.mu.Lock()
	s.closed = true
	jobs := s.jobs
	s.jobs = nil
	s.mu.Unlock()
	for _, j := range jobs {
		s.finish(j)
	}
}

func (s *Streams) finish(j *watchJob) {
	j.cancel()
	select {
	case <-j.done:
	case <-time.After(10 * time.Second):
		s.log().Warn("ffmpeg did not exit after being stopped", "channel", j.channel)
	}
	_ = os.RemoveAll(j.dir)
}

func (s *Streams) log() *slog.Logger {
	if s.Log != nil {
		return s.Log
	}
	return slog.Default()
}

func isDone(j *watchJob) bool {
	select {
	case <-j.done:
		return true
	default:
		return false
	}
}

// limitedWriter keeps the first n bytes written to it.
type limitedWriter struct {
	w *strings.Builder
	n int
}

func (l *limitedWriter) Write(p []byte) (int, error) {
	if room := l.n - l.w.Len(); room > 0 {
		if len(p) > room {
			l.w.Write(p[:room])
		} else {
			l.w.Write(p)
		}
	}
	return len(p), nil
}
