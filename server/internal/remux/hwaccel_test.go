package remux

import (
	"bytes"
	"context"
	"errors"
	"flag"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"testing"
	"time"
)

var updateCPUArgs = flag.Bool("update-cpu-args", false, "rewrite testdata/cpu_args.txt from the current code")

// cpuCases are conversions of every shape the server makes.
func cpuCases() []Options {
	var out []Options
	for _, start := range []int64{0, 12700} {
		for _, audio := range []Options{
			{AudioIndex: -1},
			{AudioIndex: 1, AudioCodec: "ac3"},
			{AudioIndex: 1, AudioCodec: "aac"},
			{AudioIndex: 2, AudioCodec: "dts", TranscodeAudio: true},
		} {
			for _, v := range []*Video{
				nil,
				{},
				{SrcWidth: 1920, SrcHeight: 1080, FPS: 23.976},
				{SrcWidth: 3840, SrcHeight: 1600, MaxWidth: 1280, MaxHeight: 720, FPS: 59.94, MaxFPS: 30, MaxBitrate: 2_000_000},
				{MaxWidth: 1280, MaxHeight: 720, MaxFPS: 60},
				{SrcWidth: 3840, SrcHeight: 2160, FPS: 24, HDR: "hdr10", ToneMap: true},
				{SrcWidth: 3840, SrcHeight: 2160, FPS: 24, HDR: "hlg", ToneMap: true},
				{SrcWidth: 3840, SrcHeight: 2160, FPS: 24, HDR: "hdr10"},
			} {
				o := audio
				o.Path, o.StartMs, o.Video, o.HEVC = "/m/f.mkv", start, v, v == nil
				out = append(out, o)
			}
		}
	}
	return out
}

func allArgs(s *Service, cases []Options) string {
	var b strings.Builder
	for _, toneMap := range []bool{false, true} {
		s.ToneMap = toneMap
		for _, o := range cases {
			b.WriteString(strings.Join(s.args(o), " ") + "\n" + strings.Join(s.hlsArgs(o, "/c/hls/s/r"), " ") + "\n")
		}
	}
	return filepath.ToSlash(b.String())
}

// With hardware conversion off, every ffmpeg command is what testdata holds,
// byte for byte. The file was written by the code before hardware conversion
// existed; -update-cpu-args rewrites it after a deliberate change.
func TestCPUArgsUnchanged(t *testing.T) {
	file := filepath.Join("testdata", "cpu_args.txt")
	got := allArgs(New("ffmpeg", "ffprobe", 1, nil), cpuCases())
	if *updateCPUArgs {
		if err := os.MkdirAll("testdata", 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(file, []byte(got), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	want, err := os.ReadFile(file)
	if err != nil {
		t.Fatal(err)
	}
	g, w := strings.Split(got, "\n"), strings.Split(string(want), "\n")
	for i := range min(len(g), len(w)) {
		if g[i] != w[i] {
			t.Fatalf("command %d:\n got %s\nwant %s", i, g[i], w[i])
		}
	}
	if len(g) != len(w) {
		t.Fatalf("%d commands, want %d", len(g), len(w))
	}
}

// A source's codec and depth are new to Video and matter only on the chip.
func TestCodecChangesNothingOnTheCPU(t *testing.T) {
	s := New("ffmpeg", "ffprobe", 1, nil)
	with := cpuCases()
	for i := range with {
		if v := with[i].Video; v != nil {
			c := *v
			c.Codec, c.BitDepth = "hevc", 10
			with[i].Video = &c
		}
	}
	if allArgs(s, with) != allArgs(s, cpuCases()) {
		t.Fatal("the source's codec changed a CPU command")
	}
}

const (
	onChipDevice = "-init_hw_device vaapi=va:/dev/dri/renderD128 -filter_hw_device va"
	onChipDecode = "-hwaccel vaapi -hwaccel_device va -hwaccel_output_format vaapi"
)

func TestHardwareArgs(t *testing.T) {
	s := New("ffmpeg", "ffprobe", 1, nil)
	s.ToneMap = true
	s.hw = &hardware{device: "/dev/dri/renderD128"}
	args := func(v Video) string {
		return strings.Join(s.args(Options{Path: "/m/f.mkv", StartMs: 12700, AudioIndex: 1, AudioCodec: "ac3", Video: &v}), " ")
	}
	const tail = " -accurate_seek -ss 12.700 -i /m/f.mkv -map 0:v:0 -map 0:1 -vf format=nv12|vaapi,hwupload,scale_vaapi=1920:1080:format=nv12" +
		" -c:v h264_vaapi -profile:v high -rc_mode VBR -b:v 6000000 -maxrate 10000000 -bufsize 20000000" +
		" -force_key_frames expr:gte(t,n_forced*2) -g 48 -copypriorss 0 -c:a copy" +
		" -sn -dn -map_metadata -1 -map_chapters -1 -avoid_negative_ts make_zero" +
		" -f mp4 -movflags frag_keyframe+empty_moov+default_base_moof+delay_moov -frag_duration 2000000 pipe:1"
	const head = "-nostdin -hide_banner -loglevel error " + onChipDevice
	for _, c := range []struct {
		codec  string
		depth  int
		onChip bool
	}{
		{"h264", 8, true}, {"hevc", 8, true}, {"hevc", 10, true},
		{"h264", 10, false}, {"hevc", 12, false}, {"hevc", 0, false}, {"av1", 8, false}, {"mpeg2video", 8, false}, {"", 0, false},
	} {
		want := head + tail
		if c.onChip {
			want = head + " " + onChipDecode + tail
		}
		if got := args(Video{SrcWidth: 3840, SrcHeight: 2160, FPS: 24, Codec: c.codec, BitDepth: c.depth}); got != want {
			t.Errorf("%s %d-bit:\n got %s\nwant %s", c.codec, c.depth, got, want)
		}
	}

	// The limits a client or the owner sets hold on the chip too.
	got := args(Video{Codec: "h264", BitDepth: 8, MaxWidth: 1280, MaxHeight: 720, FPS: 120, MaxFPS: 60, MaxBitrate: 2_000_000})
	for _, want := range []string{
		`scale_vaapi=min(iw\,1280):min(ih\,720):force_original_aspect_ratio=decrease:force_divisible_by=2:format=nv12`,
		"-b:v 1046400 -maxrate 1744000 -bufsize 3488000", "-fpsmax 60", "-g 120",
	} {
		if !strings.Contains(got, want) {
			t.Errorf("args lack %q:\n%s", want, got)
		}
	}
	s.hw.lowPower = true
	if got := args(Video{}); !strings.Contains(got, "-c:v h264_vaapi -profile:v high -low_power 1 ") {
		t.Errorf("low power: %s", got)
	}
}

// Every HDR source is converted by the CPU's own command, tone mapped or not,
// and so is a stream that copies the video.
func TestHDRAndCopyStayOnTheCPU(t *testing.T) {
	cpu, chip := New("ffmpeg", "ffprobe", 1, nil), New("ffmpeg", "ffprobe", 1, nil)
	chip.hw = &hardware{device: "/dev/dri/renderD128"}
	var stay []Options
	for _, o := range cpuCases() {
		if o.Video == nil || o.Video.HDR != "" {
			stay = append(stay, o)
		}
	}
	if got := allArgs(chip, stay); got != allArgs(cpu, stay) || strings.Contains(got, "vaapi") {
		t.Fatal("an HDR or copied stream was changed by hardware conversion")
	}
}

// standIn is an ffmpeg that logs each run to the returned file and does
// onChip for a command with h264_vaapi in it, onCPU for any other. out is the
// command's last argument.
func standIn(t *testing.T, onChip, onCPU string) (ffmpeg, runs string) {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("needs /bin/sh")
	}
	dir := t.TempDir()
	ffmpeg, runs = filepath.Join(dir, "ffmpeg"), filepath.Join(dir, "runs")
	script := "#!/bin/sh\nfor out; do :; done\ncase \"$*\" in\n*h264_vaapi*) echo \"chip $*\" >> '" + runs + "'\n" + onChip +
		"\n;;\n*) echo \"cpu $*\" >> '" + runs + "'\n" + onCPU + "\n;;\nesac\n"
	if err := os.WriteFile(ffmpeg, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}
	return ffmpeg, runs
}

// ran lists which encoder each run used, in order.
func ran(t *testing.T, runs string) string {
	t.Helper()
	b, err := os.ReadFile(runs)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		t.Fatal(err)
	}
	var out []string
	for _, l := range strings.Split(strings.TrimSpace(string(b)), "\n") {
		out = append(out, strings.SplitN(l, " ", 2)[0])
	}
	return strings.Join(out, " ")
}

func device(t *testing.T) string {
	t.Helper()
	p := filepath.Join(t.TempDir(), "renderD128")
	if err := os.WriteFile(p, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	return p
}

func TestProbeHardware(t *testing.T) {
	for _, c := range []struct {
		name, onChip string
		active, low  bool
		reason, ran  string
	}{
		{"works", "exit 0", true, false, "", "chip"},
		{"only the low power encoder works", `case "$*" in *"-low_power 1"*) exit 0;; esac; echo no entrypoint >&2; exit 1`, true, true, "", "chip chip"},
		{"fails", "echo Failed to initialise VAAPI connection >&2; exit 1", false, false, "Failed to initialise VAAPI connection", "chip chip"},
	} {
		t.Run(c.name, func(t *testing.T) {
			ff, runs := standIn(t, c.onChip, "exit 0")
			s, dev := New(ff, "ffprobe", 1, nil), device(t)
			st := s.ProbeHardware(context.Background(), dev)
			if st.Active != c.active || st.Device != dev || !strings.Contains(st.Reason, c.reason) || (st.Reason == "") != c.active {
				t.Fatalf("status %+v", st)
			}
			if got := ran(t, runs); got != c.ran {
				t.Fatalf("test encodes %q, want %q", got, c.ran)
			}
			hw := s.hardwareFor(Options{Video: &Video{}})
			if (hw != nil) != c.active || (hw != nil && hw.lowPower != c.low) {
				t.Fatalf("hardware %+v", hw)
			}
			// The test encode is a real one: the arguments a conversion gets.
			b, _ := os.ReadFile(runs)
			for _, want := range []string{"vaapi=va:" + dev, "scale_vaapi=640:360", "-rc_mode VBR -b:v 1500000 -maxrate 2500000"} {
				if !strings.Contains(string(b), want) {
					t.Errorf("the test encode lacks %q: %s", want, b)
				}
			}
		})
	}
}

// A missing device, one the server may not open, and an ffmpeg that hangs each
// leave the CPU in charge, quickly and with a reason.
func TestProbeHardwareNeverBlocks(t *testing.T) {
	ff, runs := standIn(t, "sleep 30", "exit 0")
	s := New(ff, "ffprobe", 1, nil)
	if st := s.ProbeHardware(context.Background(), filepath.Join(t.TempDir(), "none")); st.Active || !strings.Contains(st.Reason, "there is no graphics device") {
		t.Errorf("no device: %+v", st)
	}
	if os.Getuid() != 0 {
		locked := device(t)
		if err := os.Chmod(locked, 0); err != nil {
			t.Fatal(err)
		}
		if st := s.ProbeHardware(context.Background(), locked); st.Active || !strings.Contains(st.Reason, "group") {
			t.Errorf("no permission: %+v", st)
		}
	}
	if got := ran(t, runs); got != "" {
		t.Errorf("ran ffmpeg without a usable device: %q", got)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel()
	began := time.Now()
	st := s.ProbeHardware(ctx, device(t))
	if st.Active || !strings.Contains(st.Reason, "did not finish in time") || time.Since(began) > 5*time.Second {
		t.Errorf("a hung driver: %+v after %s", st, time.Since(began))
	}
	if s.hw != nil {
		t.Error("a failed probe turned hardware conversion on")
	}
}

// fragment is a track fragment header for a track, as in an MP4 stream.
func fragment(track string) string {
	return `moof\000\000\000\034tfhd\000\002\000\000\000\000\000\00` + track
}

func TestStreamFallsBackToTheCPUOnce(t *testing.T) {
	const cpuOK = "printf 'CPU'"
	for _, c := range []struct{ name, onChip, onCPU, out, ran, err string }{
		{"the chip works", "printf 'ftypmoov" + fragment("1") + "CHIP'", cpuOK, "CHIP", "chip", ""},
		{"fails at once", "exit 1", cpuOK, "CPU", "chip cpu", ""},
		{"fails after the header", "printf 'ftypmoov'; exit 1", cpuOK, "CPU", "chip cpu", ""},
		{"fails after audio alone", "printf 'ftypmoov" + fragment("2") + "'; exit 1", cpuOK, "CPU", "chip cpu", ""},
		{"fails once a picture is out", "printf 'ftypmoov" + fragment("1") + "CHIP'; exit 1", cpuOK, "CHIP", "chip", "ffmpeg after"},
		{"both fail", "exit 1", "echo broken file >&2; exit 1", "", "chip cpu", "broken file"},
		{"ends with nothing to show", "printf 'ftypmoov'", cpuOK, "ftypmoov", "chip", ""},
	} {
		t.Run(c.name, func(t *testing.T) {
			ff, runs := standIn(t, c.onChip, c.onCPU)
			s := New(ff, "ffprobe", 1, nil)
			s.SetMaxTranscodes(1)
			s.hw = &hardware{device: "d"}
			var out bytes.Buffer
			err := s.Stream(context.Background(), &out, Options{Path: "x", AudioIndex: -1, Video: &Video{}})
			if (err == nil) != (c.err == "") || (err != nil && !strings.Contains(err.Error(), c.err)) {
				t.Errorf("err %v, want %q", err, c.err)
			}
			if got := out.String(); !strings.HasSuffix(got, c.out) || (c.out == "CPU" && got != "CPU") || (c.out == "" && got != "") {
				t.Errorf("the client got %q, want %q", got, c.out)
			}
			if got := ran(t, runs); got != c.ran {
				t.Errorf("runs %q, want %q", got, c.ran)
			}
			if len(s.tsem) != 0 {
				t.Error("the transcode slot was not given back")
			}
		})
	}
}

// A viewer who leaves while the chip works does not start a CPU conversion.
func TestNoFallbackForAStoppedStream(t *testing.T) {
	ff, runs := standIn(t, "exec sleep 30", "exit 0")
	s := New(ff, "ffprobe", 1, nil)
	s.hw = &hardware{device: "d"}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() {
		for i := 0; i < 1000; i++ {
			if _, err := os.Stat(runs); err == nil {
				break
			}
			time.Sleep(10 * time.Millisecond)
		}
		cancel()
	}()
	if err := s.Stream(ctx, &bytes.Buffer{}, Options{Path: "x", AudioIndex: -1, Video: &Video{}}); err != nil {
		t.Fatal(err)
	}
	if got := ran(t, runs); got != "chip" {
		t.Fatalf("runs %q, want chip only", got)
	}
}

func TestHLSFallsBackToTheCPUOnce(t *testing.T) {
	// playlist writes n segments' worth of playlist, ended as ffmpeg ends it.
	playlist := func(who string, n int) string {
		return `{ echo "#EXTM3U"; echo "#` + who + `"; ` + strings.Repeat(`echo "#EXTINF:4,"; `, n) + `echo "#EXT-X-ENDLIST"; } > "$out"`
	}
	for _, c := range []struct{ name, onChip, onCPU, playlist, ran string }{
		{"the chip works", playlist("CHIP", 3), playlist("CPU", 3), "#CHIP", "chip"},
		{"a clip shorter than three segments", playlist("CHIP", 1), playlist("CPU", 1), "#CHIP", "chip"},
		{"fails at once", "exit 1", playlist("CPU", 3), "#CPU", "chip cpu"},
		// ffmpeg ends its playlist on the way out; the player must not get it.
		{"fails and leaves a playlist", playlist("CHIP", 1) + "; sleep 0.5; exit 1", playlist("CPU", 3), "#CPU", "chip cpu"},
		{"both fail", "exit 1", "echo broken file >&2; exit 1", "", "chip cpu"},
	} {
		t.Run(c.name, func(t *testing.T) {
			ff, runs := standIn(t, c.onChip, c.onCPU)
			h, _ := newHLS(t, ff, 1)
			h.svc.SetMaxTranscodes(1)
			h.svc.hw = &hardware{device: "d"}
			h.Ready = 10 * time.Second
			run, err := h.Start(context.Background(), sessA, Options{Path: "x", AudioIndex: -1, Video: &Video{}})
			if err != nil {
				t.Fatal(err)
			}
			pl, err := h.Playlist(context.Background(), sessA, run)
			if c.playlist == "" {
				if err == nil || !strings.Contains(err.Error(), "broken file") {
					t.Errorf("err %v, want the CPU's own error", err)
				}
			} else if err != nil || !strings.Contains(string(pl), c.playlist) {
				t.Errorf("playlist %q %v, want %s", pl, err, c.playlist)
			}
			h.mu.Lock()
			j := h.jobs[sessA]
			h.mu.Unlock()
			<-j.done
			if got := ran(t, runs); got != c.ran {
				t.Errorf("runs %q, want %q", got, c.ran)
			}
			if len(h.svc.tsem) != 0 {
				t.Error("the transcode slot was not given back")
			}
		})
	}
}

// Once a player has the chip's playlist, a failure ends the stream: other
// segments under the same names would not fit the ones it has.
func TestHLSNoFallbackOnceGiven(t *testing.T) {
	ff, runs := standIn(t, `{ echo "#EXTM3U"; echo "#EXTINF:4,"; echo "#EXTINF:4,"; echo "#EXTINF:4,"; } > "$out"; until [ -e "$0.fail" ]; do sleep 0.1; done; exit 1`, "exit 0")
	h, _ := newHLS(t, ff, 1)
	h.svc.hw = &hardware{device: "d"}
	run, err := h.Start(context.Background(), sessA, Options{Path: "x", AudioIndex: -1, Video: &Video{}})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := h.Playlist(context.Background(), sessA, run); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(ff+".fail", nil, 0o600); err != nil {
		t.Fatal(err)
	}
	h.mu.Lock()
	j := h.jobs[sessA]
	h.mu.Unlock()
	<-j.done
	if got := ran(t, runs); got != "chip" || j.err == nil {
		t.Fatalf("runs %q, err %v", got, j.err)
	}
}

// The first fragment ffmpeg itself writes is what lets a stream through, and
// the header before it is not.
func TestHeldStreamIsLetThroughByRealFFmpeg(t *testing.T) {
	ff, fp := tools(t)
	s := New(ff, fp, 1, nil)
	needX264(t, s)
	var whole bytes.Buffer
	o := Options{Path: fixture(t, ff), AudioIndex: 1, TranscodeAudio: true, Video: &Video{SrcWidth: 320, SrcHeight: 180, FPS: 24}}
	if err := s.Stream(context.Background(), &whole, o); err != nil {
		t.Fatal(err)
	}
	moof := bytes.Index(whole.Bytes(), []byte("moof"))
	if moof < 0 || hasVideoFragment(whole.Bytes()[:moof]) || !hasVideoFragment(whole.Bytes()[:moof+1000]) {
		t.Fatalf("first moof at %d of %d bytes is not seen as the first picture", moof, whole.Len())
	}
	var out bytes.Buffer
	p := &pictureWriter{w: &out}
	for b := whole.Bytes(); len(b) > 0; {
		n := min(len(b), 777)
		if _, err := p.Write(b[:n]); err != nil {
			t.Fatal(err)
		}
		b = b[n:]
	}
	if !bytes.Equal(out.Bytes(), whole.Bytes()) {
		t.Fatal("holding the header changed the stream")
	}
}

// The server's start waits for the test encode for ProbeHardware's own limit,
// whatever its caller allows. This takes that long, beside the other tests.
func TestProbeHardwareLimit(t *testing.T) {
	t.Parallel()
	ff, _ := standIn(t, "exec sleep 40", "exit 0")
	began := time.Now()
	st := New(ff, "ffprobe", 1, nil).ProbeHardware(context.Background(), device(t))
	if took := time.Since(began); took > 20*time.Second || !strings.Contains(st.Reason, "did not finish in time") {
		t.Fatalf("%+v after %s", st, took)
	}
}

// The CPU's run is the one the chip failed in all but the encoder: the same
// place in the file, the same tracks.
func TestFallbackKeepsTheSeek(t *testing.T) {
	o := Options{Path: "x", StartMs: 12700, AudioIndex: 2, AudioCodec: "ac3", Video: &Video{SrcWidth: 1280, SrcHeight: 720}}
	check := func(t *testing.T, runs, want string) {
		t.Helper()
		b, err := os.ReadFile(runs)
		if err != nil {
			t.Fatal(err)
		}
		lines := strings.Split(strings.TrimSpace(string(b)), "\n")
		if len(lines) != 2 || lines[1] != "cpu "+want {
			t.Fatalf("runs:\n%s\nwant the second to be\ncpu %s", b, want)
		}
	}
	t.Run("MP4", func(t *testing.T) {
		ff, runs := standIn(t, "exit 1", "exit 0")
		s := New(ff, "ffprobe", 1, nil)
		want := strings.Join(s.args(o), " ")
		s.hw = &hardware{device: "d"}
		if err := s.Stream(context.Background(), &bytes.Buffer{}, o); err != nil {
			t.Fatal(err)
		}
		check(t, runs, want)
	})
	t.Run("HLS", func(t *testing.T) {
		ff, runs := standIn(t, "exit 1", "exit 0")
		h, _ := newHLS(t, ff, 1)
		h.svc.hw = &hardware{device: "d"}
		if _, err := h.Start(context.Background(), sessA, o); err != nil {
			t.Fatal(err)
		}
		h.mu.Lock()
		j := h.jobs[sessA]
		h.mu.Unlock()
		<-j.done
		h.svc.hw = nil
		check(t, runs, strings.Join(h.svc.hlsArgs(o, j.dir), " "))
	})
}

// The CPU's run starts clean: none of the failed run's files are left, it is
// not marked paused, and pausing acts on its own process.
func TestHLSFallbackStartsClean(t *testing.T) {
	ff, _ := standIn(t, `echo old > "$(dirname "$out")/seg00007.m4s"; echo > "$0.wrote"; until [ -e "$0.fail" ]; do sleep 0.05; done; exit 1`,
		`echo $$ > "$0.tmp"; mv "$0.tmp" "$0.pid"; exec sleep 60`)
	h, _ := newHLS(t, ff, 1)
	h.svc.hw = &hardware{device: "d"}
	if _, err := h.Start(context.Background(), sessA, Options{Path: "x", AudioIndex: -1, Video: &Video{}}); err != nil {
		t.Fatal(err)
	}
	waitFor := func(what string, ok func() bool) {
		t.Helper()
		for i := 0; i < 1000; i++ {
			if ok() {
				return
			}
			time.Sleep(10 * time.Millisecond)
		}
		t.Fatalf("waited 10 s for %s", what)
	}
	exists := func(p string) bool { _, err := os.Stat(p); return err == nil }
	h.mu.Lock()
	j := h.jobs[sessA]
	h.mu.Unlock()
	waitFor("the chip's segment", func() bool { return exists(ff + ".wrote") })
	h.setPaused(j, true)
	if err := os.WriteFile(ff+".fail", nil, 0o600); err != nil {
		t.Fatal(err)
	}
	waitFor("the CPU's run", func() bool { return exists(ff + ".pid") })
	if exists(filepath.Join(j.dir, "seg00007.m4s")) {
		t.Error("a segment of the failed run is still there")
	}
	b, err := os.ReadFile(ff + ".pid")
	if err != nil {
		t.Fatal(err)
	}
	pid, err := strconv.Atoi(strings.TrimSpace(string(b)))
	if err != nil {
		t.Fatal(err)
	}
	waitFor("pausing to act on the CPU's process", func() bool {
		h.mu.Lock()
		defer h.mu.Unlock()
		return j.proc.Pid == pid
	})
	h.mu.Lock()
	defer h.mu.Unlock()
	if j.paused {
		t.Error("the CPU's run is marked paused before it was")
	}
}
