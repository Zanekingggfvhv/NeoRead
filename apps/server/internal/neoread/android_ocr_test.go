package neoread

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
)

func TestOCRRuntimeSupportedAndroidBridgeAndDesktop(t *testing.T) {
	t.Setenv("NEOREAD_OCR", "")
	t.Setenv("NEOREAD_PLATFORM", "")
	t.Setenv("NEOREAD_ANDROID_OCR", "")
	t.Setenv("NEOREAD_ANDROID_OCR_URL", "")
	t.Setenv("NEOREAD_ANDROID_OCR_TOKEN", "")
	if !ocrRuntimeSupported() {
		t.Fatal("desktop OCR runtime should stay enabled")
	}
	if !paddleOCRModelsSupported() {
		t.Fatal("desktop PaddleOCR download should stay enabled")
	}

	t.Setenv("NEOREAD_PLATFORM", "android")
	if ocrRuntimeSupported() {
		t.Fatal("Android without the OCR bridge should stay disabled")
	}
	t.Setenv("NEOREAD_ANDROID_OCR_URL", "http://127.0.0.1:9")
	t.Setenv("NEOREAD_ANDROID_OCR_TOKEN", "token")
	if !ocrRuntimeSupported() {
		t.Fatal("Android OCR should enable when the bridge is configured")
	}
	if paddleOCRModelsSupported() {
		t.Fatal("Android must not download desktop PaddleOCR models")
	}
	if !systemOCRAvailable() {
		t.Fatal("configured Android bridge should count as system OCR")
	}
	if engine := resolveOCREngine("android", "", true, false); engine != "system" {
		t.Fatalf("android engine = %s", engine)
	}

	t.Setenv("NEOREAD_ANDROID_OCR", "0")
	if ocrRuntimeSupported() || androidOCRConfigured() {
		t.Fatal("NEOREAD_ANDROID_OCR=0 should roll Android OCR back")
	}
}

func TestApplyOCRActionAndroidUsesSystemAndRejectsPaddle(t *testing.T) {
	s := ocrFixture(t)
	t.Setenv("NEOREAD_PLATFORM", "android")
	t.Setenv("NEOREAD_ANDROID_OCR_URL", "http://127.0.0.1:9")
	t.Setenv("NEOREAD_ANDROID_OCR_TOKEN", "token")
	status, code, message := s.applyOCRAction("download", "", "req")
	if code != 409 {
		t.Fatalf("download = %d %s %+v", code, message, status)
	}
	status, code, message = s.applyOCRAction("use-paddle", "", "req")
	if code != 409 {
		t.Fatalf("use-paddle = %d %s %+v", code, message, status)
	}
	status, code, message = s.applyOCRAction("use-system", "", "req")
	if code != 200 || status.Engine != "system" || !status.SystemAvailable || status.ModelState != "ready" {
		t.Fatalf("use-system = %d %s %+v", code, message, status)
	}
}

func TestAndroidOCRResponseMapsToLayoutBlocks(t *testing.T) {
	page := androidOCRPage{
		Page: 1,
		Blocks: []androidOCRBlock{{
			Text:   "扫描标题",
			Bounds: androidOCRBounds{X: 0.1, Y: 0.2, Width: 0.5, Height: 0.08},
			Lines: []androidOCRLine{{
				Text:   "扫描标题",
				Bounds: androidOCRBounds{X: 0.1, Y: 0.2, Width: 0.5, Height: 0.04},
			}},
		}},
	}
	blocks := androidOCRBlocks(1, page)
	if len(blocks) != 1 || !blocks[0].OCR || blocks[0].Text != "扫描标题" || len(blocks[0].OCRLines) != 1 {
		t.Fatalf("blocks = %+v", blocks)
	}
	if blocks[0].ID != "p1-b1" || blocks[0].OCRLines[0].Bounds.Width != 0.5 {
		t.Fatalf("mapped block = %+v", blocks[0])
	}
}

func TestAndroidOCRScannedPDFPersistsAcrossRestart(t *testing.T) {
	var calls atomic.Int32
	bridge := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/ocr" || r.Header.Get("Authorization") != "Bearer test-ocr" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var req struct {
			Path string `json:"path"`
			Page int    `json:"page"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&req); err != nil || req.Page < 1 || !strings.HasSuffix(req.Path, ".pdf") {
			http.Error(w, "bad request", http.StatusBadRequest)
			return
		}
		calls.Add(1)
		_ = json.NewEncoder(w).Encode(androidOCRPage{
			Page: req.Page,
			Blocks: []androidOCRBlock{{
				Text:   "Offline scan text",
				Bounds: androidOCRBounds{X: 0.12, Y: 0.18, Width: 0.7, Height: 0.06},
				Lines: []androidOCRLine{{
					Text:   "Offline scan text",
					Bounds: androidOCRBounds{X: 0.12, Y: 0.18, Width: 0.7, Height: 0.03},
				}},
			}},
		})
	}))
	t.Cleanup(bridge.Close)

	root := t.TempDir()
	store, err := OpenStore(root)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { store.DB.Close() })
	s := NewServer(store, "test-secret", "")
	t.Cleanup(s.Close)

	t.Setenv("NEOREAD_NODE", "")
	t.Setenv("NEOREAD_PROCESSOR", "")
	t.Setenv("NEOREAD_PDF_TEXT_FALLBACK", "1")
	t.Setenv("NEOREAD_PLATFORM", "android")
	t.Setenv("NEOREAD_ANDROID_OCR", "1")
	t.Setenv("NEOREAD_ANDROID_OCR_URL", bridge.URL)
	t.Setenv("NEOREAD_ANDROID_OCR_TOKEN", "test-ocr")

	id := "scan-document"
	if err = os.MkdirAll(filepath.Join(store.Root, "papers"), 0700); err != nil {
		t.Fatal(err)
	}
	doc := Document{ID: id, Type: "pdf"}
	if err = os.WriteFile(store.File(doc), testPDF(1), 0600); err != nil {
		t.Fatal(err)
	}
	work := filepath.Join(store.Root, "work")
	if err = s.runLayout(context.Background(), doc, work, 0, 0, &Processing{DocumentID: id}); err != nil {
		t.Fatal(err)
	}
	if calls.Load() != 1 {
		t.Fatalf("first parse OCR calls = %d", calls.Load())
	}
	if err = os.MkdirAll(filepath.Dir(s.analysisDir(id)), 0700); err != nil {
		t.Fatal(err)
	}
	if err = s.mergeLayout(id, work); err != nil {
		t.Fatal(err)
	}
	manifest, err := s.readLayout(id)
	if err != nil {
		t.Fatal(err)
	}
	if len(manifest.Blocks) != 1 || manifest.Blocks[0].Text != "Offline scan text" || !manifest.Blocks[0].OCR || len(manifest.Blocks[0].OCRLines) != 1 {
		t.Fatalf("persisted manifest = %+v", manifest.Blocks)
	}

	s.Close()
	restarted := NewServer(store, "test-secret", "")
	t.Cleanup(restarted.Close)
	loaded, err := restarted.readLayout(id)
	if err != nil {
		t.Fatal(err)
	}
	if len(loaded.Blocks) != 1 || loaded.Blocks[0].Text != "Offline scan text" {
		t.Fatalf("restart layout = %+v", loaded.Blocks)
	}
	if calls.Load() != 1 {
		t.Fatalf("restart re-read OCR backend: %d", calls.Load())
	}

	work2 := filepath.Join(store.Root, "work-again")
	if err = restarted.runLayout(context.Background(), doc, work2, 0, 0, &Processing{DocumentID: id}); err != nil {
		t.Fatal(err)
	}
	if calls.Load() != 1 {
		t.Fatalf("cached reparse called OCR again: %d", calls.Load())
	}
	again, _, err := readLayoutFile(filepath.Join(work2, "manifest.json"))
	if err != nil {
		t.Fatal(err)
	}
	if len(again.Blocks) != 1 || again.Blocks[0].Text != "Offline scan text" || !again.Blocks[0].OCR {
		t.Fatalf("cached manifest = %+v", again.Blocks)
	}
}

func TestDesktopPaddlePreferenceUnchangedWithoutAndroidBridge(t *testing.T) {
	t.Setenv("NEOREAD_PLATFORM", "")
	t.Setenv("NEOREAD_ANDROID_OCR_URL", "")
	t.Setenv("NEOREAD_ANDROID_OCR_TOKEN", "")
	if resolveOCREngine("linux", "paddle", false, true) != "paddle" {
		t.Fatal("desktop use-paddle path changed")
	}
	if resolveOCREngine("linux", "", false, false) != "none" {
		t.Fatal("desktop empty engine changed")
	}
	if resolveOCREngine("darwin", "", true, false) != "system" {
		t.Fatal("macOS system OCR path changed")
	}
}
