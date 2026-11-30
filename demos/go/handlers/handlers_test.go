package handlers_test

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"jason.castonguay/handlers"
)

const (
	homeHeading  = "<h1>The Future of Healthcare is Robotic</h1>"
	aboutHeading = "<h1>About RoboCare Health</h1>"
)

func newHandler(t *testing.T) *handlers.TemplateHandler {
	t.Helper()
	h, err := handlers.NewTemplateHandlerFromDir("../templates")
	if err != nil {
		t.Fatalf("NewTemplateHandlerFromDir: %v", err)
	}
	return h
}

func get(t *testing.T, handler http.HandlerFunc, path string) (int, string) {
	t.Helper()
	rec := httptest.NewRecorder()
	handler(rec, httptest.NewRequest(http.MethodGet, path, nil))
	return rec.Code, rec.Body.String()
}

// Each page must render its own content block, not whichever page's block
// was parsed last.
func TestPagesRenderTheirOwnContent(t *testing.T) {
	t.Parallel()
	h := newHandler(t)
	cases := []struct {
		name    string
		handler http.HandlerFunc
		path    string
		want    string
		notWant string
	}{
		{"home", h.Home, "/", homeHeading, aboutHeading},
		{"about", h.About, "/about", aboutHeading, homeHeading},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			code, body := get(t, c.handler, c.path)
			if code != http.StatusOK {
				t.Fatalf("GET %s: status %d", c.path, code)
			}
			if !strings.Contains(body, c.want) {
				t.Errorf("GET %s: body lacks %q", c.path, c.want)
			}
			if strings.Contains(body, c.notWant) {
				t.Errorf("GET %s: body has another page's %q", c.path, c.notWant)
			}
		})
	}
}

func TestUnknownPathIsNotFound(t *testing.T) {
	t.Parallel()
	h := newHandler(t)
	if code, _ := get(t, h.Home, "/missing"); code != http.StatusNotFound {
		t.Errorf("GET /missing: status %d, want 404", code)
	}
}

func TestHealth(t *testing.T) {
	t.Parallel()
	code, body := get(t, handlers.Health, "/health")
	if code != http.StatusOK || !strings.Contains(body, `"status":"ok"`) {
		t.Errorf("GET /health: %d %q", code, body)
	}
}

func TestOtherPathsAreNotFound(t *testing.T) {
	t.Parallel()
	h := newHandler(t)
	cases := []struct {
		name    string
		handler http.HandlerFunc
		path    string
	}{
		{"about", h.About, "/about/extra"},
		{"health", handlers.Health, "/healthz"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			if code, _ := get(t, c.handler, c.path); code != http.StatusNotFound {
				t.Errorf("GET %s: status %d, want 404", c.path, code)
			}
		})
	}
}

// NewTemplateHandler reads ./templates, which the handlers package directory
// does not have, so it reports the parse error rather than a nil handler.
func TestNewTemplateHandlerReportsMissingTemplates(t *testing.T) {
	t.Parallel()
	if h, err := handlers.NewTemplateHandler(); err == nil {
		t.Errorf("NewTemplateHandler in handlers/: got %v, want an error", h)
	}
}

func TestMissingPageIsAnError(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	writeFile(t, dir, "layout.html", `{{define "layout"}}{{template "content" .}}{{end}}`)
	writeFile(t, dir, "home.html", `{{define "content"}}home{{end}}`)
	if _, err := handlers.NewTemplateHandlerFromDir(dir); err == nil {
		t.Error("NewTemplateHandlerFromDir without about.html: want an error")
	}
}

// A page that fails to execute is a 500, not a partial 200.
func TestRenderFailureIsServerError(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	writeFile(t, dir, "layout.html", `{{define "layout"}}{{template "content" .}}{{end}}`)
	writeFile(t, dir, "home.html", `{{define "content"}}home{{end}}`)
	writeFile(t, dir, "about.html", `{{template "undefined" .}}`)
	h, err := handlers.NewTemplateHandlerFromDir(dir)
	if err != nil {
		t.Fatalf("NewTemplateHandlerFromDir: %v", err)
	}
	if code, _ := get(t, h.About, "/about"); code != http.StatusInternalServerError {
		t.Errorf("GET /about with a broken page: status %d, want 500", code)
	}
}

func writeFile(t *testing.T, dir, name, body string) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o600); err != nil {
		t.Fatalf("write %s: %v", name, err)
	}
}
