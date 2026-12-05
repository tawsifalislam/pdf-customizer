# Test data for the PDF Customizer app (v1.1)

`test-book-2pages.pdf` — image-only PDF (no embedded text), 2 pages:
page 1 Bangla, page 2 English. The text is original sentences written for
this test (not from any book), rendered with Noto Sans Bengali / DejaVu at
200 dpi — i.e. a stand-in for a scanned book, so the app's OCR can be
tested without using any copyrighted book.

Verified 2026-12-04 with system Tesseract 5.3.4 + the app's bundled
tessdata_fast files: Bangla page reads almost perfectly (ben+eng), both
raw and after the app's Otsu preprocessing replica. So the bundled
language data and the cleanup step are NOT the cause of the empty EPUB
on the user's phone — v1.1 adds diagnostics + a raw-image fallback
instead. See OcrEngine.kt.

`test-page-bangla.png` — the Bangla page as a PNG.
