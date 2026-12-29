package catalog

import (
	"slices"
	"strings"
)

// kidsCeiling is the rating ceiling of the kids audience: a kid's profile's.
const kidsCeiling = "PG"

// familyTier is the highest known rating for the family audience: PG-13 and
// TV-14 (policy.ContentRatingRank).
const familyTier = 2

// nostalgicYears is how old a title is before it counts as nostalgic.
const nostalgicYears = 20

// moodRule says which genres suit a mood. A title suits it with any of fits;
// also counts a little more; not counts against it. Genres are all a mood is
// judged by, so a reason never claims more than "Comedy, for something funny".
type moodRule struct {
	phrase          string
	fits, also, not []string
}

var moods = map[string]moodRule{
	"funny": {"something funny", []string{"Comedy"}, []string{"Animation", "Family", "Romance"}, []string{"Horror", "War"}},
	"relaxing": {"something relaxing", []string{"Comedy", "Family", "Animation", "Music", "Documentary", "Romance"}, nil,
		[]string{"Horror", "Thriller", "War", "Crime", "Action"}},
	"exciting":    {"something exciting", []string{"Action", "Adventure"}, []string{"Science Fiction", "Thriller", "Fantasy", "Sport"}, []string{"Documentary"}},
	"emotional":   {"something emotional", []string{"Drama", "Romance"}, []string{"Family", "Biography", "Music"}, []string{"Action", "Horror"}},
	"suspenseful": {"something suspenseful", []string{"Thriller", "Mystery", "Horror"}, []string{"Crime"}, []string{"Comedy", "Family"}},
	"thought_provoking": {"something thought-provoking", []string{"Documentary", "History", "Biography", "Science Fiction", "Mystery"},
		[]string{"Drama", "War"}, []string{"Action"}},
	// Judged by its year, not its genres.
	"nostalgic": {phrase: "something nostalgic"},
	// Suits everything, in a wider shuffle.
	"surprise": {phrase: "a surprise"},
}

// audiences nudges a few genres up for who is watching. It is only a nudge:
// kids and family also have a rating limit, which is what protects them.
var audiences = map[string][]string{
	"two":     {"Romance", "Comedy", "Drama", "Mystery"},
	"friends": {"Comedy", "Action", "Horror", "Thriller", "Adventure"},
	"family":  {"Family", "Animation", "Adventure", "Comedy"},
	"kids":    {"Family", "Animation", "Kids"},
}

// genreNames are other sources' names for a genre.
var genreNames = map[string]string{
	"sci-fi": "Science Fiction", "scifi": "Science Fiction", "science-fiction": "Science Fiction",
	"biopic": "Biography", "musical": "Music", "sports": "Sport", "children": "Kids", "suspense": "Thriller",
}

// plainGenres are a title's genres as picks names them: TMDb's joined ones for
// TV ("Action & Adventure") split, and one name for each.
func plainGenres(raw []string) []string {
	var out []string
	for _, joined := range raw {
		for _, g := range strings.Split(joined, "&") {
			g = strings.TrimSpace(g)
			if name, ok := genreNames[strings.ToLower(g)]; ok {
				g = name
			}
			if g != "" && !strings.EqualFold(g, "TV Movie") && !hasGenre(out, g) {
				out = append(out, g)
			}
		}
	}
	return out
}

func hasGenre(genres []string, g string) bool {
	return slices.ContainsFunc(genres, func(have string) bool { return strings.EqualFold(have, g) })
}

// shared are the genres of list a title has, in list's order.
func shared(genres, list []string) []string {
	var out []string
	for _, g := range list {
		if hasGenre(genres, g) {
			out = append(out, g)
		}
	}
	return out
}
