# Mobile Remote

Use your Linux desktop from your Android phone, from anywhere. See the screen, use it like a touchpad, type with
the phone's keyboard, swap clipboards, and shut the PC down when you're done.

- **Phone:** an Android app (Android 10 or newer).
- **PC:** a small script that sets up [wayvnc](https://github.com/any1/wayvnc) for you, on **Hyprland, Sway or
  another wlroots Wayland compositor**. It does not work on GNOME or KDE.
- **Network:** [Tailscale](https://tailscale.com) (free) on both, so it works over mobile data and any Wi-Fi with
  no ports opened on your router.

Free, no ads, no account. Made by [Max T Media](https://maxtmedia.co.za) in Cape Town.

**Download:** https://maxt-apps.vercel.app/#mobile-remote

## Set it up

1. **Tailscale on both.** Install Tailscale on the phone (Play Store) and on the PC
   ([tailscale.com/download/linux](https://tailscale.com/download/linux)), and sign in to the same account on both.
2. **The PC side.** In a terminal on the PC:

   ```bash
   curl -fsSL https://maxt-apps.vercel.app/mobile-remote/install.sh | bash
   ```

   It installs the `mobileremote` command in `~/.local/bin`, offers to install wayvnc, qrencode, jq and openssl
   with your package manager (pacman, apt, dnf or zypper), makes a password and a certificate for this PC, starts
   the background service, adds **Mobile Remote** to your app launcher, and offers to add the key binding the
   Shut down button needs. Run it again any time to update; it keeps your password.

   Smooth video also needs [gpu-screen-recorder](https://git.dec05eba.com/gpu-screen-recorder) and a 64-bit Intel or
   AMD PC. On Arch, setup offers to install it. Without it the app shows the screen as pictures instead.
3. **The phone.** Install the APK from the download page (Android asks you to allow installs from your browser once).
4. **Connect.** On the PC, open **Mobile Remote** from the app launcher (or run `mobileremote qr`). Scan the QR code
   with the app's **Scan QR code** button or your camera. That's it: the PC is saved in the app.

The app checks for updates when it opens and installs them in one tap.

## Using it

| Gesture | Touchpad mode | Direct mode |
| --- | --- | --- |
| Drag | moves the pointer | drags where your finger is |
| Tap | left click | left click where you tapped |
| Two-finger tap | right click | — |
| Long-press | starts a drag | right click |
| Tap, then drag | drag (select, move windows) | — |
| Two-finger drag | scroll | scroll |
| Pinch | zoom | zoom |

The keyboard button types with the phone's keyboard. The ⋮ menu has picture quality, clipboard both ways, and
**Shut down PC**.

With smooth video, the picture setting **Auto** follows your connection: sharper when it's strong, lighter when it's
weak, so it keeps moving. On a strong connection it uses a lot of data (up to about 190 MB a minute); **Fast** never
goes above about 25 MB a minute.

## Commands on the PC

```
mobileremote setup      first-time setup (safe to run again)
mobileremote qr         show the QR code to connect a phone
mobileremote info       show the address, username and password to type in by hand
mobileremote start | stop | restart | status | logs
mobileremote password   make a new password (then scan the new QR code)
mobileremote lan on|off also allow connections on the home network without Tailscale (off by default)
mobileremote add-video  add or update smooth video on its own (setup does this too)
mobileremote uninstall  remove it again
```

## How it works, and how it stays private

- The PC runs **wayvnc**, a VNC server for wlroots compositors, as a systemd user service. It starts when you log in.
- wayvnc **only listens on the PC's Tailscale address**, so only devices signed in to your own Tailscale network can
  even reach it. (`mobileremote lan on` also opens it on your home network; it is off by default.)
- Every connection is **encrypted with TLS** (VeNCrypt X509Plain) and needs a **username and a random password**
  made on your PC. Nothing is shared between PCs, and there is no server of ours in the middle.
- **Smooth video** comes from a small helper that starts and stops with Mobile Remote. It only ever listens on the
  Tailscale address, and the phone proves it knows the password without sending it. The video itself is encrypted by
  Tailscale. See [`linux/video/PROTOCOL.md`](linux/video/PROTOCOL.md).
- The app **pins the PC's certificate**: the QR code carries its fingerprint, and if the certificate ever changes the
  app stops and asks before connecting.
- The **password is only in the QR code** and in `~/.config/mobileremote/` (readable only by you). Don't share a
  photo of the QR code. Made one public by mistake? Run `mobileremote password`.
- The Shut down button sends the key combo **Super+Ctrl+Alt+Shift+Power**; setup binds that (as a locked binding,
  so it works on the lock screen) to `systemctl poweroff` in your Hyprland or Sway config, or to
  `omarchy system shutdown` on Omarchy. Five keys including Power, so it's never pressed by accident.

## Limits

- **wlroots compositors only** (Hyprland, Sway, river, labwc, Wayfire…). Not GNOME, KDE or X11.
- **Tailscale is needed** on both the phone and the PC (or use `mobileremote lan on` at home only).
- It can turn the PC **off**, not **on**. If the PC sleeps or is off, it can't be reached.
- One screen at a time: with several monitors, wayvnc shares one of them.
- Android only, for now.

## Build it yourself

Android (needs JDK 17 and the Android SDK; set `sdk.dir` in `android/local.properties`):

```bash
cd android
./gradlew testDebugUnitTest assembleRelease
```

The APK lands in `android/app/build/outputs/apk/release/`. Without a signing key it's signed with your debug key,
which is fine for your own phone. To sign with a real key, point `MOBILEREMOTE_KEYSTORE` at a `keystore.properties`
file (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; `storeFile` is relative to that file).

The PC side is a bash script, [`linux/mobileremote`](linux/mobileremote), and the video helper in
[`linux/video`](linux/video), written in [Blood](https://github.com/anomalyco/blood). From a clone, run
`linux/setup.sh`: it builds the helper if you have Blood, and downloads the ready-built one if you don't.

### Project layout

```
android/   the phone app (Kotlin, Jetpack Compose). Its own small VNC client lives in app/src/main/java/…/rfb/
linux/     mobileremote (the PC script), video/ (the smooth video helper), install.sh (the one-line installer), setup.sh
release.sh how the maintainer ships a new version (builds, uploads to the download site, makes a GitHub release)
```

## Licence

MIT. See [LICENSE](LICENSE).
