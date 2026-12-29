// Command fleet writes the public server list the app carries (core/fleet.go):
// every server Surfshark, Windscribe and NordVPN publish, with its address,
// and where Firefox VPN's are. No account is involved.
//
//	go run ./cmd/fleet -out fleet              # fleet.json and fleet.json.gz
//	go run ./cmd/fleet -out dir -was old.json  # keep from old what does not come
//
// Run it where nothing filters the line: .github/workflows/fleet.yml does.
package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

func main() {
	out := flag.String("out", ".", "the folder to write fleet.json and fleet.json.gz into")
	was := flag.String("was", "", "the list before this one")
	flag.Parse()

	var before *core.Fleet
	if *was != "" {
		if b, err := os.ReadFile(*was); err == nil {
			before, _ = core.ReadFleet(b)
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	f, why := core.MakeFleet(ctx, before, 40*time.Second)
	for _, w := range why {
		fmt.Fprintln(os.Stderr, "kept from the last list -", w)
	}
	fmt.Printf("Surfshark %d, Windscribe %d, NordVPN %d, Firefox %d\n",
		len(f.Surfshark), len(f.Windscribe), len(f.Nord), len(f.Firefox))
	if len(f.Surfshark) == 0 || len(f.Windscribe) == 0 || len(f.Nord) == 0 || len(f.Firefox) == 0 {
		fail("a provider has no servers at all, so nothing was written")
	}
	if len(why) == 4 {
		fail("no provider answered, so nothing was written")
	}
	b, err := json.Marshal(f)
	if err != nil {
		fail(err.Error())
	}
	var z bytes.Buffer
	w, _ := gzip.NewWriterLevel(&z, gzip.BestCompression)
	_, _ = w.Write(b)
	_ = w.Close()
	for name, data := range map[string][]byte{"fleet.json": b, "fleet.json.gz": z.Bytes()} {
		if err := os.WriteFile(filepath.Join(*out, name), data, 0o644); err != nil {
			fail(err.Error())
		}
	}
}

func fail(why string) {
	fmt.Fprintln(os.Stderr, why)
	os.Exit(1)
}
