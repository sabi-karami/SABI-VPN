package core

// Surfshark's sign-in, on a phone. A port of the account half of
// app/surfshark.py, which says where each step was read from.
//
// The credential the exits take is a service username and password. It can be
// pasted, and this gets the same one through the "log in with a code" that
// Surfshark's own apps offer: a code is asked for here, the person signs in
// and approves it on Surfshark's page, and the hash that came with the code
// collects a token. The token reads the service credential off the account
// and is signed out. No password is seen on the way.

import (
	"context"
	"encoding/json"
	"fmt"
	"net/url"
	"strings"
	"time"
)

const (
	surfsharkAPI       = "https://" + surfsharkHost
	surfsharkLoginPage = "https://surfshark.com/login-code?login-code="
	surfsharkLoginUA   = "SABI-VPN"
)

// surfsharkAsk is one account request. Any HTTP status is an answer: here a
// 404 and a 423 mean something.
func surfsharkAsk(ctx context.Context, method, path string, body any, token string,
	timeout time.Duration) (int, []byte, error) {

	headers := map[string]string{"Accept": "application/json", "User-Agent": surfsharkLoginUA}
	var payload []byte
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return 0, nil, err
		}
		payload = b
		headers["Content-Type"] = "application/json"
	}
	if token != "" {
		headers["Authorization"] = "Bearer " + token
	}
	status, answer, err := Fetch(ctx, surfsharkHost, surfsharkAPI+path, method, headers, payload, timeout)
	if err != nil {
		return 0, nil, &ApiError{Message: "Could not reach Surfshark - " + err.Error()}
	}
	return status, answer, nil
}

func surfsharkMessage(body []byte) string {
	var got struct {
		Message string `json:"message"`
	}
	_ = json.Unmarshal(body, &got)
	return got.Message
}

func surfsharkRefusal(status int, body []byte, doing string) error {
	said := fmt.Sprintf("Surfshark answered %d %s", status, doing)
	if status == 429 {
		said = "Surfshark says there were too many tries. Wait a few minutes, then sign in again."
	} else if m := surfsharkMessage(body); m != "" {
		said += ": " + m
	} else {
		said += "."
	}
	return &ApiError{Code: status, Message: said}
}

// SurfsharkLogin is a sign-in in progress: the page that approves Code, and
// the Hash that collects the answer.
type SurfsharkLogin struct {
	URL          string
	Code         string
	Hash         string
	ExpiresAfter int // seconds
}

// SurfsharkBeginLogin asks for a login code.
func SurfsharkBeginLogin(ctx context.Context, timeout time.Duration) (SurfsharkLogin, error) {
	status, body, err := surfsharkAsk(ctx, "POST", "/v1/account/authorization/create",
		map[string]any{}, "", timeout)
	if err != nil {
		return SurfsharkLogin{}, err
	}
	return readSurfsharkLogin(status, body)
}

func readSurfsharkLogin(status int, body []byte) (SurfsharkLogin, error) {
	var got struct {
		Code         string `json:"code"`
		Hash         string `json:"hash"`
		ExpiresAfter int    `json:"expiresAfter"`
	}
	if (status != 200 && status != 201) || json.Unmarshal(body, &got) != nil ||
		got.Code == "" || got.Hash == "" {
		return SurfsharkLogin{}, surfsharkRefusal(status, body, "when asked for a login code")
	}
	if got.ExpiresAfter <= 0 {
		got.ExpiresAfter = 300
	}
	return SurfsharkLogin{
		URL:  surfsharkLoginPage + url.QueryEscape(got.Code),
		Code: got.Code, Hash: got.Hash, ExpiresAfter: got.ExpiresAfter,
	}, nil
}

// SurfsharkCheckLogin asks whether the code has been approved. An empty token
// and no error is "not yet"; otp is a token that wants a two-factor code
// before it is good for anything.
func SurfsharkCheckLogin(ctx context.Context, hash string, timeout time.Duration) (token string, otp bool, err error) {
	status, body, err := surfsharkAsk(ctx, "POST", "/v1/auth/remote",
		map[string]any{"hash": hash}, "", timeout)
	if err != nil {
		return "", false, err
	}
	return readSurfsharkToken(status, body)
}

func readSurfsharkToken(status int, body []byte) (token string, otp bool, err error) {
	if status == 404 {
		return "", false, nil
	}
	var got struct {
		Token string `json:"token"`
	}
	_ = json.Unmarshal(body, &got)
	if (status == 200 || status == 201 || status == 423) && got.Token != "" {
		return got.Token, status == 423, nil
	}
	return "", false, surfsharkRefusal(status, body, "when asked about the login code")
}

// SurfsharkActivate sends the two-factor code: whether it was right.
func SurfsharkActivate(ctx context.Context, token, code string, timeout time.Duration) (bool, error) {
	status, body, err := surfsharkAsk(ctx, "POST", "/v1/auth/activate",
		map[string]any{"otp": code}, token, timeout)
	if err != nil {
		return false, err
	}
	if status >= 200 && status < 300 {
		return true, nil
	}
	if status == 429 || status >= 500 || strings.Contains(surfsharkMessage(body), "JWT") {
		return false, surfsharkRefusal(status, body, "for the two-factor code")
	}
	return false, nil
}

// SurfsharkCredential is what a finished sign-in hands back.
type SurfsharkCredential struct{ User, Password, Email string }

// SurfsharkComplete reads the service credential off the account, and signs
// the token out whether or not it could.
func SurfsharkComplete(ctx context.Context, token string, timeout time.Duration) (SurfsharkCredential, error) {
	defer func() {
		// Best effort, on time of its own: the caller's may be spent.
		out, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_, _, _ = surfsharkAsk(out, "POST", "/v1/auth/logout", map[string]any{}, token, 10*time.Second)
	}()
	status, body, err := surfsharkAsk(ctx, "GET", "/v1/account/users/me", nil, token, timeout)
	if err != nil {
		return SurfsharkCredential{}, err
	}
	return readSurfsharkCredential(status, body)
}

func readSurfsharkCredential(status int, body []byte) (SurfsharkCredential, error) {
	if status != 200 {
		return SurfsharkCredential{}, surfsharkRefusal(status, body, "when asked for the account")
	}
	var got struct {
		Email   string `json:"email"`
		Service struct {
			Username string `json:"username"`
			Password string `json:"password"`
		} `json:"serviceCredentials"`
	}
	if json.Unmarshal(body, &got) != nil || got.Service.Username == "" || got.Service.Password == "" {
		return SurfsharkCredential{}, &ApiError{Message: "Surfshark returned no service " +
			"credentials. Is there an active Surfshark plan on this account?"}
	}
	return SurfsharkCredential{User: got.Service.Username, Password: got.Service.Password, Email: got.Email}, nil
}
