// Package extension is the Go kit for marquee-server WebAssembly extensions
// (docs/extensions.md, "WebAssembly extensions"). An extension keeps its normal
// net/http handlers and declares two exports in its main package:
//
//	//go:wasmexport manifest
//	func manifest() int32 { return extension.Manifest(mux) }
//
//	//go:wasmexport handle
//	func handle() int32 { return extension.Handle(mux) }
//
// Outbound calls go through extension.Transport (only to the manifest's
// allowed_hosts), state through extension.KV*, secrets through extension.Secret
// and logs through extension.Log.
//
// Build with the standard toolchain:
//
//	GOOS=wasip1 GOARCH=wasm go build -buildmode=c-shared -o myextension.wasm .
//
// Everything but this comment builds only for wasip1.
package extension
