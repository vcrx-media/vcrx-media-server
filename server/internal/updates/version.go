package updates

import (
	"regexp"
	"strconv"
	"strings"
)

// version is a release's number: major.minor.patch, and what follows a
// hyphen for a prerelease (0.6.0-rc.1).
type version struct {
	num [3]int
	pre string
}

var (
	versionRE = regexp.MustCompile(`^v?(\d{1,6})\.(\d{1,6})\.(\d{1,6})(?:-([0-9A-Za-z][0-9A-Za-z.-]{0,40}))?$`)
	// describeRE is what git describe adds for a build some commits after a
	// tag (v0.5.1-3-g1a2b3c4). Such a build is newer than its tag.
	describeRE = regexp.MustCompile(`-\d+-g[0-9a-f]{7,40}(-dirty)?$`)
)

func parseVersion(s string) (version, bool) {
	m := versionRE.FindStringSubmatch(s)
	if m == nil {
		return version{}, false
	}
	v := version{pre: m[4]}
	for i := range v.num {
		v.num[i], _ = strconv.Atoi(m[i+1])
	}
	return v, true
}

// parseInstalled reads the running server's version. A build made from a
// commit after a release counts as that release.
func parseInstalled(s string) (version, bool) {
	return parseVersion(strings.TrimSuffix(describeRE.ReplaceAllString(s, ""), "-dirty"))
}

// compare orders versions as semantic versioning does: a prerelease comes
// before its release, numbers inside one compare as numbers.
func (v version) compare(o version) int {
	for i := range v.num {
		if v.num[i] != o.num[i] {
			return sign(v.num[i] - o.num[i])
		}
	}
	switch {
	case v.pre == o.pre:
		return 0
	case v.pre == "":
		return 1
	case o.pre == "":
		return -1
	}
	a, b := strings.Split(v.pre, "."), strings.Split(o.pre, ".")
	for i := range min(len(a), len(b)) {
		if a[i] == b[i] {
			continue
		}
		x, xerr := strconv.Atoi(a[i])
		y, yerr := strconv.Atoi(b[i])
		switch {
		case xerr == nil && yerr == nil:
			return sign(x - y)
		case xerr == nil:
			return -1
		case yerr == nil:
			return 1
		}
		return strings.Compare(a[i], b[i])
	}
	return sign(len(a) - len(b))
}

func sign(n int) int { return max(-1, min(1, n)) }
