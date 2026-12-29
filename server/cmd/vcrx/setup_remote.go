package main

import "github.com/pete-builds/vcrx-media-server/server/internal/remote"

// setupRemote lets paired phones and browsers control TVs. It needs no stop
// here: api.Server ends its streams when the HTTP server starts to shut down,
// which would otherwise wait for them.
func (s *server) setupRemote() {
	s.api.Remotes, s.api.RemoteCodes, s.api.RemoteHub = &remote.Store{DB: s.db}, &remote.Codes{}, &remote.Hub{}
}
