package relay

import (
	"encoding/json"
	"testing"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

// The app keeps "plan" on the account and reads premium and usage out of it,
// as it does Windscribe's (Accounts.isFree).
func TestProtonPlanAsTheAppReadsIt(t *testing.T) {
	for _, c := range []struct {
		tier    int
		plan    string
		premium bool
		usage   string
	}{{0, "Proton VPN Free", false, "Free"}, {2, "VPN Plus", true, "VPN Plus"}, {2, "", true, "Paid"}} {
		var got struct {
			Plan map[string]any `json:"plan"`
		}
		out := protonSessionOut(core.ProtonSession{UID: "u", Refresh: "r", Tier: c.tier, Plan: c.plan}, "")
		if err := json.Unmarshal([]byte(out), &got); err != nil {
			t.Fatal(err)
		}
		if got.Plan["premium"] != c.premium || got.Plan["usage"] != c.usage {
			t.Errorf("%+v said %v", c, got.Plan)
		}
	}
}
