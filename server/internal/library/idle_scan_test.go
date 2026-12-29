package library

import (
	"fmt"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/db/dbtest"
)

// sampleFiles are n videos: films in folders of their own, with a subtitle and
// a poster, or shows of ten episodes.
func sampleFiles(kind string, n int) map[string]string {
	files := map[string]string{}
	for i := range n {
		if kind == KindShow {
			show := fmt.Sprintf("Show %03d", i/10)
			files[fmt.Sprintf("%s/Season 1/%s S01E%02d.mkv", show, show, i%10+1)] = ""
			continue
		}
		film := fmt.Sprintf("Film %04d (2001)", i)
		files[film+"/"+film+".mkv"] = ""
		files[film+"/"+film+".en.srt"] = "x"
		files[film+"/poster.jpg"] = "x"
	}
	return files
}

// The scheduled scan mostly finds nothing new. It must then probe no file, and
// ask the database no more for a large library than for a small one.
func TestIdleScanCostsTheSameForMoreFiles(t *testing.T) {
	for _, kind := range []string{KindMovie, KindShow} {
		t.Run(kind, func(t *testing.T) {
			idle := func(files int) int {
				e := newEnv(t, kind, "folder", sampleFiles(kind, files))
				e.scan(Options{})
				if e.pr.total() != files {
					t.Fatalf("the first scan probed %d files, want %d", e.pr.total(), files)
				}
				e.clock.advance(time.Hour)
				conn, rec := dbtest.Record(t, e.db)
				e.sc.DB = conn
				run := rec.During(func() { e.scan(Options{Trigger: "schedule"}) })
				if n := e.pr.total() - files; n != 0 {
					t.Errorf("a scan that found nothing new probed %d files", n)
				}
				return len(run)
			}
			small, large := idle(40), idle(160)
			if small == 0 {
				t.Fatal("no statement was recorded: this test checks nothing")
			}
			if large != small {
				t.Errorf("%d statements for 160 files, %d for 40", large, small)
			}
		})
	}
}

// A scan of 5,000 films on this machine's own disk that finds nothing new, for
// docs/PERFORMANCE.md. A network share is slower: the scan reads every folder.
//
//	go test ./internal/library -run '^$' -bench IdleScan -benchtime 10x
func BenchmarkIdleScan(b *testing.B) {
	e := newEnv(b, KindMovie, "folder", sampleFiles(KindMovie, 5000))
	e.scan(Options{})
	for b.Loop() {
		e.scan(Options{Trigger: "schedule"})
	}
}
