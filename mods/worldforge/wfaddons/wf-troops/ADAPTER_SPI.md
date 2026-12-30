# Optional external-mob adapter SPI

wf-troops exposes an optional integration SPI for mods that add custom Mob movement,
combat, abilities, or AI. The core mod does not depend on those mods and does not replace
their entities, renderers, navigation objects, or AI goals.

## Register an adapter

Compile the integration addon against the wf-troops API as a compile-only dependency.
Implement ExternalMobProfileAdapterRegistry.Adapter and provide a public no-argument
constructor. Add this service descriptor to the integration addon jar:

    META-INF/services/dev.worldforge.troops.mc.ExternalMobProfileAdapterRegistry$Adapter

The file contains the fully-qualified provider class name, one provider per line.
wf-troops discovers providers during Forge common setup. The integration addon itself
should be optional in its mods.toml dependency declaration; users without the target mod
must still be able to launch the game.

## Contract

- supports(Mob) must be cheap, side-effect-free, and return false for unrelated entity types.
- capabilities(Mob) reports only capabilities the target mob actually exposes.
- apply(...) applies only profile properties understood by the target mod's public API.
- navigate(...) returns true only after the native mod navigation accepted the requested path.
- supportsMovementMode(...) and applyMovementMode(...) must use the mob's existing movement
  implementation. Never replace its MoveControl or PathNavigation with a guessed substitute.
- onCommand(...) receives deduplicated MAQAN order changes (MOVE, ATTACK, HOLD, FOLLOW,
  GUARD, etc.) and STOP. It is the preferred bridge to the mod's own order API.
  It must not disable native AI: native behavior remains active unless the order conflicts.
- supportsNativeCombat(...) explicitly declares that the native combat loop can execute while
  MAQAN arbitrates movement and target permissions.
- supportsControl/beginControl/endControl are legacy, explicit reversible suspension leases.
  They are not acquired by ordinary RTS attachment and must not be used as the normal order path.
- activateAbility(...) returns true only when the ability really started; false lets the
  controller use its regular fallback.

Do not cache entity instances beyond their loaded lifetime. Store durable configuration in
profile extension data and keep runtime references keyed by UUID only when necessary.
Adapters must tolerate unload/reload and return false for unsupported operations instead of
pretending that an operation succeeded.
