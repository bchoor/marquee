package config

import (
	"os"
	"sort"
	"strings"
)

// Before extensions were called extensions, they were called plugins, and the
// variables carried that word. AliasLegacyEnv lets a server that still has the
// old names keep working for one release: each old name is copied to its new
// name when the new one is unset. It returns the old names it used (names only,
// never values) so the caller can say so in the log.
func AliasLegacyEnv() []string {
	var used []string
	for _, kv := range os.Environ() {
		k, v, _ := strings.Cut(kv, "=")
		var nk string
		switch {
		case strings.HasPrefix(k, "MARQUEE_PLUGIN"):
			nk = "MARQUEE_EXTENSION" + strings.TrimPrefix(k, "MARQUEE_PLUGIN")
		case strings.HasPrefix(k, "PLUGIN_"):
			nk = "EXTENSION_" + strings.TrimPrefix(k, "PLUGIN_")
		default:
			continue
		}
		if os.Getenv(nk) == "" {
			_ = os.Setenv(nk, v)
		}
		used = append(used, k+" -> "+nk)
	}
	sort.Strings(used)
	return used
}
