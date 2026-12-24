package rendercache

import (
	"os"
	"path/filepath"
	"testing"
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
