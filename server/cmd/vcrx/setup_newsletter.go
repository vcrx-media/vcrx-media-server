package main

import (
	"context"

	"github.com/pete-builds/vcrx-media-server/server/internal/newsletter"
)

// setupNewsletter starts the weekly newsletter.
func (s *server) setupNewsletter(ctx context.Context) {
	// The weekly newsletter checks once a minute whether its time has come; it
	// does nothing until switched on in Settings.
	s.api.Newsletter = &newsletter.Service{DB: s.db, Hooks: s.hooks, Log: s.log.With("component", "newsletter")}
	go s.api.Newsletter.Run(ctx)
}
