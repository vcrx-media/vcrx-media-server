package live

import (
	"context"
	"database/sql"
	"errors"
	"strings"
	"testing"
	"time"
)

// #189: the timing cases from the #188 reviews.

// Edit holds the source before it reads the provider, so an edit queued
// behind a read starts from what is stored when it runs: here another edit
// changed the guide link while this one waited, and this one (a limit only)
// keeps that link rather than write the old one back.
func TestEditReadsTheProviderOnceItHoldsTheSource(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	g := newRig(t)
	p := newFakeProvider(t)
	id, err := g.r.Add(ctx, Provider{Name: "Harbor", Playlist: p.playlistURL(), Guide: p.guideURL(), MaxStreams: 1})
	if err != nil {
		t.Fatal(err)
	}
	release, err := g.r.hold(ctx, id) // a read of the source is running
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	two := 2
	go func() { done <- g.r.Edit(ctx, id, ProviderEdit{MaxStreams: &two}) }()
	time.Sleep(100 * time.Millisecond)
	select {
	case err := <-done:
		t.Fatalf("the edit did not wait for the read: %v", err)
	default:
	}
	var waiting int
	if err := g.s.DB.QueryRow(`SELECT max_streams FROM live_sources WHERE id = ?`, id).Scan(&waiting); err != nil || waiting != 1 {
		t.Fatalf("the edit wrote (limit %d, %v) while the source was held", waiting, err)
	}
	// Another edit's guide link, saved while this one waited.
	newGuide := p.guideURL() + "?v=2"
	if _, err := g.s.DB.Exec(`UPDATE live_sources SET guide_url = ? WHERE id = ?`, newGuide, id); err != nil {
		t.Fatal(err)
	}
	release()
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	var guide string
	var limit int
	if err := g.s.DB.QueryRow(`SELECT guide_url, max_streams FROM live_sources WHERE id = ?`, id).Scan(&guide, &limit); err != nil {
		t.Fatal(err)
	}
	if guide != newGuide || limit != 2 {
		t.Errorf("guide %q, limit %d; want the newer link kept and the limit 2", guide, limit)
	}
}

// Two renames onto one name at the same moment: the one that loses the race
// at the database is name_taken, not a server error.
func TestARenameThatLosesTheRaceIsNameTaken(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	g := newRig(t)
	p := newFakeProvider(t)
	if _, err := g.r.Add(ctx, Provider{Name: "Harbor", Playlist: p.playlistURL()}); err != nil {
		t.Fatal(err)
	}
	other, err := g.r.Add(ctx, Provider{Name: "Bay", Playlist: p.playlistURL()})
	if err != nil {
		t.Fatal(err)
	}
	// Past the name check, as when the other rename committed after it.
	if err := g.r.saveEdit(ctx, other, "Harbor", p.playlistURL(), sql.NullString{}, 0, false); !errors.Is(err, ErrNameTaken) {
		t.Errorf("rename onto a taken name at the database: %v, want ErrNameTaken", err)
	}
}

// A guide timeout recorded without the hold lands only if the guide has not
// moved on since the attempt began.
func TestALateGuideTimeoutKeepsNewerStatus(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	g := newRig(t)
	p := newFakeProvider(t)
	id, err := g.r.Add(ctx, Provider{Name: "Harbor", Playlist: p.playlistURL(), Guide: p.guideURL()})
	if err != nil {
		t.Fatal(err)
	}
	stamp, err := g.s.guideStamp(ctx, id)
	if err != nil {
		t.Fatal(err)
	}
	// A read landed since: a new refresh time.
	if _, err := g.s.DB.Exec(`UPDATE live_sources SET guide_refreshed_at = COALESCE(guide_refreshed_at, 0) + 1, guide_error = NULL WHERE id = ?`, id); err != nil {
		t.Fatal(err)
	}
	if err := g.s.guideFailedIf(ctx, id, stamp, "late timeout"); err != nil {
		t.Fatal(err)
	}
	if st := g.source(t, id); st.GuideError != nil {
		t.Errorf("a stale timeout overwrote a newer read: %q", *st.GuideError)
	}
	stamp, _ = g.s.guideStamp(ctx, id)
	if err := g.s.guideFailedIf(ctx, id, stamp, "timeout"); err != nil {
		t.Fatal(err)
	}
	if st := g.source(t, id); st.GuideError == nil || *st.GuideError != "timeout" {
		t.Errorf("a current timeout was not recorded: %v", st.GuideError)
	}
}

// A refresh that cannot get the source before its time runs out says so.
func TestARefreshThatTimesOutWaitingSaysSo(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	g := newRig(t)
	p := newFakeProvider(t)
	id, err := g.r.Add(ctx, Provider{Name: "Harbor", Playlist: p.playlistURL()})
	if err != nil {
		t.Fatal(err)
	}
	release, err := g.r.hold(ctx, id)
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	short, cancel := context.WithTimeout(ctx, 50*time.Millisecond)
	defer cancel()
	if err := g.r.Refresh(short, id); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("refresh behind a held source: %v", err)
	}
	if st := g.source(t, id); st.LastError == nil || !strings.Contains(*st.LastError, "still being read") {
		t.Errorf("last_error = %v, want the still-being-read note", st.LastError)
	}
}

// Remove waits for a read of the source that is running.
func TestRemoveWaitsForARunningRead(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	g := newRig(t)
	p := newFakeProvider(t)
	id, err := g.r.Add(ctx, Provider{Name: "Harbor", Playlist: p.playlistURL()})
	if err != nil {
		t.Fatal(err)
	}
	release, err := g.r.hold(ctx, id)
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	go func() { _, err := g.r.Remove(ctx, id); done <- err }()
	time.Sleep(100 * time.Millisecond)
	select {
	case err := <-done:
		t.Fatalf("Remove did not wait for the read: %v", err)
	default:
	}
	release()
	if err := <-done; err != nil {
		t.Fatal(err)
	}
}
