package catalog

import "database/sql"

// filmID is what tells one title's copies from another title. title is lower
// case. kind may be left empty where every title is of one kind.
type filmID struct {
	kind        string
	tmdb, year  sql.NullInt64
	imdb, title string
}

// filmSet holds titles, and answers for any copy of them. Two items are copies
// when they share a TMDb or IMDb id, or, where either has no TMDb id, the title
// and year. Related's query leaves out the anchor's copies by the same rule.
type filmSet struct {
	tmdb map[filmID]bool
	imdb map[string]bool
	// named holds every title's name and year, unmatched those of titles with
	// no TMDb id.
	named, unmatched map[filmID]bool
}

func (f filmID) byTMDb() filmID { return filmID{kind: f.kind, tmdb: f.tmdb} }
func (f filmID) byName() filmID { return filmID{kind: f.kind, title: f.title, year: f.year} }

func (s *filmSet) add(f filmID) {
	if s.named == nil {
		s.tmdb, s.imdb, s.named, s.unmatched = map[filmID]bool{}, map[string]bool{}, map[filmID]bool{}, map[filmID]bool{}
	}
	s.named[f.byName()] = true
	if f.tmdb.Valid {
		s.tmdb[f.byTMDb()] = true
	} else {
		s.unmatched[f.byName()] = true
	}
	if f.imdb != "" {
		s.imdb[f.imdb] = true
	}
}

func (s *filmSet) has(f filmID) bool {
	if f.imdb != "" && s.imdb[f.imdb] {
		return true
	}
	if f.tmdb.Valid {
		return s.tmdb[f.byTMDb()] || s.unmatched[f.byName()]
	}
	return s.named[f.byName()]
}
