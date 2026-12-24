package rendercache

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestLastSkipsWhatIsNotAFinishedCopy(t *testing.T) {
	dir := t.TempDir()
	prefix := filepath.Join(dir, "poster-"+Hash("a"))
	for _, name := range []string{
		"poster-" + Hash("a") + "-" + Hash("v") + ".jpg.tmp.jpg",
		"poster-" + Hash("a") + "-" + Hash("v") + ".jpg.fail",
		"poster-" + Hash("b") + "-" + Hash("v") + ".jpg",
	} {
		if err := os.WriteFile(filepath.Join(dir, name), nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if got := Last(prefix); got != "" {
		t.Fatalf("Last = %s, want none", got)
	}
}

func TestTheNewestCopyIsServedAndOnlyOlderOnesGo(t *testing.T) {
	dir := t.TempDir()
	prefix := filepath.Join(dir, "poster-"+Hash("a"))
	var copies []string
	for i, v := range []string{"one", "two", "three"} {
		p := prefix + "-" + Hash(v) + ".jpg"
		if err := os.WriteFile(p, nil, 0o600); err != nil {
			t.Fatal(err)
		}
		at := time.Now().Add(time.Duration(i-3) * time.Hour)
		if err := os.Chtimes(p, at, at); err != nil {
			t.Fatal(err)
		}
		copies = append(copies, p)
	}
	if got := Last(prefix); got != copies[2] {
		t.Fatalf("Last = %s, want the newest %s", got, copies[2])
	}
	// Superseding by the middle one leaves what was rendered after it.
	Supersede(prefix, copies[1])
	for i, want := range []bool{false, true, true} {
		if _, err := os.Stat(copies[i]); (err == nil) != want {
			t.Errorf("copy %d: kept %v, want %v", i, err == nil, want)
		}
	}
}
