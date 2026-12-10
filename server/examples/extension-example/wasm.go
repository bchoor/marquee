//go:build wasip1

// The same extension as a WebAssembly module, run inside marquee-server.
// Build: GOOS=wasip1 GOARCH=wasm go build -buildmode=c-shared -o example.wasm ./examples/extension-example
package main

import "github.com/bchoor/marquee/server/sdk/extension"

var mux = newMux()

func main() {}

//go:wasmexport manifest
func manifest() int32 { return extension.Manifest(mux) }

//go:wasmexport handle
func handle() int32 { return extension.Handle(mux) }
