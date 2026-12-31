package remote

import (
	"errors"
	"slices"
	"time"
	"unicode/utf8"
)

// Commands a controller may send. A TV lists the ones it can carry out now in
// State.Can, and the server refuses the rest, so a new command never reaches
// an app that does not know it.
const (
	Open     = "open"     // item_id, position_ms, just_this: start a title
	Play     = "play"     // resume
	Pause    = "pause"    //
	Stop     = "stop"     //
	Seek     = "seek"     // position_ms
	SeekBy   = "seek_by"  // offset_ms, negative goes back
	Next     = "next"     // the next episode
	Skip     = "skip"     // the intro or credits playing now
	Audio    = "audio"    // track_id
	Subtitle = "subtitle" // track_id, "" for off
	Key      = "key"      // key: one press of the TV's own remote
	Text     = "text"     // text, for the TV's search
	Volume   = "volume"   // level (0 to 100), muted, or both
)

// onPlayback are the commands that act on what is playing. They name the
// playback they were meant for, so a press that arrives after the film ended
// never pauses the next one.
var onPlayback = []string{Play, Pause, Stop, Seek, SeekBy, Next, Skip, Audio, Subtitle}

// blind are the playback commands left to a controller that may not be told
// what is playing: plain transport, nothing that shows a place or a track.
var blind = []string{Play, Pause, Stop, SeekBy, Next}

var keys = []string{"up", "down", "left", "right", "select", "back", "home"}

var allTypes = append([]string{Open, Key, Text, Volume}, onPlayback...)

// OnPlayback reports whether a command acts on what is playing.
func OnPlayback(kind string) bool { return slices.Contains(onPlayback, kind) }

// NoBrowsing is what is left of can for a controller that may not see all the
// TV can: no moving about its screens and no typing into its search.
func NoBrowsing(can []string) []string {
	return keep(can, func(c string) bool { return !Browses(c) })
}

// Browses reports whether a command moves about the TV's own screens.
func Browses(kind string) bool { return kind == Key || kind == Text }

// Blind is what is left of can for a controller that may not know the title.
func Blind(can []string) []string {
	return keep(can, func(c string) bool { return !OnPlayback(c) || slices.Contains(blind, c) })
}

func keep(in []string, ok func(string) bool) []string {
	out := []string{}
	for _, c := range in {
		if ok(c) {
			out = append(out, c)
		}
	}
	return out
}

const (
	// MaxCommandAge is the furthest ahead a command's expiry may be.
	MaxCommandAge = 30 * time.Second
	maxText       = 200
	maxPosition   = int64(7 * 24 * time.Hour / time.Millisecond)
)

// Command is one press on a controller. The controller picks ID and ExpiresAt
// (server time, Unix milliseconds); the TV sees the same command with an ID of
// the server's own.
type Command struct {
	ID         string `json:"id"`
	Type       string `json:"type"`
	ExpiresAt  int64  `json:"expires_at"`
	PlaybackID string `json:"playback_id,omitempty"`
	ItemID     int64  `json:"item_id,omitempty"`
	PositionMs *int64 `json:"position_ms,omitempty"`
	// JustThis: nothing starts by itself before or after the title, because it was
	// picked for more people than the TV's profile.
	JustThis bool    `json:"just_this,omitempty"`
	OffsetMs int64   `json:"offset_ms,omitempty"`
	TrackID  *string `json:"track_id,omitempty"`
	Key      string  `json:"key,omitempty"`
	Text     string  `json:"text,omitempty"`
	Level    *int    `json:"level,omitempty"`
	Muted    *bool   `json:"muted,omitempty"`
	// Pairing is what it was sent through, for the server only: a command that
	// waited is dropped when its pairing has ended meanwhile.
	Pairing int64 `json:"-"`
}

// only is the command with nothing in it but what its type uses, so that what
// Validate checked is all that is kept and sent.
func (c Command) only() Command {
	out := Command{ID: c.ID, Type: c.Type, ExpiresAt: c.ExpiresAt, Pairing: c.Pairing}
	if OnPlayback(c.Type) {
		out.PlaybackID = c.PlaybackID
	}
	switch c.Type {
	case Open:
		out.ItemID, out.PositionMs, out.JustThis = c.ItemID, c.PositionMs, c.JustThis
	case Seek:
		out.PositionMs = c.PositionMs
	case SeekBy:
		out.OffsetMs = c.OffsetMs
	case Audio, Subtitle:
		out.TrackID = c.TrackID
	case Key:
		out.Key = c.Key
	case Text:
		out.Text = c.Text
	case Volume:
		out.Level, out.Muted = c.Level, c.Muted
	}
	return out
}

// Validate checks a command's shape. Its errors never repeat what was typed.
func (c Command) Validate() error {
	if len(c.ID) < 8 || len(c.ID) > 64 {
		return errors.New("id must be 8 to 64 characters, new for every command")
	}
	if c.ExpiresAt <= 0 {
		return errors.New("expires_at is required, in server time")
	}
	if !slices.Contains(allTypes, c.Type) {
		return errors.New("unknown command type")
	}
	if OnPlayback(c.Type) && c.PlaybackID == "" {
		return errors.New("playback_id is required: name the playback this is for")
	}
	if c.PositionMs != nil && (*c.PositionMs < 0 || *c.PositionMs > maxPosition) {
		return errors.New("position_ms is out of range")
	}
	switch c.Type {
	case Open:
		if c.ItemID <= 0 {
			return errors.New("item_id is required")
		}
	case Seek:
		if c.PositionMs == nil {
			return errors.New("position_ms is required")
		}
	case SeekBy:
		if c.OffsetMs == 0 || c.OffsetMs < -maxPosition || c.OffsetMs > maxPosition {
			return errors.New("offset_ms is required")
		}
	case Audio:
		if c.TrackID == nil || *c.TrackID == "" || len(*c.TrackID) > maxID {
			return errors.New("track_id is required")
		}
	case Subtitle:
		if c.TrackID == nil || len(*c.TrackID) > maxID {
			return errors.New("track_id is required, empty for off")
		}
	case Key:
		if !slices.Contains(keys, c.Key) {
			return errors.New("unknown key")
		}
	case Text:
		if c.Text == "" || utf8.RuneCountInString(c.Text) > maxText {
			return errors.New("text must be 1 to 200 characters")
		}
	case Volume:
		if (c.Level == nil && c.Muted == nil) || (c.Level != nil && (*c.Level < 0 || *c.Level > 100)) {
			return errors.New("volume needs a level from 0 to 100, muted, or both")
		}
	}
	return nil
}
