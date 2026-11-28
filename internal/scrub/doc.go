// Package scrub makes scrub pictures (Roku BIF) for remote MKV streams by random access:
// it reads the file's Cues, range-fetches only the keyframe nearest each spot, writes those
// as one thin MKV and decodes it in a single ffmpeg run (VAAPI when the probe passed).
// A one-a-minute BIF comes first, then the full interval. Pictures are kept forever.
// Jellyfin trickplay and Emby BIF sources (jf-, em- keys) come in a later step.
package scrub
