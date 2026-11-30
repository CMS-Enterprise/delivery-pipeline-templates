package handlers

import (
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
)

// The handlers load templates from ./templates, relative to the app root.
func newHandler(t *testing.T) *TemplateHandler {
	t.Helper()
	t.Chdir("..")
	if _, err := os.Stat("templates"); err != nil {
		t.Fatalf("templates directory not found: %v", err)
	}
	h, err := NewTemplateHandler()
	if err != nil {
		t.Fatalf("NewTemplateHandler: %v", err)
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
	h := newHandler(t)
	cases := []struct {
		name    string
		handler http.HandlerFunc
		path    string
		want    string
		notWant string
	}{
		{"home", h.Home, "/", "<h1>The Future of Healthcare is Robotic</h1>", "<h1>About RoboCare Health</h1>"},
		{"about", h.About, "/about", "<h1>About RoboCare Health</h1>", "<h1>The Future of Healthcare is Robotic</h1>"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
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
	h := newHandler(t)
	if code, _ := get(t, h.Home, "/missing"); code != http.StatusNotFound {
		t.Errorf("GET /missing: status %d, want 404", code)
	}
}

func TestHealth(t *testing.T) {
	code, body := get(t, Health, "/health")
	if code != http.StatusOK || !strings.Contains(body, `"status":"ok"`) {
		t.Errorf("GET /health: %d %q", code, body)
	}
}
