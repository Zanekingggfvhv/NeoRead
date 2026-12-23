package neoread

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestPDFTextFallbackExtractsSamplePages(t *testing.T) {
	path := filepath.Join("../../../web/public/samples/reading-notes.pdf")
	manifest, err := extractPDFTextManifest(path, 0, 0)
	if err != nil {
		t.Fatal(err)
	}
	if manifest.Pages < 1 {
		t.Fatalf("pages = %d", manifest.Pages)
	}
	if len(manifest.Blocks) != manifest.Pages {
		t.Fatalf("blocks = %d, pages = %d", len(manifest.Blocks), manifest.Pages)
	}
	found := false
	for _, block := range manifest.Blocks {
		if !blockIDPattern.MatchString(block.ID) {
			t.Fatalf("block id %q", block.ID)
		}
		if block.Text != "" {
			found = true
		}
	}
	if !found {
		t.Fatal("sample PDF text layer was empty")
	}
	if !strings.Contains(manifest.Blocks[0].Text, "Reading with a question") {
		t.Fatalf("expected sample title in text layer, got %q", manifest.Blocks[0].Text)
	}
}

func TestPDFTextFallbackChapterRange(t *testing.T) {
	path := filepath.Join("../../../web/public/samples/reading-notes.pdf")
	manifest, err := extractPDFTextManifest(path, 1, 1)
	if err != nil {
		t.Fatal(err)
	}
	if len(manifest.ParsedPages) != 1 || manifest.ParsedPages[0] != 1 {
		t.Fatalf("parsedPages = %v", manifest.ParsedPages)
	}
	if len(manifest.Blocks) != 1 || manifest.Blocks[0].Page != 1 {
		t.Fatalf("blocks = %+v", manifest.Blocks)
	}
}

func TestRunLayoutUsesTextFallbackWhenProcessorMissing(t *testing.T) {
	s := testServer(t)
	t.Setenv("NEOREAD_NODE", "")
	t.Setenv("NEOREAD_PROCESSOR", "")
	t.Setenv("NEOREAD_PDF_TEXT_FALLBACK", "1")
	id := "fallback-document"
	if err := os.MkdirAll(filepath.Join(s.Store.Root, "papers"), 0700); err != nil {
		t.Fatal(err)
	}
	src := filepath.Join("../../../web/public/samples/reading-notes.pdf")
	data, err := os.ReadFile(src)
	if err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(s.Store.File(Document{ID: id, Type: "pdf"}), data, 0600); err != nil {
		t.Fatal(err)
	}
	work := filepath.Join(s.Store.Root, "work")
	if err = s.runLayout(context.Background(), Document{ID: id, Type: "pdf"}, work, 0, 0, &Processing{DocumentID: id}); err != nil {
		t.Fatal(err)
	}
	manifest, _, err := readLayoutFile(filepath.Join(work, "manifest.json"))
	if err != nil {
		t.Fatal(err)
	}
	if manifest.Pages < 1 || len(manifest.Blocks) < 1 {
		t.Fatalf("manifest = %+v", manifest)
	}
}

func TestRunLayoutKeepsDesktopErrorWithoutFallback(t *testing.T) {
	s := testServer(t)
	t.Setenv("NEOREAD_NODE", "")
	t.Setenv("NEOREAD_PROCESSOR", "")
	t.Setenv("NEOREAD_PDF_TEXT_FALLBACK", "0")
	err := s.runLayout(context.Background(), Document{ID: "missing-processor"}, filepath.Join(s.Store.Root, "work"), 0, 0, nil)
	if err == nil {
		t.Fatal("expected processor error")
	}
	if errorKind(err) != ErrorLocalParse {
		t.Fatalf("kind = %s", errorKind(err))
	}
}
