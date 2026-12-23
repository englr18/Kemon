---
name: "Kemon Sage & Lime"
description: "Light-first, tactile sage-and-lime design system for the Kemon wireless keyboard and mouse Android application."
---

## Overview

Kemon turns an Android phone into a low-latency, encrypted wireless keyboard and mouse over local Wi-Fi. The interface pairs a calm, **sage-tinted canvas** (`#E8EBE6`) with pure **white cards** (`#FFFFFF`) and **near-black olive ink** (`#0E0F0C`), using surface contrast as the primary elevation cue. A single vivid **lime-green** (`#9FE870`) serves as the universal primary CTA and active control accent—paired with deep **forest ink** (`#163300`)—while a dedicated semantic palette (`#2EAD4B` connected green, `#FFD11A` reconnecting amber, `#D03238` error red) handles status without competing with primary actions. Every interactive target meets or exceeds 48px with generous `24px` pill-rounded cards and `9999px` pill controls.

## Colors

The palette pairs **Sage Canvas** (`#E8EBE6`) and **Pure White Cards** (`#FFFFFF`) with **Botanical Lime** (`#9FE870` primary paired with `#163300` forest ink) and soft lime-pale tints (`#E2F6D5` with `#163300` text). Primary lime is reserved strictly for CTAs and active states; connection status uses its own positive green (`#2EAD4B`). In dark mode (follows the system setting in 1.0; no in-app theme selector until 1.1), surfaces flip to deep olive-black (`#0E0F0C` canvas, `#181A15` cards) with sage-white ink (`#E8EBE6`) and vivid lime (`#9FE870`) accents on deep forest containers (`#163300`).

```yaml
colors:
  status-connected: "#2EAD4B"
  status-reconnecting: "#FFD11A"
  status-disconnected: "#D03238"
  # Agent tray-icon states (UX-SPEC D2): Connected #2EAD4B, Pairing open #FFD11A,
  # Input unavailable #D03238, Paused #6E706D, Waiting #454745.
  light:
    primary: "#9FE870"
    on-primary: "#163300"
    primary-container: "#E2F6D5"
    on-primary-container: "#163300"
    secondary: "#454745"
    on-secondary: "#FFFFFF"
    secondary-container: "#D9DDD6"
    on-secondary-container: "#0E0F0C"
    tertiary: "#054D28"
    on-tertiary: "#FFFFFF"
    tertiary-container: "#C5EDAB"
    on-tertiary-container: "#163300"
    error: "#D03238"
    on-error: "#FFFFFF"
    error-container: "#FADBD8"
    on-error-container: "#A7000D"
    background: "#E8EBE6"
    on-background: "#0E0F0C"
    surface: "#E8EBE6"
    surface-dim: "#D5D9D2"
    surface-bright: "#FFFFFF"
    surface-container-lowest: "#FFFFFF"
    surface-container-low: "#DFE3DC"
    surface-container: "#FFFFFF"
    surface-container-high: "#E2E6DF"
    surface-container-highest: "#D4D8D0"
    on-surface: "#0E0F0C"
    surface-variant: "#DFE3DC"
    on-surface-variant: "#454745"
    outline: "#6E706D"
    outline-variant: "#D4D8D0"
    inverse-surface: "#0E0F0C"
    inverse-on-surface: "#E8EBE6"
    inverse-primary: "#9FE870"
    shadow: "#000000"
    scrim: "#000000"
  dark:
    primary: "#9FE870"
    on-primary: "#163300"
    primary-container: "#163300"
    on-primary-container: "#9FE870"
    secondary: "#B4B9B0"
    on-secondary: "#181A15"
    secondary-container: "#262922"
    on-secondary-container: "#E8EBE6"
    tertiary: "#7CE095"
    on-tertiary: "#054D28"
    tertiary-container: "#054D28"
    on-tertiary-container: "#C5EDAB"
    error: "#FFB4AB"
    on-error: "#690005"
    error-container: "#320707"
    on-error-container: "#FADBD8"
    background: "#0E0F0C"
    on-background: "#E8EBE6"
    surface: "#0E0F0C"
    surface-dim: "#0E0F0C"
    surface-bright: "#22251E"
    surface-container-lowest: "#080907"
    surface-container-low: "#121410"
    surface-container: "#181A15"
    surface-container-high: "#22251E"
    surface-container-highest: "#2D3128"
    on-surface: "#E8EBE6"
    surface-variant: "#22251E"
    on-surface-variant: "#B4B9B0"
    outline: "#868685"
    outline-variant: "#2E3229"
    inverse-surface: "#E8EBE6"
    inverse-on-surface: "#0E0F0C"
    inverse-primary: "#2EAD4B"
    shadow: "#000000"
    scrim: "#000000"
```

## Typography

**Quicksand** brings geometric clarity to screen titles and pairing codes, **Geist** handles all UI labels and settings descriptions with high legibility, and **Geist Mono** renders IP addresses, port numbers, latency telemetry, and special keycaps (`Ctrl`, `Esc`, `F1`–`F12`) with `tabular-nums`.

```yaml
typography:
  display-lg:
    fontFamily: "Quicksand"
    fontSize: 40px
    fontWeight: 700
    lineHeight: 48px
    letterSpacing: -0.5px
  display-lg-mobile:
    fontFamily: "Quicksand"
    fontSize: 30px
    fontWeight: 700
    lineHeight: 36px
    letterSpacing: -0.25px
  headline-lg:
    fontFamily: "Quicksand"
    fontSize: 28px
    fontWeight: 700
    lineHeight: 34px
    letterSpacing: -0.25px
  headline-md:
    fontFamily: "Quicksand"
    fontSize: 22px
    fontWeight: 600
    lineHeight: 28px
    letterSpacing: 0px
  title-lg:
    fontFamily: "Geist"
    fontSize: 18px
    fontWeight: 600
    lineHeight: 24px
    letterSpacing: 0px
  title-md:
    fontFamily: "Geist"
    fontSize: 16px
    fontWeight: 600
    lineHeight: 22px
    letterSpacing: 0px
  body-lg:
    fontFamily: "Geist"
    fontSize: 16px
    fontWeight: 400
    lineHeight: 24px
    letterSpacing: 0px
  body-md:
    fontFamily: "Geist"
    fontSize: 14px
    fontWeight: 400
    lineHeight: 20px
    letterSpacing: 0px
  label-lg:
    fontFamily: "Geist"
    fontSize: 14px
    fontWeight: 600
    lineHeight: 20px
    letterSpacing: 0.1px
  label-md:
    fontFamily: "Geist"
    fontSize: 12px
    fontWeight: 600
    lineHeight: 16px
    letterSpacing: 0.2px
  label-sm:
    fontFamily: "Geist"
    fontSize: 11px
    fontWeight: 500
    lineHeight: 14px
    letterSpacing: 0.25px
  mono-lg:
    fontFamily: "Geist Mono"
    fontSize: 24px
    fontWeight: 600
    lineHeight: 32px
    letterSpacing: 4px
  mono-md:
    fontFamily: "Geist Mono"
    fontSize: 13px
    fontWeight: 500
    lineHeight: 18px
    letterSpacing: 0px
  mono-sm:
    fontFamily: "Geist Mono"
    fontSize: 11px
    fontWeight: 500
    lineHeight: 14px
    letterSpacing: 0.1px
```

## Layout & Spacing

Mobile-first fluid grid (`390px` viewport) built on a strict `4px` / `8px` spacing rhythm with **Tactile Spacious** breathing room (`20px`–`24px` page margins and `12px`–`16px` card gutters). Primary controls live in the lower thumb zone so users can operate the touchpad, mouse buttons, and media controls one-handed, while mode selection lives on the home screen. Minimum interactive target size is `48px × 48px`.

```yaml
spacing:
  gutter-xs: 4px
  gutter-sm: 8px
  gutter-md: 12px
  gutter-lg: 16px
  gutter-xl: 20px
  page-margin: 20px
  section: 24px
```

## Elevation & Depth

Hierarchy relies on **surface contrast** rather than drop shadows: `surface` (`#E8EBE6`) forms the calm sage-tinted canvas, `surface-container` (`#FFFFFF`) elevates primary interactive cards and the touchpad surface with a subtle `1px` `outline-variant` (`#D4D8D0`) hairline, `surface-container-low` (`#DFE3DC`) grounds recessed wells and soft keyboard trays, and `surface-container-high` (`#E2E6DF`) defines secondary chips and tactile keycaps.

## Shapes

**Soft Pill Utility**: generous `24px` (`xl`) corner radii on device cards, primary action panels, and the main touchpad zone, `12px` on tactile keycaps and form inputs, and `9999px` full pills for connection status badges, mode launch pills, and primary buttons.

```yaml
rounded:
  sm: 8px
  DEFAULT: 12px
  md: 16px
  lg: 20px
  xl: 24px
  full: 9999px
```

## Motion & Micro-interaction

Input feedback is near-instantaneous (`80ms`–`100ms` ease-out) so keycaps and mouse buttons feel crisp and mechanical. Screen transitions and bottom sheets decelerate smoothly (`220ms`) and respect `prefers-reduced-motion`.

```yaml
motion:
  tap-feedback:
    duration: 80ms
    delay: 0ms
    timingFunction: ease-out
  state-change:
    duration: 120ms
    delay: 0ms
    timingFunction: ease-out
  surface-enter:
    duration: 220ms
    delay: 0ms
    timingFunction: cubic-bezier(0.2, 0, 0, 1)
  surface-exit:
    duration: 160ms
    delay: 0ms
    timingFunction: cubic-bezier(0.3, 0, 1, 1)
```

## Voice & Content Strategy

Copy is direct, technical without jargon, and sentence-cased throughout. Buttons use clear verb-first labels (`Connect`, `Pair Device`, `Add Manually`, `Retry`). Empty and error states explain the exact local-network cause and offer an immediate next step (for example, switching to manual IP entry if mDNS is blocked). Latency, port numbers, and pairing codes always use monospace tabular figures.

## Components

Component implementations live as individual HTML sticker sheet files in
`docs/design/components/` (kept locally, not tracked in git). Each file
contains the canonical, styled HTML components with
`<!-- COMPONENT: name -->` comment markers. Read each file before use.

- **Badge** → `docs/design/components/kemon_component_badge/code.html` — `badge-dot`, `badge-success`, `badge-warning`, `badge-error`
- **Button** → `docs/design/components/kemon_component_button/code.html` — `button-primary`, `button-secondary`, `button-primary-disabled`, `button-icon`, `button-with-icon`
- **Card** → `docs/design/components/kemon_component_card/code.html` — `card-elevated`, `card-action`, `card-interactive`, `card-interactive-2`
- **Toggle** → `docs/design/components/kemon_component_toggle/code.html` — `toggle-standard`, `toggle-standard-on`, `toggle-description`
- **Typography** → `docs/design/components/kemon_component_typography/code.html` — `typography-display`, `typography-body`, `typography-label`, `typography-mono`

Screen references live in `docs/design/screens/` (also local only), one
light and one dark HTML file per screen — for example
`docs/design/screens/kemon_device_list/code.html` and
`docs/design/screens/kemon_device_list_dark/code.html`. Screens are visual
references for their own issues; only the device list is implemented in 1.0.