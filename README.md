# SABI-VPN

![SABI-VPN network banner](docs/sabi-vpn-banner.png)

[English](README.md) · [فارسی](README.fa.md)

SABI-VPN gets your Surfshark, Windscribe, NordVPN, Proton VPN or Firefox VPN account connected on a censored internet line, where the provider's own app fails. It does not sell VPN service: you bring the account.

**[Download the newest version](https://github.com/sabi-karami/SABI-VPN/releases/latest)** for Windows, Android, Android TV or Ubuntu. All of them are on that one page.

## Why your VPN doesn't work

Two things are usually going on.

**Your line lies about where the server is.** Every VPN server has a name, such as `de-fra.prod.surfshark.com`. Before connecting, the app asks DNS, the internet's phone book, for the number behind that name. On a censored line the phone book has been tampered with: you get a made-up address, the app dials it, and nothing answers.

**Your line recognises VPN traffic and chokes it.** Even with the right address, a standard VPN protocol such as OpenVPN is easy to pick out, so it gets blocked or slowed to a crawl.

## What SABI-VPN does about it

**It gets the real address.** SABI-VPN asks for it over an encrypted channel (DNS-over-HTTPS) that nobody in the middle can rewrite, throws away forged answers, and saves the result. This is called **pinning**, and it means nothing has to be looked up when you connect.

**It uses a door that looks like ordinary web traffic.** The same VPN servers also run an HTTPS proxy on port 443. SABI-VPN connects to that, so from outside it looks like any other website visit. With Surfshark and NordVPN it leaves the server's name out as well. Proton VPN and Firefox VPN do not answer without it. Windscribe is asked by name first, because on some lines uploads stall without it, and then without the name where the line blocks it. The server's certificate is still fully checked. On our own line, the same server gave 0.3 Mbit/s over OpenVPN and 99 Mbit/s this way.

In the apps all of this is automatic. You sign in and press Connect.

## Which guide is for you

| Your device | Go to |
| --- | --- |
| Windows 10 or 11, 64-bit | [Windows](#windows) |
| Android phone or tablet, Android 7 or newer | [Android](#android) |
| Android TV, Google TV, a TV box or Fire TV | [On a TV](#on-a-tv) |
| Ubuntu 24.04 or newer, 64-bit PC | [Linux](#linux) |
| Another Linux, or no desktop | [Linux from the terminal](#from-the-terminal) |
| iPhone or Mac | [iPhone and Mac](#iphone-and-mac) |

## Which account to sign in with

Any one of these is enough.

- **Surfshark:** a window opens with Surfshark's own page. Sign in there and it closes by itself. If the page will not open, press **Paste the service login instead** (on Android, **Type the service login instead**) and use the Service credentials from Manual setup on Surfshark's website, not your email and password.
- **Windscribe:** your username (not your email) and password. It may show a small puzzle to prove you are human, and asks for your two-factor code if you have one. Free accounts work too, with fewer servers and a monthly data limit.
- **NordVPN:** a window opens with NordVPN's own login page, and you sign in there.
- **Proton VPN:** your Proton username or email, and its password. Proton asks you to solve a captcha, inside the app, and for your two-factor code if you have one. A free account gets Proton's free servers, in a handful of countries; a paid one gets all the others.
- **Firefox VPN:** your Firefox account, on Mozilla's own page. It is free, with 50 GB a month, and carries web pages only.

On a TV you don't type any of this: the accounts [come from your phone](#on-a-tv).

**Careful:** don't sign in over and over, and don't keep testing servers for no reason. Each one counts as a login, and a provider may lock an account that logs in too often.

## You need another VPN the first time

To set up the app, on any system, you need some other VPN or circumvention tool that already works for you:

- You cannot download the server list without it, whichever provider you use.
- With **NordVPN**, **Windscribe** and **Proton VPN**, you cannot even sign in without it.

**On Android you can often do without.** SABI-VPN carries its own list of Surfshark, Windscribe and NordVPN servers. If a sign-in page does not open, add a Firefox VPN account first: SABI-VPN then uses it to reach the others.

So turn it on, sign in to SABI-VPN, and wait until your servers are ready. Then turn it off and connect with SABI-VPN. You won't need it again: whenever you want to refresh the server list, just be connected through SABI-VPN.

## Windows

### Download and run

There is no installer. It is a ZIP that you extract and run.

1. Open the [downloads page](https://github.com/sabi-karami/SABI-VPN/releases/latest).
2. Under **Assets**, download `SABI-VPN-windows-x64-….zip`. Don't take **Source code**: that is the raw code, not the app.
3. Right-click the ZIP and choose **Extract All**. It will not work if you run it from inside the ZIP.
4. In the extracted folder, run `SABI-VPN.exe`. Leave the files next to it where they are.

If Windows shows a blue warning about an unknown app, click **More info**, then **Run anyway**. The app is not code-signed.

### First run

Turn on your other VPN and open SABI-VPN. It asks how you want to connect. Pick your provider and sign in. SABI-VPN then downloads the server list and pins it (the **Getting your servers ready** screen). That takes a few minutes, once per account. When it finishes, turn the other VPN off.

### Connect

Click **Connect**, or click the orb in the middle of the window. It goes to Germany until you pick something else; use **Change** to choose a country.

Once connected, **Seen as** shows the address websites see. If it differs from your own, it is working. **Disconnect** ends it.

### Proxy or Tunnel

You will find both under **Settings → Routing**:

- **Proxy** (default): SABI-VPN tells Windows to send its internet through SABI-VPN. Browsers and most programs obey; some ignore it and go straight out.
- **Tunnel:** SABI-VPN creates a virtual network card that every program has to go through. Windows asks for administrator approval.

Start with Proxy. If some program is still blocked, switch to Tunnel.

Voice calls and online games usually don't work through SABI-VPN, in either mode.

To point Telegram Desktop at SABI-VPN by hand, choose **SOCKS5**, address `127.0.0.1`, port `8877`.

### Useful settings

- **Block internet if it drops**, the kill switch (under Routing, on by default): if the connection drops, your internet is blocked so your real address doesn't leak.
- **Internet only through SABI-VPN** (off by default): a stricter version. With it on, you have no internet at all unless SABI-VPN is connected, even after a restart. If you are not sure you need it, you don't.
- **Iranian sites direct** (on by default, under **Settings → Routing**): Iranian sites use your normal connection and everything else uses the VPN. Turning it on also turns on Leak protection, so your internet provider is not asked about the sites you open.
- **Share this connection:** lets a phone or laptop on the same Wi-Fi use your computer's connection. [What to type on the other device](#borrow-the-connection-over-wi-fi).
- **Multi connection:** several servers at once, each on its own port. For example, one browser in Germany and another in the Netherlands.
- **Connect when SABI-VPN opens** (off by default, in **Settings**, also on Android): SABI-VPN connects to the last place you picked as soon as you open it.
- **Desktop widget** (off by default, in **Settings → Window**): a small card with the country's flag that stays over your other windows. Press the flag to connect or disconnect.
- **Leak protection** stops your browser from quietly revealing your real address. **Geo spoof** sets Windows' time zone to match the country you are connected to.

When a new version is out, an **Update** button appears at the top of the window.

Something not working? **Settings → About → Report a problem** writes a report without your passwords or the sites you visited, lets you read it, and opens an issue on GitHub with it.

On an Android phone there is a log as well: the pulse icon at the top, then **Log**. Pick **Errors**, **Warnings**, **Main** or **Full**, and **Share** sends it as a text file. **Test sites** opens Instagram, X and Google through the server and writes which step failed. **Full** names the sites and apps you used, so send it only to someone you trust. Passwords are left out.

### If it does not connect

- Try another country.
- With Surfshark, if you pasted the login, make sure it was the Service credentials and not your email.
- If signing in or downloading the server list fails, check that your other VPN is on. If it is one that only provides a proxy (v2rayN, for example), enter its port under **Settings → Proxy → Your own proxy**.

### If your whole internet is stuck off

This is usually the kill switch: it is on, the connection dropped, so it blocked the internet. Reconnect, or press **Disconnect**.

If that doesn't fix it, open **Settings** and press **Reset** next to **Reset network**. Approve the Windows administrator prompt. If you already deleted SABI-VPN and still have no internet, download it again and press the same button.

Your accounts and settings are kept in `%LOCALAPPDATA%\SABI-VPN`, so you can move the app folder anywhere without losing them.

## Android

### Install

1. On your phone, open the [downloads page](https://github.com/sabi-karami/SABI-VPN/releases/latest).
2. Under **Assets**, download the file ending in `.apk` and open it.
3. Your phone will say it is not allowed to install apps from here. That is normal for an app that is not from Google Play. Allow it, go back, and tap **Install**.

### First run

Open SABI-VPN, pick your provider and sign in. If the page does not open, see [the first time](#you-need-another-vpn-the-first-time). Wait for **Getting your servers ready** to finish. If another VPN is on, turn it off, then tap **Connect** in SABI-VPN. Android asks once whether SABI-VPN may set up a VPN connection; allow it.

There is no Proxy or Tunnel choice on a phone: every app goes through SABI-VPN. Voice calls and online games usually don't work, same as on Windows.

Tap **Change** to pick another country.

### Useful settings

- **Iranian apps direct:** under **Settings → Routing**, set Split tunnel to **Except these** and turn on **Iranian sites and apps**. Banking, ride-hailing and similar apps dislike VPNs, and this lets them use your normal connection. You can add any other app by hand.
- **If the connection drops:** under **Routing**, the **If it drops** section takes you to Android's own VPN settings. Turn on **Always-on VPN** and **Block connections without VPN**, so the phone never goes online without SABI-VPN.
- **Share this connection:** other devices can use your phone's VPN over Wi-Fi or hotspot. [What to type on the other device](#borrow-the-connection-over-wi-fi).
- **Geo spoof:** moves your phone's location to the country you are connected to. You have to select SABI-VPN once as the mock location app in Developer options; the app walks you there.
- **Widget:** add SABI-VPN's widget to your home screen and press the flag to connect or disconnect.

When a new version is out, an **Update** button appears on the home screen.

### On a TV

The same APK runs on Android TV, Google TV, TV boxes and Fire TV, from Android 7 up. The newest Fire TV sticks run Vega OS, which is not Android, and cannot install it.

1. Put the `.apk` on the TV: with a USB stick and a file manager, or with an app such as **Downloader** or **Send Files to TV**. The TV asks once to allow installing from that app.
2. Set up SABI-VPN on your phone first. Then open SABI-VPN on the TV; it shows a code.
3. On the same Wi-Fi, point the phone's camera at the code and open the link. SABI-VPN on the phone asks which accounts to send. Proton VPN asks you to sign in once more on the phone, for the TV.
4. Not on the same Wi-Fi? Press **Not on the same Wi-Fi** on the TV, then on the phone open **Settings → Link a TV** and scan. The phone joins the TV's own Wi-Fi for a moment. Before Android 10 you join it by hand, with the name and password the TV shows.
5. Press **See the servers**. **OK** on a country, a city or a server connects to it. **Right** opens a country's cities, then a city's servers.

Under **Settings → This TV** SABI-VPN can connect by itself: after a restart, after standby, or when you open it. All three are off until you turn them on. The TV can also [share the connection](#borrow-the-connection-over-wi-fi) with the whole home.

### If something goes wrong

- If signing in or downloading the server list fails, add a Firefox VPN account first, or turn on another VPN and try again.
- If it does not connect, try another country.
- If a manual update refuses to install, uninstall the old version and install again. You will have to sign in again.

## Linux

The same app as on Windows, for Ubuntu 24.04 and newer on a 64-bit Intel or AMD PC.

### Install

1. Open the [downloads page](https://github.com/sabi-karami/SABI-VPN/releases/latest).
2. Under **Assets**, download `sabi-vpn_…_amd64.deb`.
3. Open a terminal in the folder it is in, and run:

```bash
sudo apt install ./sabi-vpn_*_amd64.deb
```

SABI-VPN is then among your apps. A newer version installs over it the same way: when there is one, the button in SABI-VPN opens the downloads page. To remove it, run `sudo apt remove sabi-vpn`; your accounts and settings stay in `~/.local/share/SABI-VPN`.

The first run and connecting are the same as [on Windows](#first-run).

### What is different on Linux

- **Proxy** sets Ubuntu's own proxy setting. On Xfce, Chrome and its relatives do not look at it, and KDE keeps its proxy somewhere else: use **Tunnel** there.
- **Tunnel** asks for your password when it connects.
- **Internet only through SABI-VPN** and **Time the servers properly** are not there yet.
- Without a graphics card, in a virtual machine for one, the moving parts of the window are drawn more simply.

### From the terminal

For any other Linux, or a machine without a desktop. It is only a few commands. This guide assumes Surfshark on Ubuntu or Debian.

#### Set up

Install the tools you need:

```bash
sudo apt update
sudo apt install git curl openvpn iproute2 python3 nano
```

Get the files and go into the folder:

```bash
git clone https://github.com/sabi-karami/SABI-VPN.git
cd SabiVpnApp
```

Put your username and password in a file called `.env`:

```bash
cp .env.example .env
chmod 600 .env
nano .env
```

Fill in the first two lines with your Service credentials, not your email. Save with `Ctrl+O` and `Enter`, then exit with `Ctrl+X`.

```ini
OVPN_USER=your-service-username
OVPN_PASS=your-service-password
```

Install the command and pin the servers:

```bash
bash linux/ovpn install
./linux/ovpn pin
```

The second command takes a little while. The results go into the `pinned` folder.

#### Connect

There are two ways.

**Recommended: the proxy.** This is what the apps do, and it is much faster on a censored line.

```bash
./linux/ovpn proxy connect
```

It finds a working server and listens on `127.0.0.1:8888`. Set that as your browser's proxy (HTTP or SOCKS5, either works). You stay connected while this terminal is open; `Ctrl+C` disconnects.

To send terminal commands through it too, open another terminal in the same folder and run:

```bash
eval "$(./linux/ovpn proxy env)"
```

**The other way: full OpenVPN.** The whole system goes through the VPN, but if your line chokes OpenVPN it will be very slow.

```bash
./linux/ovpn connect     # shows a list; type a server's number
./linux/ovpn status      # are you connected?
./linux/ovpn stop        # disconnect
```

When `sudo` asks for a password, it means your Linux user's password.

#### If it does not connect

- Server addresses change now and then. Run `./linux/ovpn sync` and try again.
- If it says your password is wrong, check `.env`, then run `./linux/ovpn pin` again.
- If `pin` wrote nothing and you have another proxy that works, go through it (use your own port): `./linux/ovpn pin --proxy http://127.0.0.1:10808`

All the other commands are in the [full terminal guide](linux/README.md).

## iPhone and Mac

There is no app for these. But if you have a Windows or Linux PC, an Android phone or a TV running SABI-VPN, there are two ways.

### Borrow the connection over Wi-Fi

The device running SABI-VPN connects, and the other one gets its internet through it. Both have to be on the same Wi-Fi (or the other one on the Android phone's hotspot).

In SABI-VPN, on Windows, Linux or Android, open **Settings → Share this connection** and turn it on. The same screen shows the address and the port to type, and the port can be changed there. There is no password.

On a TV it is **Settings → Share**. A TV can share for the whole home while it is on and SABI-VPN is connected.

Then, on the other device:

| Device | Where | What to enter |
|---|---|---|
| iPhone | **Settings → Wi-Fi →** `(i)` next to the network **→ Configure Proxy → Manual** | **Server:** the address. **Port:** the port. Leave **Authentication** off. |
| Mac | **System Settings → Wi-Fi → Details → Proxies** | Turn on **Web proxy (HTTP)** and **Secure web proxy (HTTPS)**, and give both the same address and port. |
| Windows | **Settings → Network & internet → Proxy → Manual proxy setup → Set up** | The address and the port. |
| Android | **Settings → Wi-Fi →** the network **→** the pencil **→ Advanced options → Proxy → Manual** | **Proxy hostname:** the address. **Proxy port:** the port. |
| Telegram | **Settings → Data and Storage → Proxy → Add Proxy → SOCKS5** | The address and the port. Leave the username and password empty. |

Save, and open any page on it. SABI-VPN asks on the first device, **Let this device in?** Press **Allow** and the page opens. Only allow devices you know. The list on the same screen shows every device, and you can remove one at any time.

SABI-VPN may ask about a device again when its address on the Wi-Fi changes. On Android, a TV included, it also asks again after you turn sharing off or the device restarts. A TV shows only a short message over a film: open SABI-VPN on it to answer.

Some Android apps ignore the Wi-Fi proxy. For those, install SABI-VPN on that phone.

Turn the proxy off again when you stop sharing or leave that network, or the other device will have no internet.

### Give another app a file

In SABI-VPN open **Export for phones**, pick some servers (12 at most) and save the `.json` file. Import it on your iPhone or Mac with an app such as sing-box or Hiddify. This way the other device doesn't need to stay on.

**Don't hand that file to just anyone.** Your account's username and password are inside it.

## Set up a tunnel of your own

This is optional; skip it if everything works. It helps when, for example, your uploads are very slow or stall. You put a server of your own in the middle: you connect to your server, and your server connects to the VPN.

You need an Ubuntu or Debian server you have root access to. In the app, open **Settings → Upstream relay server**. It shows a ready-made command to run on your server. At the end the server prints a key; paste it into the same screen.

From the Linux terminal, see [the proxy and your own tunnel](linux/README.md#the-proxy-and-your-own-tunnel).

## More reading

- [Windows PowerShell tools](windows/README.md)
- [Desktop app internals and building it](app/README.md)
- [Linux from the terminal](linux/README.md)
- [Privacy](PRIVACY.md)
- [Cloudflare / Patt diagnostic](docs/patt-diagnostic.md), an isolated Xray experiment
- [PattN reference A/B diagnostic](docs/patt-reference-ab.md), which compares the PattN Xray engine with official Xray
