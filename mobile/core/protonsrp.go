package core

// The arithmetic of signing in to Proton with a password. A port of
// app/protonsrp.py, which was checked against Proton's own implementation;
// the numbers in protonsrp_test.go come from it.
//
// Proton signs in with SRP: the password never leaves this phone, only a
// proof worked out from it and from a number the server chose. The one thing
// in it that has to be believed is the modulus - one somebody else chose would
// let them guess the password from the proof - so Proton signs its own, and
// one without that signature is refused before the password is touched.

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/sha512"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"math/big"
	"strings"

	"golang.org/x/crypto/blowfish"
)

// srpWidth is every number's length here: 2048 bits.
const srpWidth = 256

// Proton's modulus key (python-proton-core, SRP_MODULUS_KEY, fingerprint
// 248097092b458509c508dac0350585c4e9518f26): the Ed25519 point in it.
var protonModulusKey, _ = hex.DecodeString("16ead65d7c234de9aa8c3ec25e35d5c8a7f4a1fee7f42b662fcbfd7a79338201")

var errModulus = errors.New("the modulus could not be read")

// -- the signed modulus ------------------------------------------------------

// pgpPacket is the tag and body of the first OpenPGP packet in raw.
func pgpPacket(raw []byte) (tag int, body []byte, err error) {
	if len(raw) < 6 {
		return 0, nil, errModulus
	}
	n, at := 0, 0
	if raw[0]&0x40 != 0 { // new format
		tag, n, at = int(raw[0]&0x3f), int(raw[1]), 2
		if n >= 224 {
			return 0, nil, errModulus
		}
		if n >= 192 {
			n, at = (n-192)<<8+int(raw[2])+192, 3
		}
	} else {
		tag = int(raw[0]>>2) & 0x0f
		switch raw[0] & 3 {
		case 0:
			n, at = int(raw[1]), 2
		case 1:
			n, at = int(binary.BigEndian.Uint16(raw[1:])), 3
		default:
			return 0, nil, errModulus
		}
	}
	if len(raw) < at+n {
		return 0, nil, errModulus
	}
	return tag, raw[at : at+n], nil
}

func pgpMPI(raw []byte) (n, rest []byte, err error) {
	if len(raw) < 2 {
		return nil, nil, errModulus
	}
	size := (int(binary.BigEndian.Uint16(raw)) + 7) / 8
	if len(raw) < 2+size || size > 32 {
		return nil, nil, errModulus
	}
	return raw[2 : 2+size], raw[2+size:], nil
}

// openModulus is the 256 bytes of a clear-signed modulus, once its signature
// holds.
func openModulus(armored string, key ed25519.PublicKey) ([]byte, error) {
	text := strings.ReplaceAll(armored, "\r\n", "\n")
	_, rest, ok1 := strings.Cut(text, "-----BEGIN PGP SIGNED MESSAGE-----\n")
	_, rest, ok2 := strings.Cut(rest, "\n\n") // the Hash: header
	body, rest, ok3 := strings.Cut(rest, "\n-----BEGIN PGP SIGNATURE-----\n")
	signature, _, ok4 := strings.Cut(rest, "\n-----END PGP SIGNATURE-----")
	if !ok1 || !ok2 || !ok3 || !ok4 {
		return nil, errModulus
	}
	if _, after, ok := strings.Cut(signature, "\n\n"); ok {
		signature = after
	}
	var packed strings.Builder
	for _, l := range strings.Split(signature, "\n") {
		if !strings.HasPrefix(l, "=") { // the armour's checksum
			packed.WriteString(strings.TrimSpace(l))
		}
	}
	raw, err := base64.StdEncoding.DecodeString(packed.String())
	if err != nil {
		return nil, errModulus
	}
	tag, sig, err := pgpPacket(raw)
	if err != nil {
		return nil, err
	}
	// Version 4, over a document (binary or text), EdDSA.
	if tag != 2 || len(sig) < 6 || sig[0] != 4 || sig[1] > 1 || sig[2] != 22 {
		return nil, errModulus
	}
	end := 6 + int(binary.BigEndian.Uint16(sig[4:]))
	if len(sig) < end+2 {
		return nil, errModulus
	}
	covered, tail := sig[:end], sig[end:]
	// The unsigned half, and the two-byte hint after it.
	skip := 2 + int(binary.BigEndian.Uint16(tail)) + 2
	if len(tail) < skip {
		return nil, errModulus
	}
	r, tail, err := pgpMPI(tail[skip:])
	if err != nil {
		return nil, err
	}
	s, _, err := pgpMPI(tail)
	if err != nil {
		return nil, err
	}
	lines := strings.Split(body, "\n")
	for i := range lines {
		lines[i] = strings.TrimRight(lines[i], " \t")
	}
	said := []byte(strings.Join(lines, "\r\n"))
	said = append(said, covered...)
	said = append(said, 4, 0xff)
	said = binary.BigEndian.AppendUint32(said, uint32(len(covered)))
	var seen []byte
	switch sig[3] {
	case 8:
		d := sha256.Sum256(said)
		seen = d[:]
	case 9:
		d := sha512.Sum384(said)
		seen = d[:]
	case 10:
		d := sha512.Sum512(said)
		seen = d[:]
	default:
		return nil, errModulus
	}
	flat := make([]byte, 64)
	copy(flat[32-len(r):], r)
	copy(flat[64-len(s):], s)
	if !ed25519.Verify(key, seen, flat) {
		return nil, errors.New("the modulus is not signed by Proton")
	}
	modulus, err := base64.StdEncoding.DecodeString(strings.TrimSpace(body))
	if err != nil || len(modulus) != srpWidth || modulus[srpWidth-1]&0x80 == 0 {
		return nil, errors.New("the modulus is not 2048 bits")
	}
	return modulus, nil
}

// -- the proof ---------------------------------------------------------------

func srpHash(parts ...[]byte) []byte {
	var out []byte
	for i := byte(0); i < 4; i++ {
		h := sha512.New()
		for _, p := range parts {
			h.Write(p)
		}
		h.Write([]byte{i})
		out = h.Sum(out)
	}
	return out
}

func turned(b []byte) []byte {
	out := make([]byte, len(b))
	for i, v := range b {
		out[len(b)-1-i] = v
	}
	return out
}

// srpNum and srpRaw: Proton's numbers are little-endian.
func srpNum(raw []byte) *big.Int { return new(big.Int).SetBytes(turned(raw)) }

func srpRaw(n *big.Int) []byte { return turned(n.FillBytes(make([]byte, srpWidth))) }

var bcrypt64 = base64.NewEncoding(
	"./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789").WithPadding(base64.NoPadding)

// bcryptWith is bcrypt at cost 10 with the salt given: x/crypto/bcrypt only
// makes its own, and Proton's comes from the server.
func bcryptWith(password, salt []byte) ([]byte, error) {
	if len(password) > 72 { // as much of it as bcrypt reads
		password = password[:72]
	}
	key := append(append([]byte(nil), password...), 0)
	c, err := blowfish.NewSaltedCipher(key, salt)
	if err != nil {
		return nil, err
	}
	for i := 0; i < 1<<10; i++ {
		blowfish.ExpandKey(key, c)
		blowfish.ExpandKey(salt, c)
	}
	text := []byte("OrpheanBeholderScryDoubt")
	for at := 0; at < len(text); at += 8 {
		for n := 0; n < 64; n++ {
			c.Encrypt(text[at:at+8], text[at:at+8])
		}
	}
	return []byte("$2y$10$" + bcrypt64.EncodeToString(salt) + bcrypt64.EncodeToString(text[:23])), nil
}

func protonPasswordHash(password string, salt, modulus []byte) ([]byte, error) {
	salted := append(append([]byte(nil), salt...), "proton"...)
	if len(salted) < 16 {
		return nil, errors.New("the server's salt is too short")
	}
	hashed, err := bcryptWith([]byte(password), salted[:16])
	if err != nil {
		return nil, err
	}
	return srpHash(hashed, modulus), nil
}

// srpProof is what one sign-in sends, and what the server must answer.
type srpProof struct {
	Ephemeral, Proof, Expected []byte
}

// srpProve works the proof out. secret is for tests; nil makes one.
func srpProve(password string, modulus, salt, challenge []byte, version int, secret []byte) (srpProof, error) {
	if version != 3 && version != 4 {
		return srpProof{}, errors.New("this account signs in the way Proton did before 2018. " +
			"Sign in once at account.proton.me, then here")
	}
	one, g := big.NewInt(1), big.NewInt(2)
	n, b := srpNum(modulus), srpNum(challenge)
	if len(challenge) != srpWidth || b.Cmp(one) <= 0 || b.Cmp(new(big.Int).Sub(n, one)) >= 0 {
		return srpProof{}, errors.New("the server's number cannot be used")
	}
	k := srpNum(srpHash(srpRaw(g), modulus))
	k.Mod(k, n)
	hashed, err := protonPasswordHash(password, salt, modulus)
	if err != nil {
		return srpProof{}, err
	}
	x := srpNum(hashed)
	var a, bigA, u *big.Int
	for {
		s := secret
		if s == nil {
			s = make([]byte, 32)
			if _, err := rand.Read(s); err != nil {
				return srpProof{}, err
			}
		}
		a = srpNum(s)
		a.SetBit(a, 255, 1)
		bigA = new(big.Int).Exp(g, a, n)
		u = srpNum(srpHash(srpRaw(bigA), challenge))
		if bigA.Cmp(one) > 0 && u.Sign() > 0 {
			break
		}
		if secret != nil {
			return srpProof{}, errors.New("that secret cannot be used")
		}
	}
	// (B - k*g^x) ^ (a + u*x)
	base := new(big.Int).Exp(g, x, n)
	base.Mul(base, k).Sub(b, base).Mod(base, n)
	shared := srpRaw(new(big.Int).Exp(base, u.Mul(u, x).Add(u, a), n))
	mine := srpRaw(bigA)
	proof := srpHash(mine, challenge, shared)
	return srpProof{Ephemeral: mine, Proof: proof, Expected: srpHash(mine, proof, shared)}, nil
}

func srpError(err error) error { return fmt.Errorf("Could not sign in to Proton: %w", err) }
