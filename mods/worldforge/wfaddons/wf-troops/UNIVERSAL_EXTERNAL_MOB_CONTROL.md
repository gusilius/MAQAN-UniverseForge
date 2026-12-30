# Universal external Mob control

MAQAN's adapter-free baseline targets every entity extending Minecraft `Mob`.
The existing `ExternalMobController` remains the only command executor and uses
that entity's own goal selector, target selector, navigation and move control.
It does not replace the entity, EntityType, UUID, renderer, navigator or native AI.

## Baseline without a mod-specific adapter

- RTS order attachment: MOVE, FOLLOW, GUARD, ATTACK, HOLD and STOP.
- Native navigation is used for movement; the mob's own MoveControl remains in place.
- MAQAN owns the strategic order and target while the order is active.
- Native combat may execute when a compatible combat goal is detected and the
  target is within the permitted engagement reach.
- Capability discovery reports `rts_commandable`, `native_navigation` and
  `native_targeting` separately from optional mod capabilities.

## Optional capabilities

Adapters are required only where a mod exposes behavior outside Minecraft's
standard Mob contracts: custom flight controllers, swimming controllers,
teleportation, spell APIs, custom attacks, animation/model editing, or entities
that do not extend Mob. An adapter must report success only after the mod API
actually accepts the operation. Unsupported operations must remain visible as
unsupported; MAQAN must not silently claim that arbitrary behavior was applied.

## Compatibility boundary

This is broad support for Minecraft `Mob`, not a guarantee for every
`LivingEntity`. Non-Mob entities do not expose the same goal/navigation
contracts and require a separate, explicit bridge. GeckoLib is a rendering and
animation framework, not a universal locomotion or combat API.
