package neoread

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"time"
	"unicode"
)

const androidOCREngine = "mlkit"

type androidOCRBounds struct {
	X      float64 `json:"x"`
	Y      float64 `json:"y"`
	Width  float64 `json:"width"`
	Height float64 `json:"height"`
}

type androidOCRLine struct {
	Text   string           `json:"text"`
	Bounds androidOCRBounds `json:"bounds"`
}

type androidOCRBlock struct {
	Text   string           `json:"text"`
	Bounds androidOCRBounds `json:"bounds"`
	Lines  []androidOCRLine `json:"lines"`
}

type androidOCRPage struct {
	Page   int               `json:"page"`
	Width  float64           `json:"width"`
	Height float64           `json:"height"`
	Blocks []androidOCRBlock `json:"blocks"`
}

func envDisabled(name string) bool {
	switch strings.ToLower(strings.TrimSpace(os.Getenv(name))) {
	case "0", "false", "off", "no":
		return true
	}
	return false
}

func runningOnAndroid() bool {
	return runtime.GOOS == "android" || os.Getenv("NEOREAD_PLATFORM") == "android"
}

func androidOCRConfigured() bool {
	if envDisabled("NEOREAD_OCR") || envDisabled("NEOREAD_ANDROID_OCR") {
		return false
	}
	return strings.TrimSpace(os.Getenv("NEOREAD_ANDROID_OCR_URL")) != "" &&
		strings.TrimSpace(os.Getenv("NEOREAD_ANDROID_OCR_TOKEN")) != ""
}

func paddleOCRModelsSupported() bool {
	return ocrRuntimeSupported() && !runningOnAndroid()
}

func pageBodyCharacters(text string) int {
	n := 0
	for _, r := range text {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			n++
		}
	}
	return n
}

func (s *Server) androidOCRCachePath(documentID string, page int) string {
	return filepath.Join(s.Store.Root, "cache", documentID, "ocr", fmt.Sprintf("p%d.json", page))
}

func fileSHA256(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	sum := sha256.New()
	if _, err = io.Copy(sum, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(sum.Sum(nil)), nil
}

type androidOCRCache struct {
	Hash   string         `json:"hash"`
	Engine string         `json:"engine"`
	Page   androidOCRPage `json:"page"`
}

func (s *Server) readAndroidOCRCache(documentID, hash string, page int) (androidOCRPage, bool) {
	raw, err := os.ReadFile(s.androidOCRCachePath(documentID, page))
	if err != nil {
		return androidOCRPage{}, false
	}
	var cached androidOCRCache
	if json.Unmarshal(raw, &cached) != nil || cached.Hash != hash || cached.Engine != androidOCREngine || cached.Page.Page != page {
		return androidOCRPage{}, false
	}
	return cached.Page, true
}

func (s *Server) writeAndroidOCRCache(documentID, hash string, page androidOCRPage) error {
	dir := filepath.Join(s.Store.Root, "cache", documentID, "ocr")
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	body, err := json.Marshal(androidOCRCache{Hash: hash, Engine: androidOCREngine, Page: page})
	if err != nil {
		return err
	}
	path := s.androidOCRCachePath(documentID, page.Page)
	part := path + ".part"
	if err = os.WriteFile(part, body, 0600); err != nil {
		return err
	}
	return os.Rename(part, path)
}

func requestAndroidOCR(ctx context.Context, path string, page int) (androidOCRPage, error) {
	var result androidOCRPage
	payload, err := json.Marshal(map[string]any{"path": path, "page": page})
	if err != nil {
		return result, err
	}
	url := strings.TrimRight(strings.TrimSpace(os.Getenv("NEOREAD_ANDROID_OCR_URL")), "/") + "/v1/ocr"
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(payload))
	if err != nil {
		return result, err
	}
	req.Header.Set("Authorization", "Bearer "+strings.TrimSpace(os.Getenv("NEOREAD_ANDROID_OCR_TOKEN")))
	req.Header.Set("Content-Type", "application/json")
	client := &http.Client{Timeout: 90 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return result, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return result, err
	}
	if resp.StatusCode != http.StatusOK {
		return result, fmt.Errorf("android ocr status %d", resp.StatusCode)
	}
	if err = json.Unmarshal(body, &result); err != nil {
		return result, err
	}
	if result.Page != 0 && result.Page != page {
		return result, errors.New("android ocr page mismatch")
	}
	result.Page = page
	return result, nil
}

func clampOCRBounds(b androidOCRBounds) pdfPageBounds {
	x, y := b.X, b.Y
	w, h := b.Width, b.Height
	if x < 0 {
		x = 0
	}
	if y < 0 {
		y = 0
	}
	if w < 0 {
		w = 0
	}
	if h < 0 {
		h = 0
	}
	if x > 1 {
		x = 1
	}
	if y > 1 {
		y = 1
	}
	if x+w > 1 {
		w = 1 - x
	}
	if y+h > 1 {
		h = 1 - y
	}
	return pdfPageBounds{X: x, Y: y, Width: w, Height: h}
}

func androidOCRBlocks(page int, result androidOCRPage) []PDFBlock {
	blocks := make([]PDFBlock, 0, len(result.Blocks))
	for i, block := range result.Blocks {
		text := strings.TrimSpace(block.Text)
		lines := make([]pdfOCRLine, 0, len(block.Lines))
		for _, line := range block.Lines {
			value := strings.TrimSpace(line.Text)
			if value == "" {
				continue
			}
			lines = append(lines, pdfOCRLine{Text: value, Bounds: clampOCRBounds(line.Bounds)})
			if text == "" {
				text = value
			} else if !strings.Contains(text, value) {
				text += "\n" + value
			}
		}
		if text == "" && len(lines) == 0 {
			continue
		}
		blocks = append(blocks, PDFBlock{
			ID:       fmt.Sprintf("p%d-b%d", page, i+1),
			Page:     page,
			Label:    "text",
			Bounds:   clampOCRBounds(block.Bounds),
			Text:     text,
			OCR:      true,
			OCRLines: lines,
		})
	}
	return blocks
}

func (s *Server) applyAndroidOCR(ctx context.Context, d Document, manifest *layoutManifest) {
	if !androidOCRConfigured() || d.Type != "pdf" {
		return
	}
	path := s.Store.File(d)
	hash, err := fileSHA256(path)
	if err != nil {
		s.diagnosticEvent(slog.LevelWarn, "android_ocr.hash_failed", "documentId", d.ID, "errorCode", "read")
		return
	}
	started := time.Now()
	recognized, cached, failed := 0, 0, 0
	pages := map[int]string{}
	for _, block := range manifest.Blocks {
		pages[block.Page] += block.Text
	}
	replaced := map[int][]PDFBlock{}
	for page, text := range pages {
		if err := ctx.Err(); err != nil {
			return
		}
		if pageBodyCharacters(text) >= scanBodyCharacters {
			continue
		}
		result, hit := s.readAndroidOCRCache(d.ID, hash, page)
		if hit {
			cached++
			s.diagnosticEvent(slog.LevelInfo, "android_ocr.cache_hit", "documentId", d.ID, "page", page, "engine", androidOCREngine)
		} else {
			pageStarted := time.Now()
			result, err = requestAndroidOCR(ctx, path, page)
			if err != nil {
				failed++
				s.diagnosticEvent(slog.LevelError, "android_ocr.page_failed", "documentId", d.ID, "page", page, "errorCode", "ocr", "durationMs", time.Since(pageStarted).Milliseconds())
				continue
			}
			if writeErr := s.writeAndroidOCRCache(d.ID, hash, result); writeErr != nil {
				s.diagnosticEvent(slog.LevelWarn, "android_ocr.cache_save_failed", "documentId", d.ID, "page", page, "errorCode", "save")
			}
			recognized++
			s.diagnosticEvent(slog.LevelInfo, "android_ocr.page_complete", "documentId", d.ID, "page", page, "blocks", len(result.Blocks), "durationMs", time.Since(pageStarted).Milliseconds())
		}
		blocks := androidOCRBlocks(page, result)
		if len(blocks) == 0 {
			continue
		}
		replaced[page] = blocks
	}
	if len(replaced) == 0 {
		s.diagnosticEvent(slog.LevelInfo, "android_ocr.parse_complete", "documentId", d.ID, "recognized", recognized, "cached", cached, "failed", failed, "durationMs", time.Since(started).Milliseconds())
		return
	}
	kept := make([]PDFBlock, 0, len(manifest.Blocks))
	seen := map[int]bool{}
	for _, block := range manifest.Blocks {
		if next, ok := replaced[block.Page]; ok {
			if !seen[block.Page] {
				kept = append(kept, next...)
				seen[block.Page] = true
			}
			continue
		}
		kept = append(kept, block)
	}
	manifest.Blocks = kept
	if recognized+cached > 0 {
		manifest.Warnings = []string{"已使用本机离线文字识别处理扫描页。"}
	} else if failed == 0 {
		manifest.Warnings = []string{"已使用 PDF 文字层作为正文。"}
	}
	s.diagnosticEvent(slog.LevelInfo, "android_ocr.parse_complete", "documentId", d.ID, "recognized", recognized, "cached", cached, "failed", failed, "durationMs", time.Since(started).Milliseconds())
}
