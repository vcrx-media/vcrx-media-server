package remux

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

// box is the white rectangle a test subtitle draws, on its canvas.
type box struct{ x, y, w, h int }

// hdBox sits low in the middle of a 1080p canvas, as dialogue does.
var hdBox = box{760, 900, 400, 100}

// writeSup writes a PGS (.sup) file that shows a white box during each cue,
// given as start and end seconds. ffmpeg cannot encode PGS, so the segments
// are written by hand: composition, window, palette, object (run-length
// encoded), end; then a composition with no object to clear it.
func writeSup(t *testing.T, path string, cw, ch int, b box, cues ...[2]float64) {
	t.Helper()
	var out []byte
	u16 := func(v ...int) []byte {
		var p []byte
		for _, x := range v {
			p = binary.BigEndian.AppendUint16(p, uint16(x))
		}
		return p
	}
	seg := func(at float64, kind byte, data ...[]byte) {
		d := slices.Concat(data...)
		out = append(out, 'P', 'G')
		out = binary.BigEndian.AppendUint32(out, uint32(at*90000))
		out = binary.BigEndian.AppendUint32(out, 0)
		out = append(out, kind)
		out = append(out, u16(len(d))...)
		out = append(out, d...)
	}
	// One line is a run of b.w pixels of colour 1, then end of line.
	line := []byte{0, 0xC0 | byte(b.w>>8), byte(b.w), 1, 0, 0}
	rle := bytes.Repeat(line, b.h)
	size := len(rle) + 4
	window := slices.Concat([]byte{1, 0}, u16(b.x, b.y, b.w, b.h))
	for n, c := range cues {
		seg(c[0], 0x16, u16(cw, ch), []byte{0x10}, u16(2*n), []byte{0x80, 0, 0, 1}, u16(0), []byte{0, 0}, u16(b.x, b.y))
		seg(c[0], 0x17, window)
		seg(c[0], 0x14, []byte{0, 0, 1, 235, 128, 128, 255})
		seg(c[0], 0x15, u16(0), []byte{0, 0xC0, byte(size >> 16), byte(size >> 8), byte(size)}, u16(b.w, b.h), rle)
		seg(c[0], 0x80)
		seg(c[1], 0x16, u16(cw, ch), []byte{0x10}, u16(2*n+1), []byte{0, 0, 0, 0})
		seg(c[1], 0x17, window)
		seg(c[1], 0x80)
	}
	if err := os.WriteFile(path, out, 0o600); err != nil {
		t.Fatal(err)
	}
}

// storedInOrder makes a muxer hold every packet until it can place it by its
// time. Otherwise it gives up after 10 s of waiting for a sparse subtitle, and
// on a busy machine stores a cue that far after its picture.
var storedInOrder = []string{"-max_interleave_delta", "0"}

// ffrun runs ffmpeg; the last argument is the output.
func ffrun(t *testing.T, ff string, args ...string) {
	t.Helper()
	last := len(args) - 1
	args = append(append(append([]string{}, args[:last]...), storedInOrder...), args[last])
	if msg, err := exec.Command(ff, append([]string{"-nostdin", "-loglevel", "error", "-y"}, args...)...).CombinedOutput(); err != nil {
		t.Fatalf("ffmpeg %v: %v %s", args, err, msg)
	}
}

// blackVideo writes a black 24 fps video with AC-3 audio, so only a subtitle
// can light a pixel. The subtitle file sup, when given, goes in as stream 2.
func blackVideo(t *testing.T, ff, size string, secs int, sup string) string {
	t.Helper()
	out := filepath.Join(t.TempDir(), "in.mkv")
	d := strconv.Itoa(secs)
	args := []string{"-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=" + size + ":r=24:d=" + d,
		"-f", "lavfi", "-i", "sine=duration=" + d}
	maps := []string{"-map", "0", "-map", "1"}
	if sup != "" {
		args = append(args, "-i", sup)
		maps = append(maps, "-map", "2")
	}
	args = append(append(args, maps...), "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-pix_fmt", "yuv420p",
		"-c:a", "ac3", "-c:s", "copy", "-copyts")
	args = append(append(args, storedInOrder...), out)
	if msg, err := exec.Command(ff, args...).CombinedOutput(); err != nil {
		t.Skipf("cannot build fixture (needs libx264 and ac3): %v %s", err, msg)
	}
	return out
}

// lit decodes a converted video and reports, for every frame, whether the
// pixel at x, y is white.
func lit(t *testing.T, ff, file string, x, y int) []bool {
	t.Helper()
	out, err := exec.Command(ff, "-nostdin", "-loglevel", "error", "-i", file, "-map", "0:v:0",
		"-vf", fmt.Sprintf("format=gray,crop=2:2:%d:%d", x, y), "-fps_mode", "passthrough", "-f", "rawvideo", "-pix_fmt", "gray", "pipe:1").Output()
	if err != nil {
		t.Fatalf("decode %s: %v", file, err)
	}
	frames := make([]bool, len(out)/4)
	for i := range frames {
		frames[i] = out[i*4] > 240
	}
	return frames
}

// shown checks that the pixel is white during the cues (in seconds of the
// output) and black outside them, a third of a second either side.
func shown(t *testing.T, frames []bool, cues ...[2]float64) {
	t.Helper()
	const margin = 0.34
	if len(frames) == 0 {
		t.Fatal("no video frames")
	}
	var wrong []string
	for i, on := range frames {
		at, want, edge := float64(i)/24, false, false
		for _, c := range cues {
			// A cue already on screen at a seek point starts with the
			// stream: there is no edge at 0.
			edge = edge || (c[0] > 0 && math.Abs(at-c[0]) < margin) || math.Abs(at-c[1]) < margin
			want = want || (at >= c[0] && at < c[1])
		}
		if !edge && on != want {
			wrong = append(wrong, fmt.Sprintf("%.2f s lit=%v", at, on))
		}
	}
	if len(wrong) > 0 {
		t.Errorf("want cues %v; %d frames wrong, such as %v", cues, len(wrong), wrong[:min(len(wrong), 6)])
	}
}

// burned converts o with the subtitle drawn in, as fragmented MP4 or as HLS,
// and returns a file that plays the result.
func burned(t *testing.T, s *Service, o Options, hls bool) string {
	t.Helper()
	ctx := context.Background()
	if err := s.InspectSubtitle(ctx, o); err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	if hls {
		if msg, err := exec.Command(s.FFmpeg, s.hlsArgs(o, dir)...).CombinedOutput(); err != nil {
			t.Fatalf("hls: %v %s", err, msg)
		}
		return filepath.Join(dir, HLSPlaylist)
	}
	var buf bytes.Buffer
	if err := s.Stream(ctx, &buf, o); err != nil {
		t.Fatal(err)
	}
	out := filepath.Join(dir, "out.mp4")
	if err := os.WriteFile(out, buf.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	return out
}

func burnOptions(path string, sub Subtitle, w, h int, startMs int64) Options {
	return Options{Path: path, StartMs: startMs, AudioIndex: 1, TranscodeAudio: true,
		Video: &Video{SrcWidth: w, SrcHeight: h, FPS: 24, Subtitle: &sub}}
}

// writeIdx turns a VobSub track into the .idx and .sub pair that sits beside
// a film, and returns the .idx.
func writeIdx(t *testing.T, ff, fp, mkv string) string {
	t.Helper()
	dir := t.TempDir()
	sub, idx := filepath.Join(dir, "film.sub"), filepath.Join(dir, "film.idx")
	ffrun(t, ff, "-i", mkv, "-map", "0:2", "-c", "copy", "-copyts", "-f", "vob", sub)
	out, err := exec.Command(fp, "-v", "error", "-show_entries", "packet=pts_time,pos", "-of", "csv=p=0", sub).Output()
	if err != nil {
		t.Fatal(err)
	}
	text := "# VobSub index file, v7 (do not modify this line!)\nsize: 720x480\n" +
		"palette: 000000, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff, ffffff\n" +
		"id: en, index: 0\n"
	seen := map[int64]bool{}
	for _, line := range strings.Fields(string(out)) {
		f := strings.Split(line, ",")
		at, err1 := strconv.ParseFloat(f[0], 64)
		pos, err2 := strconv.ParseInt(f[1], 10, 64)
		if err1 != nil || err2 != nil || seen[pos/2048] {
			continue
		}
		seen[pos/2048] = true
		ms := int(math.Round(at * 1000))
		text += fmt.Sprintf("timestamp: %02d:%02d:%02d:%03d, filepos: %09x\n", ms/3600000, ms/60000%60, ms/1000%60, ms%1000, pos/2048*2048)
	}
	if err := os.WriteFile(idx, []byte(text), 0o600); err != nil {
		t.Fatal(err)
	}
	return idx
}

// A picture subtitle is shown at the right time and place, gone afterwards,
// and right after a seek, including a cue that began before the seek point.
func TestPictureSubtitleBurnedIn(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	needX264(t, s)
	cues := [][2]float64{{4, 12}, {20, 23}}

	sup := filepath.Join(t.TempDir(), "in.sup")
	writeSup(t, sup, 1920, 1080, hdBox, cues...)
	pgs := blackVideo(t, ff, "320x180", 30, sup)

	// VobSub, made from a PGS track on a DVD's canvas.
	dvdSup := filepath.Join(t.TempDir(), "dvd.sup")
	writeSup(t, dvdSup, 720, 480, box{260, 400, 200, 40}, cues...)
	tmp := filepath.Join(t.TempDir(), "vob.mkv")
	ffrun(t, ff, "-fix_sub_duration", "-i", blackVideo(t, ff, "320x180", 30, dvdSup), "-map", "0", "-c", "copy",
		"-c:s", "dvdsub", "-s:s", "720x480", "-copyts", tmp)
	vob := filepath.Join(t.TempDir(), "vob.mkv")
	ffrun(t, ff, "-i", tmp, "-map", "0", "-c", "copy", "-copyts", vob) // puts the cues back in order

	// The pixel is in the middle of the box, as each canvas maps to 320x180.
	// The .sub is named to ffmpeg, so it is the one found whatever it is called.
	idx := writeIdx(t, ff, fp, vob)
	named := filepath.Join(filepath.Dir(idx), "named.bin")
	if err := os.Rename(strings.TrimSuffix(idx, ".idx")+".sub", named); err != nil {
		t.Fatal(err)
	}
	cases := []struct {
		name, path string
		sub        Subtitle
		x, y       int
	}{
		{"PGS in the file", pgs, Subtitle{Codec: pgsCodec, Index: 2}, 160, 158},
		{"PGS sidecar", pgs, Subtitle{Codec: pgsCodec, Sidecar: sup}, 160, 158},
		{"VobSub in the file", vob, Subtitle{Codec: "dvd_subtitle", Index: 2}, 160, 156},
		{"VobSub sidecar", vob, Subtitle{Codec: "dvd_subtitle", Sidecar: idx, SubFile: named}, 160, 156},
	}
	seeks := []struct {
		ms   int64
		want [][2]float64
	}{
		{0, cues},
		{8000, [][2]float64{{0, 4}, {12, 15}}}, // the first cue is already on screen
		{16000, [][2]float64{{4, 7}}},
	}
	for _, c := range cases {
		for _, at := range seeks {
			for _, hls := range []bool{false, true} {
				t.Run(fmt.Sprintf("%s from %d ms hls=%v", c.name, at.ms, hls), func(t *testing.T) {
					out := burned(t, s, burnOptions(c.path, c.sub, 320, 180, at.ms), hls)
					shown(t, lit(t, ff, out, c.x, c.y), at.want...)
					if t.Failed() && c.sub.Sidecar == "" {
						order, _ := exec.Command(fp, "-v", "error", "-show_entries", "packet=stream_index,pts_time,duration_time", "-of", "csv=p=0", c.path).Output()
						audio, lines := "", []string{}
						for _, l := range strings.Fields(string(order)) {
							switch p := strings.Split(l, ","); p[0] {
							case "1":
								audio = p[1]
							case "2":
								lines = append(lines, l+" after audio "+audio)
							}
						}
						t.Log("subtitle packets in file order:", lines)
						t.Log("canvas", burnOptions(c.path, c.sub, 320, 180, at.ms).Video.Subtitle.CanvasWidth, s.args(burnOptions(c.path, c.sub, 320, 180, at.ms)))
					}
					for i, on := range lit(t, ff, out, c.x, 40) {
						if on {
							t.Fatalf("frame %d is lit outside the box", i)
						}
					}
				})
			}
		}
	}
}

// A transport or program stream lets its times jump, and ffmpeg moves one of
// over 10 s unless told not to: after a seek past the lead, the subtitle still
// comes on time. So does a cue that began most of the lead before the seek.
func TestPictureSubtitleAfterASeekInAStream(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	needX264(t, s)
	cues := [][2]float64{{4, 6}, {40, 50}, {70, 72}}
	sup := filepath.Join(t.TempDir(), "in.sup")
	writeSup(t, sup, 1920, 1080, hdBox, cues...)
	mkv := blackVideo(t, ff, "320x180", 80, sup)
	dvdSup := filepath.Join(t.TempDir(), "dvd.sup")
	writeSup(t, dvdSup, 720, 480, box{260, 400, 200, 40}, cues...)
	dvd := filepath.Join(t.TempDir(), "dvd.mkv")
	ffrun(t, ff, "-fix_sub_duration", "-i", blackVideo(t, ff, "320x180", 80, dvdSup), "-map", "0", "-c", "copy",
		"-c:s", "dvdsub", "-s:s", "720x480", "-copyts", dvd)

	dir := t.TempDir()
	ts, m2ts, vob := filepath.Join(dir, "dvb.ts"), filepath.Join(dir, "pgs.m2ts"), filepath.Join(dir, "dvd.vob")
	ffrun(t, ff, "-fix_sub_duration", "-i", mkv, "-map", "0", "-c", "copy", "-c:s", "dvbsub", "-s:s", "1920x1080", "-copyts", "-f", "mpegts", ts)
	ffrun(t, ff, "-i", mkv, "-map", "0", "-c", "copy", "-copyts", "-mpegts_m2ts_mode", "1", "-f", "mpegts", m2ts)
	// A .vob states no size for its subtitle: the DVD picture is assumed.
	ffrun(t, ff, "-i", dvd, "-map", "0", "-c:v", "mpeg2video", "-g", "48", "-c:a", "ac3", "-c:s", "copy", "-f", "vob", vob)

	idx := writeIdx(t, ff, fp, dvd)
	longSup := filepath.Join(t.TempDir(), "long.sup")
	writeSup(t, longSup, 1920, 1080, hdBox, [2]float64{40, 60}, [2]float64{70, 72})
	long := blackVideo(t, ff, "320x180", 80, longSup)

	seek := [][2]float64{{0, 8}, {28, 30}}
	for _, c := range []struct {
		name, path, codec string
		y                 int
		ms                int64
		want              [][2]float64
		sidecar           string
	}{
		{"DVB in .ts", ts, "dvb_subtitle", 158, 42000, seek, ""},
		{"PGS in .m2ts", m2ts, pgsCodec, 158, 42000, seek, ""},
		{"DVD in .vob", vob, "dvd_subtitle", 157, 42000, seek, ""},
		{"a cue 18 s old", long, pgsCodec, 158, 58000, [][2]float64{{0, 2}, {12, 14}}, ""},
		{"VobSub sidecar", mkv, "dvd_subtitle", 157, 42000, seek, idx},
	} {
		for _, hls := range []bool{false, true} {
			t.Run(fmt.Sprintf("%s from %d ms hls=%v", c.name, c.ms, hls), func(t *testing.T) {
				if c.sidecar == "" && !strings.Contains(probe(t, fp, c.path, "stream=codec_name"), c.codec) {
					t.Skipf("this ffmpeg cannot write %s", c.name)
				}
				if c.codec == "dvb_subtitle" && !drawsDVB(t, ff, c.path) {
					t.Skip("this ffmpeg does not draw the DVB track it wrote, with or without a seek")
				}
				out := burned(t, s, burnOptions(c.path, Subtitle{Codec: c.codec, Index: 2, Sidecar: c.sidecar}, 320, 180, c.ms), hls)
				shown(t, lit(t, ff, out, 160, c.y), c.want...)
			})
		}
	}
}

// drawsDVB is the control for the DVB fixture, with nothing of the server's in
// it: ffmpeg overlays the track from the start of the file, and the first cue
// must light. ffmpeg 7.1 (the image's) draws nothing from a DVB track that
// ffmpeg itself wrote.
func drawsDVB(t *testing.T, ff, ts string) bool {
	t.Helper()
	out := filepath.Join(t.TempDir(), "plain.mp4")
	ffrun(t, ff, "-canvas_size", "1920x1080", "-i", ts, "-filter_complex", "[0:2]scale=320:180[s];[0:v:0][s]overlay=eof_action=pass[v]",
		"-map", "[v]", "-t", "8", "-c:v", "libx264", "-preset", "ultrafast", out)
	return slices.Contains(lit(t, ff, out, 160, 158), true)
}

// What was found is kept for the file as it was: a replaced one is looked at
// again, and so, after a while, is one that no size was found for.
func TestInspectSubtitleLooksAgain(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	sup := filepath.Join(t.TempDir(), "in.sup")
	canvas := func() int {
		t.Helper()
		o := burnOptions("film.mkv", Subtitle{Codec: pgsCodec, Sidecar: sup}, 320, 180, 0)
		if err := s.InspectSubtitle(context.Background(), o); err != nil {
			t.Fatal(err)
		}
		return o.Video.Subtitle.CanvasWidth
	}
	write := func(width int, modified time.Time, cues ...[2]float64) {
		t.Helper()
		writeSup(t, sup, width, 720, hdBox, cues...)
		if err := os.Chtimes(sup, modified, modified); err != nil {
			t.Fatal(err)
		}
	}
	at := time.Now().Add(-time.Hour)
	write(1280, at, [2]float64{1, 2})
	if w := canvas(); w != 1280 {
		t.Fatalf("canvas %d", w)
	}
	write(1440, at.Add(time.Second), [2]float64{1, 2}) // same size, later
	if w := canvas(); w != 1440 {
		t.Errorf("after the time changed: canvas %d", w)
	}
	write(1600, at.Add(time.Second), [2]float64{1, 2}, [2]float64{3, 4}) // same time, longer
	if w := canvas(); w != 1600 {
		t.Errorf("after the size changed: canvas %d", w)
	}

	// A track inside a file that gives no size, as one not yet readable.
	film := filepath.Join(t.TempDir(), "film.mkv")
	if err := os.WriteFile(film, []byte("not yet"), 0o600); err != nil {
		t.Fatal(err)
	}
	o := burnOptions(film, Subtitle{Codec: pgsCodec, Index: 2}, 320, 180, 0)
	if err := s.InspectSubtitle(context.Background(), o); err != nil {
		t.Fatal(err)
	}
	if len(s.facts) == 0 {
		t.Fatal("nothing kept")
	}
	for key, f := range s.facts {
		if !strings.HasPrefix(key, film+"\x00") {
			if strings.HasPrefix(key, sup+"\x00") && !f.until.IsZero() {
				t.Errorf("a size that was found is not kept for good: %v", f.until)
			}
			continue
		}
		if f.until.IsZero() || time.Until(f.until) > unsureFor {
			t.Errorf("no size found, kept until %v", f.until)
		}
		f.until = time.Now().Add(-time.Second)
		s.facts[key] = f
		if _, ok := s.knownFacts(key); ok {
			t.Error("still known after its time")
		}
	}
}

// A run that failed (a file caught mid-copy, a share that went away) says
// nothing about the track, so it is soon asked again. A run that worked and
// found no size, or ran out of time, is not.
func TestAFailedLookAtASubtitleIsSoonForgotten(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("needs /bin/sh")
	}
	tool := func(script string) string {
		t.Helper()
		path := filepath.Join(t.TempDir(), "tool")
		if err := os.WriteFile(path, []byte("#!/bin/sh\n"+script+"\n"), 0o755); err != nil { //nolint:gosec // a script to run
			t.Fatal(err)
		}
		return path
	}
	for _, c := range []struct {
		name, codec, script string
		keep                time.Duration
	}{
		{"PGS, failed", pgsCodec, "exit 1", failedFor},
		{"PGS, failed after some output", pgsCodec, "printf PG; exit 1", failedFor},
		{"PGS, no size", pgsCodec, "exit 0", unsureFor},
		{"PGS, out of time", pgsCodec, "exec sleep 30", unsureFor},
		{"VobSub, failed", "dvd_subtitle", "exit 1", failedFor},
		{"VobSub, no size", "dvd_subtitle", "echo N/A,N/A", unsureFor},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			path := tool(c.script)
			s := New(path, path, 2, nil)
			film := filepath.Join(t.TempDir(), "film.mkv")
			if err := s.InspectSubtitle(context.Background(), burnOptions(film, Subtitle{Codec: c.codec, Index: 2}, 320, 180, 0)); err != nil {
				t.Fatal(err)
			}
			f, ok := s.facts[film+"\x002"]
			if left := time.Until(f.until); !ok || left > c.keep || left < c.keep/2 {
				t.Errorf("kept for %v, want %v", left.Round(time.Second), c.keep)
			}
		})
	}
}

// Reading where a sidecar starts gives up, so a file that does not answer does
// not hold one of the few places for looking.
func TestInspectSubtitleSidecarThatDoesNotAnswer(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		select {
		case <-release:
		case <-r.Context().Done():
		}
	}))
	t.Cleanup(srv.Close)
	t.Cleanup(func() { close(release) }) // runs first
	ctx, cancel := context.WithTimeout(context.Background(), 40*time.Second)
	defer cancel()
	began := time.Now()
	err := s.InspectSubtitle(ctx, burnOptions("film.mkv", Subtitle{Codec: pgsCodec, Sidecar: srv.URL}, 320, 180, 0))
	if took := time.Since(began); err == nil || took > 25*time.Second {
		t.Fatalf("after %v: %v; want an error after about 10 s", took.Round(time.Second), err)
	}
}

// Reading the shape of the video's pixels gives up too.
func TestPixelShapeThatDoesNotAnswer(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		select {
		case <-release:
		case <-r.Context().Done():
		}
	}))
	t.Cleanup(srv.Close)
	t.Cleanup(func() { close(release) }) // runs first
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	began := time.Now()
	_, _, err := s.pixelShape(ctx, srv.URL)
	if took := time.Since(began); err == nil || took > 15*time.Second {
		t.Fatalf("after %v: %v; want an error after about 5 s", took.Round(time.Second), err)
	}
}

// Looking at a track is bounded and remembered, and a size no disc has is not
// taken from it.
func TestInspectSubtitle(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	inspect := func(path string, sub Subtitle, height int) (Subtitle, error) {
		o := burnOptions(path, sub, 320, height, 0)
		err := s.InspectSubtitle(context.Background(), o)
		return *o.Video.Subtitle, err
	}
	sup := filepath.Join(t.TempDir(), "huge.sup")
	writeSup(t, sup, 65535, 720, hdBox, [2]float64{1, 2})
	got, err := inspect("film.mkv", Subtitle{Codec: pgsCodec, Sidecar: sup}, 180)
	if err != nil || got.CanvasWidth != 1920 || got.CanvasHeight != 1080 {
		t.Fatalf("an unlikely canvas: %dx%d %v", got.CanvasWidth, got.CanvasHeight, err)
	}
	a := got.inputArgs("film.mkv", 0)
	if i := slices.Index(a, "-max_pixels"); i < 0 || a[i+1] != strconv.Itoa(4096*2304) || i > slices.Index(a, "-i") {
		t.Errorf("the decoder is not limited: %v", a)
	}
	for _, c := range []struct{ h, wantH int }{{180, 480}, {576, 576}} {
		got, err := inspect("no-such.vob", Subtitle{Codec: "dvd_subtitle", Index: 2}, c.h)
		if err != nil || got.CanvasWidth != 720 || got.CanvasHeight != c.wantH {
			t.Errorf("a DVD subtitle with no size on %d lines: %dx%d %v", c.h, got.CanvasWidth, got.CanvasHeight, err)
		}
	}

	// With every place to look taken, a track not seen before is refused and
	// one already seen needs no ffmpeg.
	for range cap(s.isem) {
		s.isem <- struct{}{}
	}
	if got, err := inspect("film.mkv", Subtitle{Codec: pgsCodec, Sidecar: sup}, 180); err != nil || got.CanvasWidth != 1920 {
		t.Errorf("a track seen before: %+v %v", got, err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	o := burnOptions("other.mkv", Subtitle{Codec: pgsCodec, Index: 2}, 320, 180, 0)
	if err := s.InspectSubtitle(ctx, o); !errors.Is(err, ErrBusy) {
		t.Errorf("with every place taken: %v", err)
	}
}

// A canvas of another shape or size than the video: a 1080p subtitle on a
// video cropped out of it, and on one larger than the canvas.
func TestPictureSubtitleCanvas(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	needX264(t, s)
	sup := filepath.Join(t.TempDir(), "in.sup")
	// Later than ffmpeg looks when it opens a file, as a film's first cue is:
	// it cannot learn the canvas's size from the file by itself.
	writeSup(t, sup, 1920, 1080, hdBox, [2]float64{20, 22})
	for _, c := range []struct {
		name             string
		w, h, maxH       int
		outW, outH, x, y int
	}{
		// 1920x800 cropped, here at a sixth: padded back to 16:9, the cue in
		// what was the black bar.
		{"cropped", 320, 134, 0, 320, 180, 160, 158},
		{"larger than the canvas", 2560, 1440, 1080, 1920, 1080, 960, 950},
	} {
		t.Run(c.name, func(t *testing.T) {
			in := blackVideo(t, ff, fmt.Sprintf("%dx%d", c.w, c.h), 23, sup)
			o := burnOptions(in, Subtitle{Codec: pgsCodec, Index: 2}, c.w, c.h, 0)
			o.Video.MaxHeight = c.maxH
			out := burned(t, s, o, false)
			if got := probe(t, fp, out, "stream=width,height"); !strings.HasPrefix(got, fmt.Sprintf("%d,%d", c.outW, c.outH)) {
				t.Fatalf("output is %q; want %dx%d", got, c.outW, c.outH)
			}
			if o.Video.Subtitle.CanvasWidth != 1920 || o.Video.Subtitle.CanvasHeight != 1080 {
				t.Errorf("canvas read as %dx%d", o.Video.Subtitle.CanvasWidth, o.Video.Subtitle.CanvasHeight)
			}
			shown(t, lit(t, ff, out, c.x, c.y), [2]float64{20, 22})
			// Just left of the box and just above it stay black.
			scale := float64(c.outW) / 1920
			for _, p := range [][2]int{{int(float64(hdBox.x)*scale) - 6, c.y}, {c.x, int(float64(hdBox.y)*scale) - 6}} {
				if slices.Contains(lit(t, ff, out, p[0], p[1]), true) {
					t.Errorf("lit at %v, outside the box", p)
				}
			}
		})
	}
}

func TestSubtitleFrame(t *testing.T) {
	for _, c := range []struct{ w, h, cw, ch, wantW, wantH int }{
		{1920, 1080, 1920, 1080, 1920, 1080},
		{3840, 2160, 1920, 1080, 3840, 2160},
		{1920, 800, 1920, 1080, 1920, 1080}, // cropped letterbox
		{3840, 1600, 1920, 1080, 3840, 2160},
		{1440, 1080, 1920, 1080, 1920, 1080}, // cropped pillarbox
		{720, 360, 720, 480, 720, 480},       // cropped DVD
		{1920, 1080, 720, 480, 1920, 1080},   // upscaled DVD: stretched
		{1920, 800, 0, 0, 1920, 800},         // unknown canvas
	} {
		w, h := subtitleFrame(Video{SrcWidth: c.w, SrcHeight: c.h, Subtitle: &Subtitle{CanvasWidth: c.cw, CanvasHeight: c.ch}})
		if w != c.wantW || h != c.wantH {
			t.Errorf("video %dx%d canvas %dx%d: frame %dx%d, want %dx%d", c.w, c.h, c.cw, c.ch, w, h, c.wantW, c.wantH)
		}
	}
}

// litBox is the rectangle of white pixels in the frame at sec of a w by h video.
func litBox(t *testing.T, ff, file string, w, h int, sec float64) box {
	t.Helper()
	out, err := exec.Command(ff, "-nostdin", "-loglevel", "error", "-ss", fmt.Sprint(sec), "-i", file, "-map", "0:v:0",
		"-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "gray", "pipe:1").Output()
	if err != nil || len(out) != w*h {
		t.Fatalf("decode %s: %d bytes, %v", file, len(out), err)
	}
	x0, y0, x1, y1 := w, h, -1, -1
	for i, v := range out {
		if v > 128 {
			x0, x1 = min(x0, i%w), max(x1, i%w)
			y0, y1 = min(y0, i/w), max(y1, i/w)
		}
	}
	return box{x0, y0, x1 - x0 + 1, y1 - y0 + 1}
}

// Pixels that are not square: the video is padded only when its displayed shape
// differs from the canvas's, and the output keeps a right display shape.
func TestPictureSubtitleNonSquarePixels(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	needX264(t, s)
	cue := [2]float64{1, 3}
	for _, c := range []struct {
		name       string
		w, h       int
		sar        string
		cw, ch     int
		maxH       int
		outW, outH int
		shape      float64
	}{
		{"HDTV 1440 wide", 1440, 1080, "4/3", 1920, 1080, 0, 1440, 1080, 16.0 / 9},
		{"HDTV scaled down", 1440, 1080, "4/3", 1920, 1080, 720, 960, 720, 16.0 / 9},
		{"NTSC DVD", 720, 480, "32/27", 720, 480, 0, 720, 480, 16.0 / 9},
		{"PAL DVD", 720, 576, "64/45", 720, 576, 0, 720, 576, 16.0 / 9},
		{"cropped anamorphic", 1440, 800, "4/3", 1920, 1080, 0, 1440, 1080, 16.0 / 9},
		{"cropped anamorphic DVD", 720, 360, "32/27", 720, 480, 0, 720, 480, 16.0 / 9},
		{"4:3 DVD, HD subtitle", 720, 480, "8/9", 1920, 1080, 0, 960, 480, 16.0 / 9},
		{"no stated pixel shape", 1440, 1080, "0", 1920, 1080, 0, 1920, 1080, 16.0 / 9},
		{"cropped film", 1920, 800, "1", 1920, 1080, 0, 1920, 1080, 16.0 / 9},
	} {
		t.Run(c.name, func(t *testing.T) {
			dir := t.TempDir()
			sup, video := filepath.Join(dir, "in.sup"), filepath.Join(dir, "video.mkv")
			on := box{c.cw / 4, c.ch * 3 / 4, c.cw / 2, c.ch / 8}
			writeSup(t, sup, c.cw, c.ch, on, cue)
			ffrun(t, ff, "-i", blackVideo(t, ff, fmt.Sprintf("%dx%d", c.w, c.h), 4, sup), "-map", "0", "-vf", "setsar="+c.sar,
				"-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "copy", "-c:s", "copy", "-copyts", video)
			o := burnOptions(video, Subtitle{Codec: pgsCodec, Index: 2}, c.w, c.h, 0)
			o.Video.MaxHeight = c.maxH
			out := burned(t, s, o, false)
			size := probe(t, fp, out, "stream=width,height")
			if !strings.HasPrefix(size, fmt.Sprintf("%d,%d", c.outW, c.outH)) {
				t.Fatalf("output is %q; want %dx%d", size, c.outW, c.outH)
			}
			shape := float64(c.outW) / float64(c.outH)
			var num, den int
			if _, err := fmt.Sscanf(probe(t, fp, out, "stream=sample_aspect_ratio"), "%d:%d", &num, &den); err == nil && num > 0 && den > 0 {
				shape *= float64(num) / float64(den)
			}
			if math.Abs(shape-c.shape) > 0.01 {
				t.Errorf("displayed shape %.3f, want %.3f", shape, c.shape)
			}
			got := litBox(t, ff, out, c.outW, c.outH, 2)
			want := box{on.x * c.outW / c.cw, on.y * c.outH / c.ch, on.w * c.outW / c.cw, on.h * c.outH / c.ch}
			for _, d := range []int{got.x - want.x, got.y - want.y, got.w - want.w, got.h - want.h} {
				if d < -3 || d > 3 {
					t.Fatalf("subtitle at %+v, want %+v", got, want)
				}
			}
		})
	}
}

func TestSubtitleFrameNonSquarePixels(t *testing.T) {
	for _, c := range []struct {
		w, h         int
		aspect       float64
		cw, ch       int
		wantW, wantH int
	}{
		{1440, 1080, 4.0 / 3, 1920, 1080, 1440, 1080},
		{1440, 800, 4.0 / 3, 1920, 1080, 1440, 1080}, // cropped letterbox
		{1440, 1080, 0, 1920, 1080, 1920, 1080},      // unknown: square
		{720, 480, 40.0 / 33, 1920, 1080, 720, 480},  // a rounded 16:9
		{720, 480, 8.0 / 9, 1920, 1080, 960, 480},    // 4:3 in a 16:9 canvas
		{720, 360, 32.0 / 27, 720, 480, 720, 480},    // DVD pixels compare as counted
		{720, 480, 32.0 / 27, 720, 480, 720, 480},
		{1440, 1080, 4.0 / 3, 1440, 1080, 1440, 1080},  // a canvas of the video's size
		{1920, 800, 1.0 / 500, 1920, 1080, 1920, 1080}, // pixel shapes too odd to believe
		{1920, 800, 500, 1920, 1080, 1920, 1080},
		{1920, 1080, 0, 4096, 16, 1920, 1080},   // a canvas far wider than any picture
		{1920, 1080, 0, 1280, 1440, 1920, 2160}, // tall, but within bounds
		{1920, 200, 0, 1920, 1080, 1920, 200},   // would be over five times the video
	} {
		w, h := subtitleFrame(Video{SrcWidth: c.w, SrcHeight: c.h, PixelAspect: c.aspect, Subtitle: &Subtitle{CanvasWidth: c.cw, CanvasHeight: c.ch}})
		if w != c.wantW || h != c.wantH {
			t.Errorf("video %dx%d pixels %.3f canvas %dx%d: frame %dx%d, want %dx%d", c.w, c.h, c.aspect, c.cw, c.ch, w, h, c.wantW, c.wantH)
		}
	}
}

// The subtitle goes on after tone mapping, and its white stays white.
func TestPictureSubtitleAfterToneMapping(t *testing.T) {
	s := New("ffmpeg", "ffprobe", 1, nil)
	s.ToneMap = true
	o := burnOptions("f", Subtitle{Codec: pgsCodec, Index: 2}, 1920, 1080, 0)
	o.Video.HDR, o.Video.ToneMap = "hdr10", true
	args := strings.Join(s.args(o), " ")
	if tm, ov := strings.Index(args, "tonemap=tonemap=hable"), strings.Index(args, "overlay="); tm < 0 || ov < tm {
		t.Fatalf("want the overlay after the tone mapping: %s", args)
	}

	ff, fp := tools(t)
	s = New(ff, fp, 2, nil)
	needX264(t, s)
	if f, err := s.Detect(context.Background()); err != nil || !f.ToneMap {
		if os.Getenv("CI") != "" {
			t.Fatalf("ffmpeg in CI has no zscale and tonemap filters: %v", err)
		}
		t.Skip("ffmpeg has no zscale filter")
	}
	sup := filepath.Join(t.TempDir(), "in.sup")
	writeSup(t, sup, 1920, 1080, hdBox, [2]float64{1, 3})
	o = burnOptions(blackVideo(t, ff, "320x180", 4, sup), Subtitle{Codec: pgsCodec, Index: 2}, 320, 180, 0)
	o.Video.HDR, o.Video.ToneMap = "hdr10", true
	shown(t, lit(t, ff, burned(t, s, o, false), 160, 158), [2]float64{1, 3})
}

// A burned stream takes a transcode slot and stays off the graphics chip.
func TestPictureSubtitleIsACPUTranscode(t *testing.T) {
	s := New("ffmpeg-not-here", "ffprobe", 4, nil)
	s.hw = &hardware{device: "/dev/dri/renderD128"}
	o := burnOptions("f", Subtitle{Codec: pgsCodec, Index: 2}, 1920, 1080, 0)
	if s.hardwareFor(o) != nil {
		t.Error("a subtitle burn-in was given to the graphics chip")
	}
	if a := s.args(o); slices.Contains(a, "h264_vaapi") || !slices.Contains(a, "libx264") {
		t.Errorf("args: %v", a)
	}
	s.SetMaxTranscodes(1)
	s.tsem <- struct{}{}
	if err := s.Stream(context.Background(), io.Discard, o); !errors.Is(err, ErrBusy) {
		t.Errorf("with every transcode slot taken: %v", err)
	}
}

// Between cues the picture keeps coming. The file is served over HTTP and
// stops half way: the converted stream has to reach well past the last cue
// before that point, not wait to read on to the next one.
func TestPictureSubtitleDoesNotWaitForTheNextCue(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 2, nil)
	needX264(t, s)
	sup := filepath.Join(t.TempDir(), "in.sup")
	writeSup(t, sup, 1920, 1080, hdBox, [2]float64{1, 2}, [2]float64{115, 117})
	data, err := os.ReadFile(blackVideo(t, ff, "320x180", 120, sup))
	if err != nil {
		t.Fatal(err)
	}
	url := stalled(t, data)

	// The canvas is read from the first packet that states it, without reading
	// on to the next cue.
	o := burnOptions(url, Subtitle{Codec: pgsCodec, Index: 2}, 320, 180, 0)
	began := time.Now()
	if err := s.InspectSubtitle(context.Background(), o); err != nil || o.Video.Subtitle.CanvasWidth != 1920 {
		t.Fatalf("canvas: %+v %v", o.Video.Subtitle, err)
	}
	if took := time.Since(began); took > canvasTries-time.Second {
		t.Errorf("reading the canvas took %s", took)
	}

	o = burnOptions(url, Subtitle{Codec: pgsCodec, Index: 2, CanvasWidth: 1920, CanvasHeight: 1080}, 320, 180, 0)
	for _, hls := range []bool{false, true} {
		t.Run(fmt.Sprintf("hls=%v", hls), func(t *testing.T) {
			ctx, cancel := context.WithCancel(context.Background())
			var got lockedBuffer
			dir := t.TempDir()
			done := make(chan struct{})
			go func() {
				defer close(done)
				if hls {
					_ = exec.CommandContext(ctx, ff, s.hlsArgs(o, dir)...).Run()
				} else {
					_ = s.Stream(ctx, &got, o)
				}
			}()
			defer func() { cancel(); <-done }()

			var reached float64
			for deadline := time.Now().Add(30 * time.Second); reached < 30 && time.Now().Before(deadline); time.Sleep(250 * time.Millisecond) {
				if hls {
					reached = playlistSeconds(filepath.Join(dir, HLSPlaylist))
					continue
				}
				out := filepath.Join(dir, "part.mp4")
				if err := os.WriteFile(out, got.bytes(), 0o600); err != nil {
					t.Fatal(err)
				}
				// The last fragment may be half written; ffprobe reads what is whole.
				times, _ := exec.Command(fp, "-v", "error", "-select_streams", "v:0", "-show_entries", "packet=pts_time", "-of", "csv=p=0", out).Output()
				for _, f := range strings.Fields(string(times)) {
					if v, err := strconv.ParseFloat(strings.TrimSuffix(f, ","), 64); err == nil {
						reached = math.Max(reached, v)
					}
				}
			}
			if reached < 30 {
				t.Fatalf("with half a 120 s file readable, the stream reached only %.1f s", reached)
			}
		})
	}
}

// playlistSeconds is how much video an HLS playlist lists so far.
func playlistSeconds(path string) (total float64) {
	b, _ := os.ReadFile(path)
	for _, line := range strings.Split(string(b), "\n") {
		if v, ok := strings.CutPrefix(line, "#EXTINF:"); ok {
			d, _ := strconv.ParseFloat(strings.TrimSuffix(v, ","), 64)
			total += d
		}
	}
	return total
}

// stalled serves data over HTTP up to half way and then waits, so whatever
// reads past the half stops there until the test ends.
func stalled(t *testing.T, data []byte) string {
	t.Helper()
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		from, _ := strconv.Atoi(strings.TrimSuffix(strings.TrimPrefix(r.Header.Get("Range"), "bytes="), "-"))
		half := len(data) / 2
		w.Header().Set("Content-Length", strconv.Itoa(len(data)-from))
		if r.Header.Get("Range") != "" {
			w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", from, len(data)-1, len(data)))
			w.WriteHeader(http.StatusPartialContent)
		}
		if from < half {
			_, _ = w.Write(data[from:half])
			_ = http.NewResponseController(w).Flush()
			select {
			case <-release:
			case <-r.Context().Done():
				return
			}
			from = half
		}
		_, _ = w.Write(data[from:])
	}))
	t.Cleanup(func() { srv.Close() })
	t.Cleanup(func() { close(release) }) // runs first
	return srv.URL
}

type lockedBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (l *lockedBuffer) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

func (l *lockedBuffer) bytes() []byte {
	l.mu.Lock()
	defer l.mu.Unlock()
	return bytes.Clone(l.b.Bytes())
}
