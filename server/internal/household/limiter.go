package household

import (
	"strconv"
	"strings"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
)

// PIN attempt limits per window. A PIN is four to eight digits, so the
// address limit is tight. The profile's LAN bucket is shared by every device
// at home, so it is wider, as #35 widens the sign-in limiter's LAN account
// bucket: otherwise one device failing five times would keep the right PIN
// out on every other device. Away (off the LAN, Tailscale included) nobody
// should be guessing, so that bucket is as tight as the address.
const (
	PINAddressLimit    = 5
	PINLANProfileLimit = 25
	PINAwayLimit       = 5
	PINWindow          = 15 * time.Minute
)

// Bucket is one counter a PIN attempt is charged to.
type Bucket struct {
	Key   string
	Limit int
}

// AddressBucket, LANProfileBucket and AwayProfileBucket are the buckets a PIN
// attempt counts against. The address key is the sign-in limiter's IPKey.
func AddressBucket(ipKey string) Bucket { return Bucket{"pinaddr:" + ipKey, PINAddressLimit} }

func LANProfileBucket(id int64) Bucket {
	return Bucket{"pinlan:" + strconv.FormatInt(id, 10), PINLANProfileLimit}
}

func AwayProfileBucket(id int64) Bucket {
	return Bucket{"pinaway:" + strconv.FormatInt(id, 10), PINAwayLimit}
}

// Limiter counts PIN attempts in a sliding window. It is the sign-in
// limiter (auth.Limiter) with a limit per bucket, so PINs get the same
// attempt rules as passwords: Take records an attempt in one locked step with
// the check, before the PIN is hashed, so concurrent wrong PINs cannot all
// pass the check while each is hashed; the attempt then ends as a failure or
// is refunded by its own id; and Reset never forgets a guess still running.
type Limiter struct{ l *auth.Limiter }

func NewLimiter(window time.Duration) *Limiter {
	return &Limiter{auth.NewLimiterFunc(window, bucketLimit)}
}

// key is the bucket's limiter key. It carries the bucket's limit, so the
// limiter needs no table of limits that would outlive the bucket's entries.
func (b Bucket) key() string { return strconv.Itoa(b.Limit) + "|" + b.Key }

func bucketLimit(key string) int {
	n, _, _ := strings.Cut(key, "|")
	limit, err := strconv.Atoi(n)
	if err != nil {
		return 1 // not a bucket key: never reached, but refuse rather than allow
	}
	return limit
}

func keys(buckets []Bucket) []string {
	out := make([]string, len(buckets))
	for i, b := range buckets {
		out[i] = b.key()
	}
	return out
}

// Take charges one attempt to every bucket, or to none when any is full, in
// which case it returns false and how long until the fullest one frees a slot.
// End a taken attempt with Failed (a wrong PIN) or Refund (anything else).
func (l *Limiter) Take(buckets ...Bucket) (*auth.Attempt, bool, time.Duration) {
	return l.l.Take(keys(buckets)...)
}

// Allowed reports whether Take would succeed, recording nothing. It must
// never gate an attempt on its own: that is the race Take exists to close.
func (l *Limiter) Allowed(buckets ...Bucket) bool {
	for _, k := range keys(buckets) {
		if ok, _ := l.l.Allowed(k); !ok {
			return false
		}
	}
	return true
}

// Reset clears a bucket's failures, as when an admin sets a new PIN or the
// right PIN arrives from away. Attempts still running stay counted, and count
// as failures if they fail.
func (l *Limiter) Reset(b Bucket) { l.l.Reset(b.key()) }
