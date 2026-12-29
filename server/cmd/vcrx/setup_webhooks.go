package main

import (
	"context"

	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/notify"
)

// setupWebhooks sends playback and new-title notices to the configured webhooks.
func (s *server) setupWebhooks() {
	cfg, log := s.cfg, s.log
	s.hooks = notify.New(cfg.WebhookURLs, cfg.WebhookEvents, cfg.ServerName, log.With("component", "webhooks"))
	if len(cfg.WebhookURLs) > 0 {
		s.playback.Notify = s.hooks.Send
		s.scanner.OnAdded = func(ctx context.Context, lib library.Library, run library.Run, idsAbove int64) {
			titles, err := library.AddedTitles(ctx, s.db, lib.ID, idsAbove)
			if err != nil || len(titles) == 0 {
				return
			}
			s.hooks.Send(notify.Notice{Event: notify.Added, Library: lib.Name, Titles: titles, Message: notify.AddedSummary(titles)})
		}
		log.Info("webhooks on", "count", len(cfg.WebhookURLs), "events", cfg.WebhookEvents)
	}
}
