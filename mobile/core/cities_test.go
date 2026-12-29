package core

import (
	"regexp"
	"testing"
)

// A town with no name here is shown as three capitals: Lima was LIM.
func TestEverySurfsharkTownHasAName(t *testing.T) {
	f, err := ReadFleet(fleetCarried)
	if err != nil || len(f.Surfshark) == 0 {
		t.Fatal("no list of servers inside the app: ", err)
	}
	code := regexp.MustCompile(`^[a-z]{2}-([a-z]{3})`)
	for _, s := range f.Surfshark {
		m := code.FindStringSubmatch(s.Host)
		if m == nil {
			t.Errorf("%s does not say where it is", s.Host)
		} else if _, ok := cityNames[m[1]]; !ok {
			t.Errorf("%s (%s) has no name in cityNames", m[1], s.Place)
		}
	}
}

// Mozilla's list says "Germany" for the town; the server's name knows better.
func TestFirefoxTownsComeFromTheAirport(t *testing.T) {
	c := &Catalogue{notes: map[string]WsNote{}}
	for _, one := range []struct{ host, note, want string }{
		{"muc139.m1.fastly-masque.net", "Germany", "Munich"},
		{"eglc12.m1.fastly-masque.net", "United Kingdom", "London"},
		{"us3.m1.fastly-masque.net", "United States", "United States"},
	} {
		s := Server{File: "xx-" + fxCityCode(one.host) + fxMark + one.host + "_1.2.3.4.ovpn", Name: one.host, Provider: "firefox"}
		c.notes[ConfigStem(s.File)] = WsNote{City: one.note}
		if _, got := c.cityOf(s); got != one.want {
			t.Errorf("%s is in %q, not %q", one.host, got, one.want)
		}
	}
}

// The same three letters, in two countries.
func TestTwoTownsWithOneCode(t *testing.T) {
	for _, one := range [][3]string{{"ae", "dub", "Dubai"}, {"ie", "dub", "Dublin"},
		{"us", "chi", "Chicago"}, {"md", "chi", "Chisinau"}, {"pe", "LIM", "Lima"}, {"uy", "mon", "Montevideo"}, {"de", "qqq", "QQQ"}} {
		if got := CityNameIn(one[0], one[1]); got != one[2] {
			t.Errorf("%s-%s is %q, not %q", one[0], one[1], got, one[2])
		}
	}
}

// Picks saved under the names towns had before.
func TestAnOldCityPickStillFindsItsServers(t *testing.T) {
	fx := "de-muc" + fxMark + "muc139.m1.fastly-masque.net_1.2.3.4.ovpn"
	c := &Catalogue{all: []Server{
		{File: fx, Country: "de", City: "muc", Provider: "firefox"},
		{File: "pe-lim.prod.surfshark.com_tcp_1.2.3.5.ovpn", Country: "pe", City: "lim", Provider: "surfshark"},
		{File: "us-chi.prod.surfshark.com_tcp_1.2.3.6.ovpn", Country: "us", City: "chi", Provider: "surfshark"},
	}, notes: map[string]WsNote{ConfigStem(fx): {City: "Germany"}}}
	for _, pick := range []string{"de/germany", "de/munich", "pe/lim", "pe/lima", "us/chisinau", "us/chicago"} {
		if got := len(c.Pool(pick)); got != 1 {
			t.Errorf("%s finds %d servers, not 1", pick, got)
		}
	}
	if len(c.Pool("de/berlin")) != 0 {
		t.Error("a town there is no server in found one")
	}
}
