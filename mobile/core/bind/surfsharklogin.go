package relay

import (
	"context"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

// Surfshark's sign-in, for the phone. SurfsharkBeginJSON hands back the page
// to open and the hash to keep; SurfsharkCheckJSON is asked every few seconds
// until the code has been approved on that page; SurfsharkActivateJSON is only
// for an account that wants its two-factor code here; SurfsharkCompleteJSON
// turns the token into the service credential.

// SurfsharkBeginJSON asks for a login code.
func SurfsharkBeginJSON(timeoutMs int) (out string) {
	defer said(&out)
	ctx, cancel := context.WithTimeout(context.Background(), ms(timeoutMs))
	defer cancel()

	login, err := core.SurfsharkBeginLogin(ctx, ms(timeoutMs))
	if err != nil {
		return apiRefusal(err)
	}
	return encode(struct {
		OK           bool   `json:"ok"`
		URL          string `json:"url"`
		Login        string `json:"login"`
		Hash         string `json:"hash"`
		ExpiresAfter int    `json:"expiresAfter"`
	}{true, login.URL, login.Code, login.Hash, login.ExpiresAfter})
}

// SurfsharkCheckJSON is whether the code has been approved: waiting, or a
// token, with otp when it wants a two-factor code first.
func SurfsharkCheckJSON(hash string, timeoutMs int) (out string) {
	defer said(&out)
	ctx, cancel := context.WithTimeout(context.Background(), ms(timeoutMs))
	defer cancel()

	token, otp, err := core.SurfsharkCheckLogin(ctx, hash, ms(timeoutMs))
	if err != nil {
		return apiRefusal(err)
	}
	return encode(struct {
		OK      bool   `json:"ok"`
		Waiting bool   `json:"waiting"`
		Token   string `json:"token"`
		OTP     bool   `json:"otp"`
	}{true, token == "", token, otp})
}

// SurfsharkActivateJSON sends the two-factor code; right is whether it was.
func SurfsharkActivateJSON(token, code string, timeoutMs int) (out string) {
	defer said(&out)
	ctx, cancel := context.WithTimeout(context.Background(), ms(timeoutMs))
	defer cancel()

	right, err := core.SurfsharkActivate(ctx, token, code, ms(timeoutMs))
	if err != nil {
		return apiRefusal(err)
	}
	return encode(struct {
		OK    bool `json:"ok"`
		Right bool `json:"right"`
	}{true, right})
}

// SurfsharkCompleteJSON reads the service credential and signs the token out.
func SurfsharkCompleteJSON(token string, timeoutMs int) (out string) {
	defer said(&out)
	ctx, cancel := context.WithTimeout(context.Background(), ms(timeoutMs))
	defer cancel()

	cred, err := core.SurfsharkComplete(ctx, token, ms(timeoutMs))
	if err != nil {
		return apiRefusal(err)
	}
	return encode(struct {
		OK       bool   `json:"ok"`
		User     string `json:"user"`
		Password string `json:"password"`
		Email    string `json:"email"`
	}{true, cred.User, cred.Password, cred.Email})
}
