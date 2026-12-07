package mediaserver

import "net/http"

// Jellyfin 12.x refuses X-Emby-Token; it takes the key as
// Authorization: MediaBrowser Token="...", or ?ApiKey= in a URL.
func (c *Client) auth(req *http.Request) {
	if c.kind == Jellyfin {
		req.Header.Set("Authorization", `MediaBrowser Token="`+c.key+`"`)
	} else {
		req.Header.Set("X-Emby-Token", c.key)
	}
}
