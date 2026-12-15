# User-level tray agent with a documented UAC limitation

The 1.0 desktop agent runs as a user-level background app with a tray icon, not a privileged service. Synthetic input therefore does not reach elevated windows or UAC prompts; we document that limitation prominently and defer a service-based option to 1.1.

A privileged service would remove the limitation but would run continuously with system rights and require installer-level setup, which conflicts with the goal of a lightweight, auditable, MIT-licensed agent.

## Consequences

- Elevated windows and UAC prompts cannot be controlled in 1.0; this is a documented limitation, not a bug.
- The privilege boundary gives no local process a shortcut to system-level input injection.
