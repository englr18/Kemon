# Kemon

Kemon lets an Android **Phone** control a **PC** over the local network. The domain model separates long-lived authorization from live interaction so that a lost phone can be revoked without preventing it from ever pairing again.

## Devices and trust

**Phone**:
The Android device that sends input to a **PC**.
_Avoid_: client, handset, mobile

**PC**:
A Windows or Linux computer that a **Phone** may be paired with and control.
_Avoid_: host, server, target

**Device Identity**:
The durable identity a **Phone** presents during **Pairing**, to which a **Paired Device** is bound. A factory reset or reinstall gives the Phone a new Device Identity and therefore requires a new Paired Device.
_Avoid_: device key, IMEI, serial number

**Paired Device**:
An authorization on a **PC** that permits one **Phone** to control it, bound to that Phone's identity. It survives app restarts, IP changes, and network switches, and is removed only by **Revocation**.
_Avoid_: trusted device, saved device, device whitelist, trust anchor

**Display Name**:
The label for a **Paired Device**, supplied by the **Phone** at **Pairing** and independently renameable on each side. It is cosmetic: identity is the **Device Identity**, so a stale same-named entry remains until **Revocation**.
_Avoid_: device name, hostname, alias

**Revocation**:
Removal of a **Paired Device** from the **PC**. It ends every **Session** for that Phone immediately but does not permanently bar the Phone from pairing again.
_Avoid_: cabut pairing, unpair, disconnect, logout

## Pairing and connection

**Pairing**:
The act by which a **Phone** and a **PC** create a **Paired Device**, confirmed on the PC from a **Verification Value** shown there and entered or scanned on the Phone.
_Avoid_: connection, onboarding, login

**Pairing Attempt**:
One window opened by the user on the **PC** during which a **Verification Value** is shown and accepted at most five times. A new attempt issues a fresh Verification Value; there is no global lockout across attempts.
_Avoid_: pairing session, code attempt

**Verification Value**:
The short, human-comparable value shown on the **PC** during **Pairing**, entered on the Phone as a six-digit code or encoded in a QR code displayed beside it; both flows require one explicit confirmation on the PC.
_Avoid_: PIN, password, OTP

**Session**:
One live connection between a **Phone** and a **PC** carrying input on behalf of a **Paired Device**. A Session ends when the connection drops; the Paired Device remains. A new Session starts with no held keys or mouse buttons. In 1.0 a PC runs at most one Session; a new Session **preempts** the running one and its held state is released (ADR-0004).
_Avoid_: connection, link, pairing session

## Input

**Held Modifier**:
A modifier key (Ctrl, Alt, Shift, Win/Super) the **Phone** keeps pressed on the **PC**: by a finger on its keyboard button, or **latched** by a double-tap so it stays down without one. Held state belongs to the **Session**: the agent releases it on connection loss or heartbeat timeout, and a new Session starts with none (SPEC section 8).
_Avoid_: sticky key, modifier lock

**Key Code**:
The logical identity of a key on the wire — a FR-08 special-key name, a FR-09 modifier name, or one ASCII letter — independent of the PC keyboard layout. Text is never sent as key codes and key codes are never sent as text (SPEC section 5).
_Avoid_: scan code, character code
