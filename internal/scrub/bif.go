package scrub

import (
	"bufio"
	"encoding/binary"
	"os"
	"path/filepath"
)

// writeBIF writes a Roku BIF (the layout Marquee's ScrubThumbs.parse reads): 64-byte header,
// N+1 little-endian (time index, absolute offset) pairs, then the JPEGs. Picture i is at
// i*unitMs. A spot with no picture reuses the one before it. Written to path by rename.
func writeBIF(path string, pics [][]byte, unitMs uint32) error {
	filled := make([][]byte, len(pics))
	var last []byte
	for _, p := range pics {
		if p != nil {
			last = p
			break
		}
	}
	for i, p := range pics {
		if p != nil {
			last = p
		}
		filled[i] = last
	}
	n := uint32(len(filled))
	head := make([]byte, 64)
	copy(head, []byte{0x89, 'B', 'I', 'F', 0x0D, 0x0A, 0x1A, 0x0A})
	binary.LittleEndian.PutUint32(head[8:], 0)
	binary.LittleEndian.PutUint32(head[12:], n)
	binary.LittleEndian.PutUint32(head[16:], unitMs)
	index := make([]byte, 0, 8*(n+1))
	off := uint32(64 + 8*(n+1))
	for i, p := range filled {
		index = binary.LittleEndian.AppendUint32(index, uint32(i))
		index = binary.LittleEndian.AppendUint32(index, off)
		off += uint32(len(p))
	}
	index = binary.LittleEndian.AppendUint32(index, 0xFFFFFFFF)
	index = binary.LittleEndian.AppendUint32(index, off)

	f, err := os.CreateTemp(filepath.Dir(path), filepath.Base(path)+".*.part")
	if err != nil {
		return err
	}
	tmp := f.Name()
	defer os.Remove(tmp) // no-op after the rename
	w := bufio.NewWriterSize(f, 1<<20)
	w.Write(head)
	w.Write(index)
	for _, p := range filled {
		w.Write(p)
	}
	if err := w.Flush(); err != nil {
		f.Close()
		return err
	}
	if err := f.Sync(); err != nil {
		f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	if err := os.Chmod(tmp, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}
