package send

import (
	"path/filepath"
	"strconv"
	"strings"
	"unicode/utf8"
)

func SanitizeFilename(name string) string {
	name = strings.ReplaceAll(name, "\\", "/")
	if idx := strings.LastIndex(name, "/"); idx >= 0 {
		name = name[idx+1:]
	}
	name = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f {
			return -1
		}
		return r
	}, name)
	name = strings.TrimLeft(name, ". ")
	name = strings.TrimSpace(name)
	if name == "" || name == "." || name == ".." {
		return "file"
	}
	if len(name) > 255 {
		ext := filepath.Ext(name)
		if len(ext) > 32 {
			ext = ""
		}
		base := strings.TrimSuffix(name, ext)
		limit := 255 - len(ext)
		for len(base) > limit {
			_, size := utf8.DecodeLastRuneInString(base)
			if size == 0 {
				break
			}
			base = base[:len(base)-size]
		}
		if base == "" {
			base = "file"
		}
		return base + ext
	}
	return name
}

func ConflictName(name string, n int) string {
	if n <= 0 {
		return name
	}
	ext := filepath.Ext(name)
	base := strings.TrimSuffix(name, ext)
	if base == "" {
		base = "file"
	}
	return base + " (" + strconv.Itoa(n) + ")" + ext
}
