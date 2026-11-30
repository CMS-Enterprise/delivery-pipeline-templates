// Package handlers are the template handlers
package handlers

import (
	"html/template"
	"net/http"
	"path/filepath"
)

const contentType = "Content-Type"

// TemplateHandler serves the site's HTML pages.
type TemplateHandler struct {
	// One set per page. Every page defines "content", and in a single shared
	// set the last definition parsed wins, so each page would render it.
	pages map[string]*template.Template
}

// NewTemplateHandler parses the templates under ./templates.
func NewTemplateHandler() (*TemplateHandler, error) {
	return NewTemplateHandlerFromDir("templates")
}

// NewTemplateHandlerFromDir parses each page in dir together with the shared
// layout.
func NewTemplateHandlerFromDir(dir string) (*TemplateHandler, error) {
	layout := filepath.Join(dir, "layout.html")
	pages := []string{"home.html", "about.html"}
	parsed := make(map[string]*template.Template, len(pages))
	for _, page := range pages {
		tmpl, err := template.ParseFiles(layout, filepath.Join(dir, page))
		if err != nil {
			return nil, err
		}
		parsed[page] = tmpl
	}
	return &TemplateHandler{pages: parsed}, nil
}

// render executes a page, which invokes the layout with its own content.
func (h *TemplateHandler) render(w http.ResponseWriter, page, title string) {
	w.Header().Set(contentType, "text/html; charset=utf-8")
	err := h.pages[page].ExecuteTemplate(w, page, map[string]string{"PageTitle": title})
	if err != nil {
		http.Error(w, "Internal Server Error", http.StatusInternalServerError)
	}
}

// Health reports liveness for the pipeline's smoke test.
func Health(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/health" {
		http.NotFound(w, r)
		return
	}
	w.Header().Set(contentType, "application/json")
	_, _ = w.Write([]byte(`{"status":"ok"}`))
}

// Home is for home.html .
func (h *TemplateHandler) Home(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	h.render(w, "home.html", "Home")
}

// About is for about.html .
func (h *TemplateHandler) About(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/about" {
		http.NotFound(w, r)
		return
	}
	h.render(w, "about.html", "About")
}
