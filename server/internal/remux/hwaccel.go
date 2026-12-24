package remux

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

// Video conversion on Intel graphics, through VA-API. It is VA-API and not
// Quick Sync (h264_qsv) because one ffmpeg path then covers every chip from
// 2014 on: Quick Sync needs Intel's oneVPL runtime, which starts at Gen 12
// (2020), and the Media SDK runtime older chips need is not in Debian.
//
// It is off unless the owner names a device, and used only after a test encode
// on that device worked at startup. A conversion the chip fails before its
// first picture is out runs once more with libx264 (Stream and HLS.Start).

// hardware is a device whose test encode worked.
type hardware struct {
	device string
	// lowPower selects the chip's fixed-function encoder, the only one the
	// newest chips have.
	lowPower bool
}

// HardwareStatus is what an admin is shown about hardware conversion.
type HardwareStatus struct {
	Device string `json:"device"`
	Active bool   `json:"active"`
	// Reason says in plain words why the processor is used instead.
	Reason string `json:"reason,omitempty"`
}

// hardwareProbeTime is how long ProbeHardware may hold up the server's start.
const hardwareProbeTime = 10 * time.Second

// ProbeHardware runs a short test encode on device, with the arguments a real
// conversion uses, and turns hardware conversion on if it works. Call it
// before the first stream, and only when libx264 is there to fall back to.
func (s *Service) ProbeHardware(ctx context.Context, device string) HardwareStatus {
	ctx, cancel := context.WithTimeout(ctx, hardwareProbeTime)
	defer cancel()
	st := HardwareStatus{Device: device}
	f, err := os.OpenFile(device, os.O_RDWR, 0) //nolint:gosec // the operator chooses this path
	switch {
	case errors.Is(err, fs.ErrNotExist):
		st.Reason = "there is no graphics device at " + device + "; in Docker it has to be passed into the container"
		return st
	case errors.Is(err, fs.ErrPermission):
		st.Reason = "the server may not open " + device + "; its user has to be in the group that owns the device"
		return st
	case err != nil:
		st.Reason = "the graphics device cannot be opened: " + err.Error()
		return st
	}
	_ = f.Close()
	var failed error
	for _, lowPower := range []bool{false, true} {
		hw := &hardware{device: device, lowPower: lowPower}
		if err = s.testEncode(ctx, hw); err == nil {
			s.hw = hw
			st.Active = true
			return st
		}
		if ctx.Err() != nil {
			st.Reason = "the test encode on the graphics chip did not finish in time"
			return st
		}
		failed = errors.Join(failed, err)
	}
	st.Reason = "the test encode on the graphics chip failed: " + failed.Error()
	return st
}

// testEncode converts one second of a generated picture on hw. It returns when
// ctx ends even if ffmpeg does not: a process stuck in a hung driver cannot
// be killed, and must not keep the server from starting.
func (s *Service) testEncode(ctx context.Context, hw *hardware) error {
	args := append([]string{"-nostdin", "-hide_banner", "-loglevel", "error"}, hw.deviceArgs()...)
	args = append(args, "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=30:duration=1")
	args = append(args, s.hardwareVideoArgs(Video{SrcWidth: 1280, SrcHeight: 720, MaxWidth: 640, FPS: 30}, hw)...)
	args = append(args, "-f", "null", "-")
	done := make(chan error, 1)
	go func() {
		var stderr strings.Builder
		cmd := exec.CommandContext(ctx, s.FFmpeg, args...)
		cmd.Stderr = &limited{w: &stderr, n: 2000}
		err := cmd.Run()
		if msg := strings.TrimSpace(stderr.String()); err != nil && msg != "" {
			err = fmt.Errorf("%w: %s", err, msg)
		}
		done <- err
	}()
	select {
	case err := <-done:
		return err
	case <-ctx.Done():
		return ctx.Err()
	}
}

// hardwareFor returns the hardware a conversion runs on, or nil for the CPU.
// Every HDR source stays on the CPU: tone mapping there handles HDR10, HLG and
// untagged Dolby Vision alike, while Intel's own tone mapping takes only HDR10
// with mastering metadata, and only on some chips. So does one with a picture
// subtitle drawn into it, which the processor's filters do.
func (s *Service) hardwareFor(o Options) *hardware {
	if o.cpuOnly || o.Video == nil || o.Video.HDR != "" || o.Video.Subtitle != nil {
		return nil
	}
	return s.hw
}

// deviceArgs open the device for the filters and the encoder.
func (h *hardware) deviceArgs() []string {
	return []string{"-init_hw_device", "vaapi=va:" + h.device, "-filter_hw_device", "va"}
}

// decodeArgs decode on the chip the formats every supported Intel chip was
// built for: 8-bit H.264, and HEVC up to 10-bit. ffmpeg decodes on the CPU by
// itself when an older chip lacks one of them. Everything else (old broadcast
// and DVD formats, 10-bit H.264, AV1, an unknown depth) is decoded on the CPU
// and uploaded.
func (h *hardware) decodeArgs(v Video) []string {
	if (v.Codec == "h264" && v.BitDepth == 8) || (v.Codec == "hevc" && (v.BitDepth == 8 || v.BitDepth == 10)) {
		return []string{"-hwaccel", "vaapi", "-hwaccel_device", "va", "-hwaccel_output_format", "vaapi"}
	}
	return nil
}

// hardwareVideoArgs are videoArgs for the chip: the same size, bitrate cap,
// frame rate cap and keyframes. The filters take frames from either decoder:
// ones from the CPU are made 8-bit and uploaded, ones already on the chip pass
// through, and the chip scales and makes them 8-bit.
func (s *Service) hardwareVideoArgs(v Video, hw *hardware) []string {
	v = s.capped(v)
	fit, outH := scaleTo(v)
	a := []string{"-vf", "format=nv12|vaapi,hwupload,scale_vaapi=" + fit + ":format=nv12",
		"-c:v", "h264_vaapi", "-profile:v", "high"}
	if hw.lowPower {
		a = append(a, "-low_power", "1")
	}
	// The encoder has no CRF with a cap, so it aims below the cap instead.
	rate := videoBitrate(outH, v.MaxBitrate)
	a = append(a, "-rc_mode", "VBR", "-b:v", strconv.FormatInt(rate*3/5, 10))
	return append(a, rateAndKeyframeArgs(v, rate)...)
}

// pictureWriter holds back a stream until its first fragment with video in
// it. ffmpeg writes the MP4 header, and on failing even a fragment of audio
// alone, before the encoder has made a picture; holding those leaves nothing
// sent, so another ffmpeg can start the stream over.
type pictureWriter struct {
	w    io.Writer
	held []byte
	sent bool
}

func (p *pictureWriter) Write(b []byte) (int, error) {
	if p.sent {
		return p.w.Write(b)
	}
	p.held = append(p.held, b...)
	if !hasVideoFragment(p.held) {
		return len(b), nil
	}
	return len(b), p.release()
}

// release sends what is held.
func (p *pictureWriter) release() error {
	p.sent = true
	held := p.held
	p.held = nil
	if len(held) == 0 {
		return nil
	}
	_, err := p.w.Write(held)
	return err
}

// hasVideoFragment looks for a track fragment header (tfhd: four bytes of
// version and flags, then the track id) of track 1, which is always the video.
func hasVideoFragment(b []byte) bool {
	for {
		i := bytes.Index(b, []byte("tfhd"))
		if i < 0 || len(b) < i+12 {
			return false
		}
		if bytes.Equal(b[i+8:i+12], []byte{0, 0, 0, 1}) {
			return true
		}
		b = b[i+4:]
	}
}
