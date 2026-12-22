# Chapter pictures

Each card in the player's chapter strip shows one picture. This page says how that picture is chosen, so the
rule can be changed later with the reasons in front of you.

## The problem

A chapter usually starts a new scene, and many scenes open on a fade from black. A picture taken at the exact
chapter start is often black. In a test film with 8 chapters, 6 of the 8 start pictures were pure black.

Discs ship a hand-picked still per chapter. A file has no such still, and fetching art from elsewhere would mean
matching names and times per file, which this app does not do.

## The rule

The card uses the best scrub picture made inside the chapter. Scrub pictures are already made for the timeline
(one every 10, 15 or 30 seconds, as set in Settings), so nothing new is fetched or decoded from the video.

1. Take every scrub picture whose spot lies in the chapter: from its start up to the next chapter's start.
2. Drop the duds: average brightness under 8% (black, a fade) or contrast under 5% (flat, such as fog or a title
   card).
3. Score the rest: brightness + contrast + 2 x detail, each from 0 to 1.
   - Brightness: the mean of the picture's luma (0.299 R + 0.587 G + 0.114 B).
   - Contrast: the standard deviation of the luma.
   - Detail: the mean of a 3x3 edge filter on the luma (8 x the pixel minus its 8 neighbours, clamped to 0..255).
4. The highest score wins.

If every picture in the chapter is a dud, or none is made yet, the card shows the picture at the chapter start, as
before. Pictures are scored on the scrub decode thread, once each, and the card swaps to a better one as the
pictures of a film still being made come in.

OK on a card still jumps to the chapter's exact start. Only the picture changes.

## Results on the test film

| Method | Cards too dark (of 8) |
|---|---|
| Picture at the exact start | 6 |
| Picture 10 s after the start | 3 |
| Best scrub picture (this rule) | 0 |

Two chapters were dark scenes all the way through. Their best picture is still dim, but it shows a face or an
object instead of black.

## Known limits

- The score judges light and sharpness, not meaning. It cannot tell an important moment from a pretty one.
- In a long chapter the picture can come from well after the start.
- Detail favours busy frames, so end credits over a textured background score well.

## Where it lives

- `ScrubThumbs.best()` picks the picture and `ScrubThumbs.score()` holds the rule.
- `PlayerControls.paintChapters()` puts it on the card.
