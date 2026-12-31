package remote

import (
	"errors"
	"slices"
	"time"
)

const (
	maxID     = 64
	maxTracks = 100
	maxLabel  = 100
)

// State is what a TV reports: all of it, each time.
type State struct {
	// Connection is the one the TV's stream was given in hello. A report from
	// an earlier connection is refused.
	Connection string `json:"connection"`
	// Seq rises with every report on a connection, so one overtaken on the
	// way is ignored.
	Seq int64 `json:"seq"`
	// Can lists the commands the TV can carry out now.
	Can      []string  `json:"can"`
	Volume   *Level    `json:"volume"`
	Playback *Playback `json:"playback"`
}

type Level struct {
	Level int  `json:"level"`
	Muted bool `json:"muted"`
}

// Playback is what the TV is playing. It carries no title: SessionID is the
// VCRX playback session, and the server reads the title from that itself and
// shows it only to controllers that may see it.
type Playback struct {
	// ID is the TV's own name for this playback, new for each one it starts.
	ID         string  `json:"id"`
	SessionID  string  `json:"session_id"`
	State      string  `json:"state"`
	PositionMs int64   `json:"position_ms"`
	DurationMs int64   `json:"duration_ms"`
	Audio      []Track `json:"audio"`
	Subtitles  []Track `json:"subtitles"`
	// Skip is "intro" or "credits" while the TV offers to skip it.
	Skip string `json:"skip"`
	// JustThis is what the open command said, so that a move keeps it.
	JustThis bool `json:"just_this"`
}

type Track struct {
	ID       string `json:"id"`
	Label    string `json:"label"`
	Selected bool   `json:"selected"`
}

var playStates = []string{"playing", "paused", "buffering"}

// Validate checks a report and drops commands this server does not know, so a
// newer TV app still works.
func (st *State) Validate() error {
	st.Can = keep(st.Can, func(c string) bool { return slices.Contains(allTypes, c) })
	if st.Volume != nil && (st.Volume.Level < 0 || st.Volume.Level > 100) {
		return errors.New("volume level is 0 to 100")
	}
	p := st.Playback
	if p == nil {
		return nil
	}
	if p.ID == "" || len(p.ID) > maxID || len(p.SessionID) > maxID {
		return errors.New("playback needs an id of at most 64 characters")
	}
	if !slices.Contains(playStates, p.State) {
		return errors.New("playback state must be playing, paused or buffering")
	}
	if p.PositionMs < 0 || p.PositionMs > maxPosition || p.DurationMs < 0 || p.DurationMs > maxPosition {
		return errors.New("position or duration out of range")
	}
	if p.Skip != "" && p.Skip != "intro" && p.Skip != "credits" {
		return errors.New("skip must be intro or credits")
	}
	for _, ts := range [][]Track{p.Audio, p.Subtitles} {
		if len(ts) > maxTracks {
			return errors.New("too many tracks")
		}
		for _, t := range ts {
			if t.ID == "" || len(t.ID) > maxID || len(t.Label) > maxLabel*4 {
				return errors.New("a track needs an id and a short label")
			}
		}
	}
	return nil
}

// Report is a TV's last state and when it arrived.
type Report struct {
	State
	At time.Time
	// ItemID is the title SessionID plays, 0 for anything that is not a movie
	// or an episode of this server's own.
	ItemID int64
}

// PositionAt is where playback is at now, going by the last report.
func (r Report) PositionAt(now time.Time) int64 {
	p := r.Playback
	if p == nil {
		return 0
	}
	pos := p.PositionMs
	if p.State == "playing" {
		pos += max(0, now.Sub(r.At).Milliseconds())
	}
	if p.DurationMs > 0 {
		pos = min(pos, p.DurationMs)
	}
	return pos
}
