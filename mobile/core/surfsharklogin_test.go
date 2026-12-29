package core

import (
	"errors"
	"strings"
	"testing"
)

// What each step of Surfshark's sign-in makes of an answer, with no network.

func TestSurfsharkLoginCode(t *testing.T) {
	got, err := readSurfsharkLogin(200, []byte(`{"code":"AB12CD","hash":"h4sh","expiresAfter":300}`))
	if err != nil {
		t.Fatal(err)
	}
	if got.URL != "https://surfshark.com/login-code?login-code=AB12CD" || got.Hash != "h4sh" || got.ExpiresAfter != 300 {
		t.Errorf("got %+v", got)
	}
	if strings.Contains(got.URL, got.Hash) {
		t.Error("the hash collects the sign-in and must not be in the page's address")
	}
	if _, err := readSurfsharkLogin(200, []byte(`{}`)); err == nil {
		t.Error("an answer with no code was taken")
	}
}

func TestSurfsharkToken(t *testing.T) {
	cases := []struct {
		name, body string
		status     int
		token      string
		otp, fails bool
	}{
		{"not approved yet", `[]`, 404, "", false, false},
		{"approved", `{"token":"t","renewToken":"r"}`, 200, "t", false, false},
		{"approved, wants a code", `{"token":"t"}`, 423, "t", true, false},
		{"approved with nothing in it", `{}`, 200, "", false, true},
		{"refused", `{"message":"no"}`, 400, "", false, true},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			token, otp, err := readSurfsharkToken(c.status, []byte(c.body))
			if token != c.token || otp != c.otp || (err != nil) != c.fails {
				t.Errorf("got %q %v %v", token, otp, err)
			}
		})
	}
	// The phone goes by the status to tell a refusal from a bad moment.
	_, _, err := readSurfsharkToken(400, nil)
	var api *ApiError
	if !errors.As(err, &api) || api.Code != 400 {
		t.Errorf("the status was lost: %v", err)
	}
}

func TestSurfsharkCredential(t *testing.T) {
	got, err := readSurfsharkCredential(200, []byte(
		`{"email":"a@example.test","serviceCredentials":{"username":"u","password":"p"}}`))
	if err != nil || got != (SurfsharkCredential{"u", "p", "a@example.test"}) {
		t.Errorf("got %+v %v", got, err)
	}
	for _, body := range []string{`{}`, `{"serviceCredentials":null}`, `{"serviceCredentials":[]}`} {
		if _, err := readSurfsharkCredential(200, []byte(body)); err == nil || !strings.Contains(err.Error(), "plan") {
			t.Errorf("%s: %v", body, err)
		}
	}
	if _, err := readSurfsharkCredential(401, []byte(`{"message":"Invalid JWT Token"}`)); err == nil {
		t.Error("a 401 was taken")
	}
}
