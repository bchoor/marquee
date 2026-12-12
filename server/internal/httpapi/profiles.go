package httpapi

import (
	"encoding/json"
	"net/http"
)

// profilesKey is the household setting where each TV reports the profiles it shows on
// Who's watching?, as a JSON list of {key, name, account}. The admin page reads it.
const profilesKey = "setting/profiles"

type tvProfile struct {
	Key     string `json:"key"`
	Name    string `json:"name"`
	Account string `json:"account"`
}

// adminProfiles serves GET /admin/profiles: the profiles the TVs reported, in the order
// they were sent, as {"profiles":[{key,name,account}]}.
func (s *server) adminProfiles(w http.ResponseWriter, r *http.Request) {
	out := []tvProfile{}
	if s.Prefs != nil {
		b, err := s.Prefs.JSON(r.Context(), "")
		if err == nil {
			var doc struct {
				Prefs []struct {
					Profile string          `json:"profile"`
					Key     string          `json:"key"`
					Value   json.RawMessage `json:"value"`
				} `json:"prefs"`
			}
			if json.Unmarshal(b, &doc) == nil {
				for _, p := range doc.Prefs {
					if p.Profile != "" || p.Key != profilesKey {
						continue
					}
					raw := p.Value
					var text string
					if json.Unmarshal(raw, &text) == nil { // a TV sends the list as a string
						raw = json.RawMessage(text)
					}
					_ = json.Unmarshal(raw, &out)
				}
			}
		}
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"profiles": out})
}
