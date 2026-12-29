package remote

import (
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/invites"
)

// CodeTTL is how long a TV's pairing code works.
const CodeTTL = 5 * time.Minute

// ErrBadCode covers unknown, expired and used codes alike.
var ErrBadCode = errors.New("no TV is showing that code")

// TVIdentity is the sign-in a code was made for.
type TVIdentity struct {
	Session auth.SessionKey
	UserID  int64
}

// Codes are the pairing codes TVs are showing: in memory only and only as
// hashes, one per TV, used once.
type Codes struct {
	Now func() time.Time

	mu sync.Mutex
	m  map[auth.SessionKey]code // by TV sign-in
}

type code struct {
	hash    [sha256.Size]byte
	tv      TVIdentity
	expires time.Time
}

func (c *Codes) now() time.Time {
	if c.Now != nil {
		return c.Now()
	}
	return time.Now()
}

// New makes the code a TV shows, replacing any it had.
func (c *Codes) New(tv TVIdentity) (string, error) {
	plain, err := invites.NewUserCode()
	if err != nil {
		return "", err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.m == nil {
		c.m = map[auth.SessionKey]code{}
	}
	now := c.now()
	for id, x := range c.m {
		if !now.Before(x.expires) {
			delete(c.m, id)
		}
	}
	c.m[tv.Session] = code{hash: sha256.Sum256([]byte(plain)), tv: tv, expires: now.Add(CodeTTL)}
	return plain, nil
}

// Look says whose TV shows a typed code and leaves the code as it is, so that
// a phone that may not pair does not use up the code on someone else's TV.
func (c *Codes) Look(typed string) (TVIdentity, error) { return c.find(typed, false) }

// Use spends a typed code and says whose TV shows it.
func (c *Codes) Use(typed string) (TVIdentity, error) { return c.find(typed, true) }

// find compares every live code, in constant time, whether or not one has
// matched already.
func (c *Codes) find(typed string, spend bool) (TVIdentity, error) {
	h := sha256.Sum256([]byte(invites.NormalizeCode(typed)))
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.now()
	var found *TVIdentity
	for _, x := range c.m {
		if subtle.ConstantTimeCompare(h[:], x.hash[:]) == 1 && now.Before(x.expires) {
			found = &x.tv
		}
	}
	if found == nil {
		return TVIdentity{}, ErrBadCode
	}
	if spend {
		delete(c.m, found.Session)
	}
	return *found, nil
}

// Drop forgets the code a TV shows, if any.
func (c *Codes) Drop(session auth.SessionKey) {
	c.mu.Lock()
	defer c.mu.Unlock()
	delete(c.m, session)
}
