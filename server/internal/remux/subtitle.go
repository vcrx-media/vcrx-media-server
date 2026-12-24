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
	"math"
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

// sidecarFormat names the demuxer for a sidecar, so ffmpeg never guesses one
// from what the file holds.
func (t *Subtitle) sidecarFormat() string {
	if t.Codec == pgsCodec {
		return "sup"
	}
	return "vobsub"
}

// inputArgs open the input the subtitle is read from, for a stream of path
// starting at startMs.
func (t *Subtitle) inputArgs(path string, startMs int64) []string {
	var a []string
	start := float64(startMs) / 1000
	switch {
	case t.Sidecar != "":
		// A sidecar is small, so all of it is read and its times are moved.
		a = append(a, "-itsoffset", seconds(t.StartSec-start))
	case startMs > 0:
		from := math.Max(0, start-subtitleLead.Seconds())
		// Not accurate: ffmpeg would drop the cue that starts before the video.
		a = append(a, "-itsoffset", seconds(from-start), "-noaccurate_seek", "-ss", seconds(from))
	}
	if t.CanvasWidth > 0 && t.CanvasHeight > 0 {
		a = append(a, "-canvas_size", fmt.Sprintf("%dx%d", t.CanvasWidth, t.CanvasHeight))
	}
	if t.Sidecar != "" {
		return append(a, "-f", t.sidecarFormat(), "-i", t.Sidecar)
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
// that a cue in what were the black bars is still seen. A small canvas of a
// different width (a DVD's, on an upscaled file) has pixels that are not
// square and is stretched over the video instead.
func subtitleFrame(v Video) (w, h int) {
	w, h = v.SrcWidth, v.SrcHeight
	cw, ch := v.Subtitle.CanvasWidth, v.Subtitle.CanvasHeight
	if w <= 0 || h <= 0 || cw <= 0 || ch <= 0 || (cw < 1280 && cw != w) {
		return w, h
	}
	even := func(x int) int { return (x + 1) / 2 * 2 }
	if w*ch > h*cw {
		return w, max(h, even(w*ch/cw))
	}
	return max(w, even(h*cw/ch)), h
}

// canvasTries bounds each look for a subtitle's first packet, which reads on
// to the next cue.
const canvasTries = 5 * time.Second

// InspectSubtitle fills in what drawing t needs to know, for a stream of path
// starting at startMs: a sidecar's first cue, and the canvas size. A PGS track
// states its size only in its packets; one that cannot be read in time is
// taken to be a Blu-ray's 1920x1080.
func (s *Service) InspectSubtitle(ctx context.Context, path string, t *Subtitle, startMs int64) error {
	file, sel := path, strconv.Itoa(t.Index)
	if t.Sidecar != "" {
		file, sel = t.Sidecar, "s:0"
		start, err := s.startTime(ctx, "-f", t.sidecarFormat(), file)
		if err != nil {
			return fmt.Errorf("read subtitle file: %w", err)
		}
		t.StartSec = start
	}
	if t.Codec != pgsCodec {
		t.CanvasWidth, t.CanvasHeight = s.streamSize(ctx, t, file, sel)
		return nil
	}
	from := []float64{0}
	if t.Sidecar == "" && startMs > 0 {
		from = []float64{math.Max(0, float64(startMs)/1000-subtitleLead.Seconds()), 0}
	}
	for _, at := range from {
		c, cancel := context.WithTimeout(ctx, canvasTries)
		args := []string{"-nostdin", "-hide_banner", "-loglevel", "error", "-ss", seconds(at)}
		if t.Sidecar != "" {
			args = append(args, "-f", "sup")
			sel = "0"
		}
		// A few packets: MPEG-TS hands the parts of one cue over separately.
		args = append(args, "-i", file, "-map", "0:"+sel, "-c", "copy", "-frames:s", "8", "-f", "sup", "pipe:1")
		out, _ := exec.CommandContext(c, s.FFmpeg, args...).Output()
		cancel()
		if w, h, ok := pgsCanvas(out); ok {
			t.CanvasWidth, t.CanvasHeight = w, h
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
	}
	t.CanvasWidth, t.CanvasHeight = 1920, 1080
	return nil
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

// streamSize is the size a VobSub or DVB track declares, 0, 0 when it does not.
func (s *Service) streamSize(ctx context.Context, t *Subtitle, file, sel string) (int, int) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	args := []string{"-v", "error"}
	if t.Sidecar != "" {
		args = append(args, "-f", t.sidecarFormat())
	}
	args = append(args, "-select_streams", sel, "-show_entries", "stream=width,height", "-of", "csv=p=0", file)
	out, err := exec.CommandContext(ctx, s.FFprobe, args...).Output()
	if err != nil {
		return 0, 0
	}
	line, _, _ := strings.Cut(strings.TrimSpace(string(out)), "\n")
	ws, hs, _ := strings.Cut(line, ",")
	w, errW := strconv.Atoi(ws)
	h, errH := strconv.Atoi(strings.TrimSuffix(hs, ","))
	if errors.Join(errW, errH) != nil {
		return 0, 0
	}
	return w, h
}
