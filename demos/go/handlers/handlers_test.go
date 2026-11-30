package handlers_test

import (
	"net/http"
	"net/http/httptest"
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
