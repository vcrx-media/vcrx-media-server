package catalog

import (
	"cmp"
	"fmt"
	"slices"
	"strconv"
	"strings"
)

// maxReasons is how many reasons a pick shows: the ones that counted most.
const maxReasons = 3

// reasons says why a title was picked. Each is a fact score counted, or a
// choice the title was checked against, and nothing the data does not show:
// what the caller "watched" is what this server saw them watch.
func (p *picker) reasons(t *pickTitle, who person) []PickReason {
	type weighed struct {
		PickReason
		weight int
	}
	var all []weighed
	add := func(weight int, kind, text string) {
		all = append(all, weighed{PickReason{Kind: kind, Text: text}, weight})
	}
	w := &p.want
	ep := p.opened[t.id].ep
	touched := p.past.touched.has(t.film)

	if w.Audience == "kids" {
		add(100, "audience", "Rated "+p.opened[t.id].rating)
	}
	switch {
	case ep != nil && ep.played:
		add(90, "again", "You have watched every episode")
	case ep != nil && p.started(t):
		add(90, "next", "The next episode of a show you started")
	case ep == nil && p.isNextFilm(t):
		add(90, "next", "The next film in a series you started")
	case ep == nil && p.past.finished.has(t.film):
		add(90, "again", "You have finished it before")
	case touched:
		add(30, "started", "You have started it before")
	}
	rule := moods[w.Mood]
	if fits := shared(t.genres, rule.fits); len(fits) > 0 {
		add(40+ptsMood*len(fits), "mood", strings.Join(fits[:min(2, len(fits))], " and ")+", for "+rule.phrase)
	} else if w.Mood == "nostalgic" && p.isNostalgic(t) {
		add(60, "mood", "From "+strconv.FormatInt(t.film.year.Int64, 10))
	}
	if l := p.likeness[t.id]; l.score > 0 {
		text := "Shares genres with "
		switch {
		case l.inSeries:
			text = "From the same film series as "
		case who.kind == "director":
			text = "Directed by " + who.name + ", like "
		case who.kind == "actor":
			text = "With " + who.name + ", like "
		}
		add(20+ptsAlike*min(l.score, maxAlike), "alike", text+l.title+", which you watched")
	}
	if t.score >= goodScore {
		add(15+int((t.score-5)*ptsRating), "rating", fmt.Sprintf("Rated %.1f on %s", t.score, t.scoreFrom))
	}
	if w.MaxMinutes > 0 {
		ms := p.opened[t.id].runtimeMs
		if ep != nil {
			ms = ep.runtimeMs
		}
		add(45, "time", runtimeText(ms)+", inside your limit")
	}
	if len(t.genres) == 0 && t.score == 0 {
		add(30, "unknown", "Little is known about it: no genres or rating")
	}
	if !touched {
		text := "You have not watched it"
		if ep != nil && ep.first {
			text = "New to you, from the first episode"
		}
		add(12, "new", text)
	}
	slices.SortStableFunc(all, func(a, b weighed) int { return cmp.Compare(b.weight, a.weight) })
	out := []PickReason{}
	for _, r := range all[:min(maxReasons, len(all))] {
		out = append(out, r.PickReason)
	}
	return out
}

func runtimeText(ms int64) string {
	m := (ms + 59_999) / 60_000 // up, so a title never reads shorter than it is
	if m < 60 {
		return fmt.Sprintf("%d min", m)
	}
	return fmt.Sprintf("%d h %d min", m/60, m%60)
}

func relaxedText(choice string, w PicksQuery) string {
	switch choice {
	case "decade":
		return "Nothing from the " + decadeName(w.Decade) + " fits, so these are from any year."
	case "min_rating":
		return "Nothing rated " + strconv.FormatFloat(w.MinRating, 'f', -1, 64) + " or higher fits, so these may be rated lower or not at all."
	case "hide_recent":
		return "Only titles you watched lately fit, so these include them."
	case "mood":
		return "Nothing " + strings.TrimPrefix(moods[w.Mood].phrase, "something ") + " fits, so these are for any mood."
	case "genre":
		return "Nothing in " + w.Genre + " fits, so these are from any genre."
	case "unfinished":
		return "Nothing you have started has a next one that fits, so these include new starts."
	case "seen":
		if w.Seen == "again" {
			return "Nothing you have finished fits, so these include titles you have not."
		}
		return "Nothing you have not watched fits, so these include titles you have."
	default:
		if w.Kind == "movie" {
			return "No movie fits, so these include TV episodes."
		}
		return "No TV episode fits, so these include movies."
	}
}

func emptyText(why string, w PicksQuery) string {
	switch why {
	case "ran_out":
		return "That is everything that fits. Start again to see them once more."
	case "time":
		return "Nothing here is known to be under " + strconv.Itoa(w.MaxMinutes) + " minutes. Try a longer time."
	case "audience":
		if w.Audience == "kids" {
			return "Nothing that fits has a rating for kids (PG or milder)."
		}
		return "Everything that fits is rated above PG-13."
	case "dismissed":
		return "You have dismissed everything that fits. Take one back to see it again."
	case "together":
		return "Nothing that fits is open to everyone you picked."
	case "gone":
		return "These titles can no longer be picked. Show others, or change your choices."
	}
	return "There is nothing here to pick from yet."
}

// whyEmpty finds what left nothing, by lifting one limit at a time. It only
// words the answer: nothing found this way is offered.
func (p *picker) whyEmpty(together bool) (string, error) {
	drop := map[string]bool{}
	for _, choice := range relaxOrder {
		drop[choice] = true
	}
	for _, limit := range []struct {
		why  string
		on   bool
		lift func(*picker)
	}{
		{"time", p.want.MaxMinutes > 0, func(l *picker) { l.want.MaxMinutes = 0 }},
		{"dismissed", true, func(l *picker) { l.past.dismissed = filmSet{} }},
		{"audience", p.want.Audience == "family", func(l *picker) { l.want.Audience = "" }},
	} {
		if !limit.on {
			continue
		}
		lifted := *p
		limit.lift(&lifted)
		lifted.rank()
		if ok, err := lifted.any(drop); ok || err != nil {
			return limit.why, err
		}
	}
	switch {
	case p.want.Audience == "kids":
		return "audience", nil
	case together:
		return "together", nil
	}
	return "nothing", nil
}
