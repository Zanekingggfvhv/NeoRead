package neoread

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"runtime"
	"strings"

	"github.com/ledongthuc/pdf"
)

const pdfTextFallbackWarning = "当前设备未启用桌面版面识别与 OCR，已使用 PDF 文字层作为正文。扫描件可能无法提取文字。"

func pdfTextFallbackEnabled() bool {
	switch strings.ToLower(strings.TrimSpace(os.Getenv("NEOREAD_PDF_TEXT_FALLBACK"))) {
	case "1", "true", "yes":
		return true
	case "0", "false", "no":
		return false
	}
	return runtime.GOOS == "android"
}

// writePDFTextFallback publishes a layout manifest from the PDF text layer.
// Android and other hosts without the Node processor use this so reading,
// search and translation still have paragraph blocks.
func (s *Server) writePDFTextFallback(ctx context.Context, d Document, work string, from, to int, p *Processing) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	if err := os.RemoveAll(work); err != nil {
		return generationError(ErrorSave, "无法清理未完成的解析")
	}
	if err := os.MkdirAll(work, 0700); err != nil {
		return generationError(ErrorSave, "无法保存解析附件")
	}
	manifest, err := extractPDFTextManifest(s.Store.File(d), from, to)
	if err != nil {
		return generationError(ErrorLocalParse, "无法读取 PDF 文字层")
	}
	s.applyAndroidOCR(ctx, d, &manifest)
	body, err := json.Marshal(manifest)
	if err != nil {
		return err
	}
	if err = os.WriteFile(filepath.Join(work, "manifest.json"), body, 0600); err != nil {
		return generationError(ErrorSave, "无法保存解析附件")
	}
	if p != nil {
		p.PagesTotal = manifest.Pages
		if from > 0 {
			p.PagesDone = min(to, manifest.Pages)
		} else {
			p.PagesDone = manifest.Pages
		}
		if androidOCRConfigured() && len(manifest.Warnings) > 0 {
			p.Warning = manifest.Warnings[0]
		} else {
			p.Warning = pdfTextFallbackWarning
		}
		_ = s.Store.saveProcessing(*p)
	}
	s.diagnosticEvent(slog.LevelInfo, "pdf.parse.text_fallback", "documentId", d.ID, "pages", manifest.Pages, "fromPage", from, "toPage", to, "blocks", len(manifest.Blocks))
	return nil
}

func extractPDFTextManifest(path string, from, to int) (layoutManifest, error) {
	var manifest layoutManifest
	file, reader, err := pdf.Open(path)
	if err != nil {
		return manifest, err
	}
	defer file.Close()
	defer func() {
		if recover() != nil {
			err = errors.New("malformed PDF")
		}
	}()
	pages := reader.NumPage()
	if pages < 1 {
		return manifest, errors.New("PDF has no pages")
	}
	start, end := 1, pages
	if from > 0 {
		start = from
		end = to
		if start < 1 {
			start = 1
		}
		if end > pages {
			end = pages
		}
		if start > end {
			return manifest, errors.New("invalid page range")
		}
	}
	manifest.Metadata = map[string]any{}
	manifest.Pages = pages
	manifest.Warnings = []string{pdfTextFallbackWarning}
	if from > 0 {
		for page := start; page <= end; page++ {
			manifest.ParsedPages = append(manifest.ParsedPages, page)
		}
	}
	for page := start; page <= end; page++ {
		if pageErr := extractPDFPageBlocks(reader, page, &manifest); pageErr != nil {
			manifest.IncompletePages = append(manifest.IncompletePages, page)
			manifest.Blocks = append(manifest.Blocks, PDFBlock{
				ID:     fmt.Sprintf("p%d-b1", page),
				Page:   page,
				Label:  "text",
				Bounds: pdfPageBounds{X: 0.08, Y: 0.08, Width: 0.84, Height: 0.84},
			})
		}
	}
	return manifest, err
}

func extractPDFPageBlocks(reader *pdf.Reader, pageNumber int, manifest *layoutManifest) (err error) {
	defer func() {
		if recover() != nil {
			err = errors.New("malformed PDF page")
		}
	}()
	page := reader.Page(pageNumber)
	if page.V.IsNull() {
		return errors.New("missing page")
	}
	text, textErr := pdfPageText(page)
	if textErr != nil {
		return textErr
	}
	manifest.Blocks = append(manifest.Blocks, PDFBlock{
		ID:     fmt.Sprintf("p%d-b1", pageNumber),
		Page:   pageNumber,
		Label:  "text",
		Bounds: pdfPageBounds{X: 0.08, Y: 0.08, Width: 0.84, Height: 0.84},
		Text:   text,
	})
	return nil
}

func pdfPageText(page pdf.Page) (string, error) {
	rows, err := page.GetTextByRow()
	if err != nil {
		plain, plainErr := page.GetPlainText(nil)
		return strings.TrimSpace(plain), plainErr
	}
	lines := make([]string, 0, len(rows))
	for _, row := range rows {
		parts := make([]string, 0, len(row.Content))
		for _, item := range row.Content {
			if value := strings.TrimSpace(item.S); value != "" {
				parts = append(parts, value)
			}
		}
		if len(parts) > 0 {
			lines = append(lines, strings.Join(parts, " "))
		}
	}
	return strings.TrimSpace(strings.Join(lines, "\n")), nil
}
