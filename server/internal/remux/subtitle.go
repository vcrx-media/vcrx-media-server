package remux

// A picture subtitle (PGS, VobSub, DVB) that the player cannot draw is drawn
// into the video as it is converted, on the CPU. The subtitle is read through
// a second input of its own, for two reasons. A seek can then start that input
// earlier than the video, so a cue already on screen at the seek point is
// drawn. And for a track inside the media file, that input's audio is copied
// to nowhere: without packets of another stream, ffmpeg would hold the picture
// back until it had read on to the next cue, which may be the end of the file.

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

// Subtitle is a picture subtitle to draw into the video.
type Subtitle struct {
	// Codec is the track's FFprobe codec name.
	Codec string
	// Sidecar is the subtitle file beside the media (.sup or .idx), empty for
	// a track inside it.
	Sidecar string
	// SubFile is the .sub beside a .idx sidecar. It is named to ffmpeg, which
	// would otherwise look for it by a rule of its own about upper case.
	SubFile string
	// Index is the stream index of a track inside the media file.
	Index int
	// CanvasWidth and CanvasHeight are the size of the picture the subtitle
	// was drawn for, 0 when unknown. InspectSubtitle sets them.
	CanvasWidth, CanvasHeight int
	// StartSec is when a sidecar's first cue starts, which ffmpeg otherwise
	// takes as its time 0. InspectSubtitle sets it.
	StartSec float64
}

const pgsCodec = "hdmv_pgs_subtitle"

// subtitleLead is how far before a seek position a track inside the media is
// read, so a cue that started earlier and is still on screen is drawn. A cue
// on screen for longer than this is missed until the next one.
const subtitleLead = 20 * time.Second

// An MPEG transport or program stream (.ts, .m2ts, .mpg, .vob) lets its times
// jump, and ffmpeg takes a jump over 10 s for such a break and moves it. The
// lead is a longer one, so a seek raises that limit past it, or the subtitle
// would come about that much late. The option is ffmpeg's for every input.
const jumpLimit = "100"

// maxCanvasPixels is the largest picture a subtitle is taken to be drawn for.
// The decoder is told too: a track's own packets can state any size, and each
// picture of that size is held in memory.
const (
	maxCanvasWidth, maxCanvasHeight = 4096, 2304
	maxCanvasPixels                 = maxCanvasWidth * maxCanvasHeight
)

// sidecarFormat names the demuxer for a sidecar, so ffmpeg never guesses one
// from what the file holds.
func (t *Subtitle) sidecarFormat() string {
	if t.Codec == pgsCodec {
		return "sup"
	}
	return "vobsub"
}

// sidecarArgs open a sidecar file as an input, after any options for it.
func (t *Subtitle) sidecarArgs() []string {
	var a []string
	if t.SubFile != "" {
		a = append(a, "-sub_name", t.SubFile)
	}
	return append(a, "-f", t.sidecarFormat())
}

// inputArgs open the input the subtitle is read from, for a stream of path
// starting at startMs.
func (t *Subtitle) inputArgs(path string, startMs int64) []string {
	a := []string{"-max_pixels", strconv.Itoa(maxCanvasPixels)}
	start := float64(startMs) / 1000
	switch {
	case t.Sidecar != "":
		// A sidecar is small, so all of it is read and its times are moved.
		a = append(a, "-itsoffset", seconds(t.StartSec-start))
	case startMs > 0:
		from := math.Max(0, start-subtitleLead.Seconds())
		// Not accurate: ffmpeg would drop the cue that starts before the video.
		a = append(a, "-dts_delta_threshold", jumpLimit, "-itsoffset", seconds(from-start), "-noaccurate_seek", "-ss", seconds(from))
	}
	if t.CanvasWidth > 0 && t.CanvasHeight > 0 {
		a = append(a, "-canvas_size", fmt.Sprintf("%dx%d", t.CanvasWidth, t.CanvasHeight))
	}
	if t.Sidecar != "" {
		return append(append(a, t.sidecarArgs()...), "-i", t.Sidecar)
	}
	return append(a, "-i", path)
}

func seconds(s float64) string { return strconv.FormatFloat(s, 'f', 3, 64) }

// stream names the subtitle in the filter graph; its input is the second one.
func (t *Subtitle) stream() string {
	if t.Sidecar != "" {
		return "1:s:0"
	}
	return "1:" + strconv.Itoa(t.Index)
}

// heartbeatArgs are a second output that copies one stream of the subtitle's
// input to nowhere, which keeps the picture coming between cues. The audio is
// used where there is some: video packets are reordered, which would show a
// cue a few frames late.
func heartbeatArgs(o Options) []string {
	if o.Video == nil || o.Video.Subtitle == nil || o.Video.Subtitle.Sidecar != "" {
		return nil
	}
	from := "1:v:0"
	if o.AudioIndex >= 0 {
		from = "1:" + strconv.Itoa(o.AudioIndex)
	}
	return []string{"-map", from, "-c", "copy", "-f", "null", "-"}
}

// subtitleFrame is the frame the subtitle's canvas covers: the video, padded
// with black to the canvas's shape when the video was cropped out of it, so
// that a cue in what were the black bars is still seen.
//
// A canvas of 1280 or wider has square pixels, so it is compared with the
// video's shape as displayed. A smaller one (a DVD's) has the video's own
// pixels, so pixel counts compare; at another width than the video (an
// upscaled file) it is stretched over the video instead.
//
// A canvas of the video's own size is never padded to. Both the ratio and the
// canvas come from the file, so an absurd ratio counts as square, and a frame
// of more than maxPadding times the video's pixels is not made.
func subtitleFrame(v Video) (w, h int) {
	w, h = v.SrcWidth, v.SrcHeight
	cw, ch := v.Subtitle.CanvasWidth, v.Subtitle.CanvasHeight
	if w <= 0 || h <= 0 || cw <= 0 || ch <= 0 || (cw < 1280 && cw != w) || (cw == w && ch == h) {
		return w, h
	}
	aspect := v.PixelAspect
	if cw < 1280 || aspect < 1.0/maxAspect || aspect > maxAspect {
		aspect = 1
	}
	shown := float64(w) * aspect
	canvas := float64(cw) / float64(ch)
	// Stated pixel shapes are rounded (40:33 for 16:9 is 2% out).
	if aspect != 1 && math.Abs(shown/float64(h)/canvas-1) < 0.03 {
		return w, h
	}
	// The 1e-6 keeps a whole result that floating point lands just under.
	even := func(x float64) int { return (int(x+1e-6) + 1) / 2 * 2 }
	pw, ph := w, h
	if shown > float64(h)*canvas {
		ph = max(h, even(shown/canvas))
	} else {
		pw = max(w, even(float64(h)*canvas/aspect))
	}
	if float64(pw)*float64(ph) > maxPadding*float64(w)*float64(h) {
		return w, h
	}
	return pw, ph
}

const (
	maxAspect  = 4
	maxPadding = 3
)

// Looking at a subtitle track runs ffmpeg before a conversion has its slot, so
// these bound it: how long one look may take, how many run at once, and how
// long a request waits for its turn.
const (
	canvasTries  = 5 * time.Second
	inspections  = 2
	inspectWait  = 15 * time.Second
	startTries   = 10 * time.Second
	unsureFor    = 10 * time.Minute
	failedFor    = time.Minute
	factsEntries = 1000
)

// subtitleFacts is what a look at one stream found: a subtitle sidecar's first
// cue, and as w and h the canvas size or the video's sample aspect ratio, 0
// when unknown. A look that found no size may only
// have run out of time (a disk waking up), so it is kept until until and no
// longer; zero is for good. A run that failed says nothing about the track and
// is kept only for failedFor.
type subtitleFacts struct {
	start float64
	w, h  int
	until time.Time
}

// InspectSubtitle fills in what drawing o's picture subtitle needs to know: a
// sidecar's first cue, the canvas size, and the shape of the video's pixels.
// What a file says is kept, so each seek does not read it again. ErrBusy means
// too many files are being looked at.
func (s *Service) InspectSubtitle(ctx context.Context, o Options) error {
	t := o.Video.Subtitle
	file, sel := o.Path, strconv.Itoa(t.Index)
	if t.Sidecar != "" {
		file, sel = t.Sidecar, "s:0"
	}
	facts, err := s.look(ctx, file, sel, func() (subtitleFacts, error) { return s.lookAt(ctx, t, file, sel) })
	if err != nil {
		return err
	}
	pixel, err := s.look(ctx, o.Path, "v:0", func() (subtitleFacts, error) {
		var f subtitleFacts
		var err error
		if f.w, f.h, err = s.pixelShape(ctx, o.Path); err != nil {
			// Reading a header is cheap: ask again soon.
			f.until = time.Now().Add(failedFor)
		}
		return f, ctx.Err()
	})
	if err != nil {
		return err
	}
	if pixel.w > 0 && pixel.h > 0 {
		o.Video.PixelAspect = float64(pixel.w) / float64(pixel.h)
	}
	t.StartSec, t.CanvasWidth, t.CanvasHeight = facts.start, facts.w, facts.h
	if t.CanvasWidth <= 0 || t.CanvasHeight <= 0 || t.CanvasWidth > maxCanvasWidth || t.CanvasHeight > maxCanvasHeight {
		t.CanvasWidth, t.CanvasHeight = defaultCanvas(t.Codec, o.Video.SrcHeight)
	}
	return nil
}

// look returns what is known of one stream of a file, asking find when nothing
// is kept, at most inspections at a time.
func (s *Service) look(ctx context.Context, file, sel string, find func() (subtitleFacts, error)) (subtitleFacts, error) {
	key := file + "\x00" + sel
	if fi, err := os.Stat(file); err == nil {
		key += fmt.Sprintf("\x00%d\x00%d", fi.Size(), fi.ModTime().UnixNano())
	}
	if f, ok := s.knownFacts(key); ok {
		return f, nil
	}
	if !acquire(ctx, s.isem, inspectWait) {
		return subtitleFacts{}, ErrBusy
	}
	defer func() { <-s.isem }()
	// Another request for this stream may have looked while this one waited.
	if f, ok := s.knownFacts(key); ok {
		return f, nil
	}
	f, err := find()
	if err != nil {
		return f, err
	}
	if (f.w <= 0 || f.h <= 0) && f.until.IsZero() {
		f.until = time.Now().Add(unsureFor)
	}
	s.factsMu.Lock()
	defer s.factsMu.Unlock()
	if s.facts == nil || len(s.facts) >= factsEntries {
		s.facts = map[string]subtitleFacts{}
	}
	s.facts[key] = f
	return f, nil
}

// pixelShape is the video's sample aspect ratio, 1, 1 when it states none.
func (s *Service) pixelShape(ctx context.Context, file string) (int, int, error) {
	ctx, cancel := context.WithTimeout(ctx, canvasTries)
	defer cancel()
	out, err := exec.CommandContext(ctx, s.FFprobe, "-v", "error", "-select_streams", "v:0",
		"-show_entries", "stream=sample_aspect_ratio", "-of", "csv=p=0", file).Output()
	if err != nil {
		return 0, 0, err
	}
	var num, den int
	if _, err := fmt.Sscanf(string(out), "%d:%d", &num, &den); err != nil || num <= 0 || den <= 0 {
		return 1, 1, nil
	}
	return num, den, nil
}

// defaultCanvas is taken for a track that does not state a likely size: a
// Blu-ray's for PGS, and for a DVD's subtitle, which in a .vob or .mpg never
// states one and is not drawn without, the DVD picture of the video's kind.
func defaultCanvas(codec string, videoHeight int) (int, int) {
	switch {
	case codec == pgsCodec:
		return 1920, 1080
	case codec != "dvd_subtitle":
		return 0, 0
	case videoHeight > 0 && videoHeight <= 480:
		return 720, 480
	}
	return 720, 576
}

func (s *Service) knownFacts(key string) (subtitleFacts, bool) {
	s.factsMu.Lock()
	defer s.factsMu.Unlock()
	f, ok := s.facts[key]
	return f, ok && (f.until.IsZero() || time.Now().Before(f.until))
}

func (s *Service) lookAt(ctx context.Context, t *Subtitle, file, sel string) (subtitleFacts, error) {
	var f subtitleFacts
	var failed error
	if t.Sidecar != "" {
		c, cancel := context.WithTimeout(ctx, startTries)
		start, err := s.startTime(c, append(t.sidecarArgs(), file)...)
		cancel()
		if err != nil {
			return f, fmt.Errorf("read subtitle file: %w", err)
		}
		f.start = start
	}
	switch {
	case t.Codec != pgsCodec:
		f.w, f.h, failed = s.streamSize(ctx, t, file, sel)
	case t.Sidecar != "":
		in, err := os.Open(file)
		if err != nil {
			return f, fmt.Errorf("read subtitle file: %w", err)
		}
		defer func() { _ = in.Close() }()
		f.w, f.h = readCanvas(in)
	default:
		f.w, f.h, failed = s.trackCanvas(ctx, file, sel)
	}
	if failed != nil {
		f.until = time.Now().Add(failedFor)
	}
	// A look cut short by the request says nothing about the track.
	return f, ctx.Err()
}

// trackCanvas reads a PGS track inside a media file up to the first packet
// that states the canvas size, 0, 0 if none comes in time. An error means the
// run failed, not that the track has no size.
func (s *Service) trackCanvas(ctx context.Context, file, sel string) (int, int, error) {
	ctx, cancel := context.WithTimeout(ctx, canvasTries)
	defer cancel()
	cmd := exec.CommandContext(ctx, s.FFmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-i", file,
		"-map", "0:"+sel, "-c", "copy", "-flush_packets", "1", "-f", "sup", "pipe:1")
	out, err := cmd.StdoutPipe()
	if err != nil {
		return 0, 0, err
	}
	if err := cmd.Start(); err != nil {
		return 0, 0, err
	}
	w, h := readCanvas(out)
	if w > 0 {
		cancel() // the rest of the track is not wanted
		_ = cmd.Wait()
		return w, h, nil
	}
	_, _ = io.Copy(io.Discard, out) // to its end, or the time limit
	if err := cmd.Wait(); err != nil && ctx.Err() == nil {
		return 0, 0, err
	}
	return 0, 0, nil
}

// readCanvas reads .sup data until it states a canvas size.
func readCanvas(r io.Reader) (int, int) {
	var seen []byte
	buf := make([]byte, 4096)
	for len(seen) < 1<<20 {
		n, err := r.Read(buf)
		seen = append(seen, buf[:n]...)
		if w, h, ok := pgsCanvas(seen); ok {
			return w, h
		}
		if err != nil {
			break
		}
	}
	return 0, 0
}

// pgsCanvas reads the canvas size from the first presentation segment (0x16)
// of a .sup stream: "PG", two 4-byte times, type, 2-byte length, data.
func pgsCanvas(b []byte) (w, h int, ok bool) {
	for len(b) >= 13 && b[0] == 'P' && b[1] == 'G' {
		size := int(binary.BigEndian.Uint16(b[11:13]))
		if b[10] == 0x16 {
			if len(b) < 17 {
				break
			}
			w, h = int(binary.BigEndian.Uint16(b[13:15])), int(binary.BigEndian.Uint16(b[15:17]))
			return w, h, w > 0 && h > 0
		}
		if len(b) < 13+size {
			break
		}
		b = b[13+size:]
	}
	return 0, 0, false
}

// streamSize is the size a VobSub or DVB track declares, 0, 0 when it does not
// or runs out of time. An error means the run failed.
func (s *Service) streamSize(ctx context.Context, t *Subtitle, file, sel string) (int, int, error) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	args := []string{"-v", "error"}
	if t.Sidecar != "" {
		args = append(args, t.sidecarArgs()...)
	}
	args = append(args, "-select_streams", sel, "-show_entries", "stream=width,height", "-of", "csv=p=0", file)
	out, err := exec.CommandContext(ctx, s.FFprobe, args...).Output()
	if err != nil {
		if ctx.Err() != nil {
			return 0, 0, nil
		}
		return 0, 0, err
	}
	line, _, _ := strings.Cut(strings.TrimSpace(string(out)), "\n")
	ws, hs, _ := strings.Cut(line, ",")
	w, errW := strconv.Atoi(ws)
	h, errH := strconv.Atoi(strings.TrimSuffix(hs, ","))
	if errors.Join(errW, errH) != nil {
		return 0, 0, nil
	}
	return w, h, nil
}
