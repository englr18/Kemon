Kemon desktop agent for Linux
==============================

Kemon lets you control this PC from your phone: status, pairing with a
phone, and touchpad/keyboard input. This tarball contains the agent
binary (kemon-agent), the kemon-launch helper, the kemon.desktop app-grid
entry, the kemon.png icon, this README, and the LICENSE.

Requirements
------------
- glibc >= 2.35. Check yours with:  ldd --version
- Supported distros: Ubuntu 22.04+, Debian 12+, Fedora 36+, Arch, openSUSE.
- RHEL / Rocky / AlmaLinux 9 ship glibc 2.34 and are NOT supported (the
  binary will not run there); build from source on those systems instead.
- Runtime library libxkbcommon.so.0 (a missing library is the first
  failure on a fresh system):
    Debian/Ubuntu:  sudo apt install libxkbcommon0
    Fedora:         sudo dnf install libxkbcommon
    Arch:           sudo pacman -S libxkbcommon
    openSUSE:       sudo zypper install libxkbcommon0
  Test with:  ldconfig -p | grep libxkbcommon
- A D-Bus session bus (for the tray icon), as on any normal desktop.

Install
-------
From inside the extracted kemon-agent-<version>-linux-x86_64/ directory
(the tarball extracts into that directory):

  mkdir -p ~/.local/bin ~/.local/share/applications \
           ~/.local/share/icons/hicolor/512x512/apps
  cp kemon-agent kemon-launch ~/.local/bin/
  chmod +x ~/.local/bin/kemon-agent ~/.local/bin/kemon-launch
  cp kemon.desktop ~/.local/share/applications/
  cp kemon.png ~/.local/share/icons/hicolor/512x512/apps/kemon.png

That is all that is needed: the desktop entry runs "Exec=kemon-launch",
so kemon-launch must be found on your PATH (which includes ~/.local/bin
on most distros), and it looks for the agent binary on PATH first, then
in ~/.local/bin/kemon-agent, /usr/local/bin/kemon-agent,
/usr/bin/kemon-agent, and ~/kemon-agent. To install system-wide instead,
copy kemon-agent and kemon-launch to /usr/local/bin (or /usr/bin) with
sudo; the launcher recognises those locations too. The icon goes to the
hicolor path above so the entry's Icon=kemon resolves to the real logo.

Start Kemon from the app grid, or run kemon-agent (or kemon-launch, which
starts the agent if needed and opens its status page) from a terminal.
Override the binary location with KEMON_BIN=/path/to/kemon-agent if you
ever run it from somewhere unusual. On GNOME the tray icon needs the
"AppIndicator and KStatusNotifierItem Support" shell extension; without
it, use the app-grid entry, which opens the same status page.

Upgrade
-------
Replace the binary and restart the agent; do not keep two versions
around:

1. Quit the running agent (tray icon -> Quit).
2. Copy the new kemon-agent over the old one, e.g.:
     cp kemon-agent ~/.local/bin/kemon-agent
   (Redo the other cp steps above if the launcher, desktop entry, or
   icon changed.)
3. Delete any other copies you may have left in ~/kemon-agent,
   /usr/local/bin, or /usr/bin, so the launcher cannot find a stale
   version before the new one.
4. Start the agent again.

Uninstall
---------
Quit the agent, then remove the copied files:

  rm ~/.local/bin/kemon-agent ~/.local/bin/kemon-launch \
     ~/.local/share/applications/kemon.desktop \
     ~/.local/share/icons/hicolor/512x512/apps/kemon.png

Remove the /usr/local/bin or /usr/bin copies instead if you installed
system-wide.

Input injection notes
---------------------
- X11: XTest is the primary path, including Unicode text typed through
  the X keyboard mapping.
- Wayland: input goes through the XDG RemoteDesktop portal (v2). You
  approve a one-time consent dialog; the permission is persisted, so
  reconnects do not re-prompt. If consent is denied or revoked, the tray
  shows "Input unavailable" and injection stops - there is no silent
  fallback. Use the tray's "Request input permission again" (or the
  Setup help page) to re-approve without restarting.
- uinput fallback (opt-in only): set KEMON_UINPUT=1 to allow a virtual
  evdev device, for X11 apps that ignore synthetic XTest events and for
  Wayland compositors without portal v2. uinput needs write access to
  /dev/uinput, so run the agent as root or add a udev rule:
      KERNEL=="uinput", GROUP="input", MODE="0660"
  plus membership in the input group (sudo usermod -aG input $USER),
  then log in again. Without the opt-in, uinput is never used.
