// Package dbtest helps tests see what a call asks of the database: how many
// statements it runs, and how SQLite would answer each one. Those numbers are
// the same on every machine, so a test can hold them where it could not hold a
// time. Only tests import it.
package dbtest

import (
	"context"
	"database/sql"
	"database/sql/driver"
	"sync"
	"testing"
)

// Statement is one statement as the code ran it.
type Statement struct {
	SQL  string
	Args []any
}

// Recorder keeps every statement run through the connection Record made.
type Recorder struct {
	driver driver.Driver
	dsn    string
	conn   *sql.DB

	mu   sync.Mutex
	runs []Statement
}

// Record opens conn's database file a second time, through a connection that
// notes every statement on its way to SQLite. It lasts until the test ends.
func Record(t testing.TB, conn *sql.DB) (*sql.DB, *Recorder) {
	t.Helper()
	var file string
	if err := conn.QueryRow(`SELECT file FROM pragma_database_list WHERE name = 'main'`).Scan(&file); err != nil {
		t.Fatal(err)
	}
	// The settings db.Open uses that change what a statement does.
	r := &Recorder{driver: conn.Driver(), conn: conn,
		dsn: "file:" + file + "?_pragma=busy_timeout(10000)&_pragma=foreign_keys(1)&_pragma=synchronous(NORMAL)&_txlock=immediate"}
	recorded := sql.OpenDB(r)
	t.Cleanup(func() { _ = recorded.Close() })
	return recorded, r
}

// During runs f and returns the statements it ran.
func (r *Recorder) During(f func()) []Statement {
	r.mu.Lock()
	r.runs = nil
	r.mu.Unlock()
	f()
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.runs
}

func (r *Recorder) note(query string, args []driver.NamedValue) {
	s := Statement{SQL: query, Args: make([]any, len(args))}
	for i, a := range args {
		s.Args[i] = a.Value
	}
	r.mu.Lock()
	r.runs = append(r.runs, s)
	r.mu.Unlock()
}

// Plan is how SQLite would answer s: one line for each table or index it reads,
// such as "SEARCH i USING INDEX items_library_kind (library_id=?)".
func (r *Recorder) Plan(t testing.TB, s Statement) []string {
	t.Helper()
	rows, err := r.conn.Query("EXPLAIN QUERY PLAN "+s.SQL, s.Args...)
	if err != nil {
		t.Fatalf("plan of %s: %v", s.SQL, err)
	}
	defer func() { _ = rows.Close() }()
	var lines []string
	for rows.Next() {
		var id, parent, unused int
		var detail string
		if err := rows.Scan(&id, &parent, &unused, &detail); err != nil {
			t.Fatal(err)
		}
		lines = append(lines, detail)
	}
	if err := rows.Err(); err != nil {
		t.Fatal(err)
	}
	return lines
}

// Connect and Driver make Recorder a driver.Connector.
func (r *Recorder) Connect(context.Context) (driver.Conn, error) {
	c, err := r.driver.Open(r.dsn)
	if err != nil {
		return nil, err
	}
	return recordedConn{c, r}, nil
}

func (r *Recorder) Driver() driver.Driver { return r.driver }

// recordedConn passes everything on. A statement prepared by hand is not noted:
// only the IPTV guide's import does that.
type recordedConn struct {
	driver.Conn
	r *Recorder
}

func (c recordedConn) QueryContext(ctx context.Context, query string, args []driver.NamedValue) (driver.Rows, error) {
	c.r.note(query, args)
	return c.Conn.(driver.QueryerContext).QueryContext(ctx, query, args)
}

func (c recordedConn) ExecContext(ctx context.Context, query string, args []driver.NamedValue) (driver.Result, error) {
	c.r.note(query, args)
	return c.Conn.(driver.ExecerContext).ExecContext(ctx, query, args)
}

func (c recordedConn) BeginTx(ctx context.Context, opts driver.TxOptions) (driver.Tx, error) {
	return c.Conn.(driver.ConnBeginTx).BeginTx(ctx, opts)
}
