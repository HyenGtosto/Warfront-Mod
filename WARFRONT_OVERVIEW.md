# Warfront Mod — Architecture Overview & Milestone Tracker

**Target Platform:** Minecraft 1.21.1 / NeoForge 21.1.x / GeckoLib 4.7.4 (`mod_version = 0.2.35`)  
**Purpose:** Architectural reference, design invariants, bug-fix pitfall history, completed milestone checklist, and planned roadmap. Consult before proposing or making changes.

---

## 1. Core Architecture & Invariants

Warfront turns Minecraft's local mob spawning into persistent regional territory warfare across Overworld grid regions.

### Non-Negotiable Invariants
1. **Decoupled Layers:**
   - **Strategic Layer:** $128 \times 128$ block regions, faction clusters, frontlines, ownership, domino capture, resistance, and stability (`RegionData`, `RegionCaptureService`, `RegionBalanceCalculator`, `RegionTopologyService`, `RegionVisibilityService`).
   - **Tactical / Mission Layer:** $64 \times 64$ block subregions, waves, objectives, HUD updates, and capture thresholds (`ActiveCampaignMissionManager`).
   - **Physical Base Layer:** Stored authoritative block coordinates (`RegionState.baseAnchor()`), decoupled from region centers.
   - **Entity Combat & Animation Layer:** Custom GeckoLib 4.7.4 models, stance state machines, telegraphing animations, and contact-frame damage delays. Combat logic never mutates macro territory math directly.
2. **Deterministic Worldgen with Persistent Authority:**
   - Unvisited regions compute baseline ownership, `BaseTier`, and anchors deterministically from `(worldSeed, regionX, regionZ, salt)`.
   - Once visited or modified, `RegionState` (including `baseAnchor` and `cluster_id`) is persisted in Overworld NBT (`RegionData`) and becomes authoritative. Downstream systems always read stored state rather than re-rolling worldgen.
   - Cluster IDs use `RegionData.encodeClusterId(int x, int z)` (`ChunkPos.asLong(x, z) ^ 0x9E3779B97F4A7C15L`, mapping `0L -> 1L`) so cluster `(0, 0)` never collides with the `0L` unset sentinel, and persist in both region and subregion NBT.
3. **Tier Preservation (No Downgrade Cascades):**
   - Faction clusters do not vanish due to terrain or rivers.
   - Base placement only attempts the rolled tier (`BASE_TIER_3` Mega Base, `BASE_TIER_2` HQ, `BASE_TIER_1` Outpost). If terrain fails to fit it, the region stays owned at `BASE_TIER_0` (wilderness / territory flag) and never cascades down to a lower base tier.
4. **Zero-Chunk-Load Worldgen & Session-Resident Caches:**
   - Map rendering, raw region queries (`generateRawRegionState`), and cluster candidate selection (`getOptimalCellCluster`) never force chunk loads or 3D noise density evaluations (`getBaseHeight`).
   - Map rendering, terrain classification, and worldgen land checks share a lock-free $4 \times 4$ quart-resolution session cache using `level.getNoiseBiome(x >> 2, y >> 2, z >> 2)` with climate-estimated surface height and upward cave-biome bypass, pre-baked in parallel on `ServerStartedEvent`.
   - 3D noise router surface checks (`WORLD_SURFACE_WG` vs. `OCEAN_FLOOR_WG`) run only during physical base placement (`findPhysicalBaseAnchor` when `calculateStrength == true`) across 9 footprint points (center, 4 corners, 4 edge midpoints) to detect unloaded surface water and true slope ($\Delta Y$).
5. **Native NBT Structure Templates:**
   - Buildings, fortresses, outposts, and HQs use native Minecraft `.nbt` templates under `src/main/resources/data/warfront/structure/...`. Hardcoded block-by-block Java architecture is forbidden; code only handles stepped foundations, air clearing, and minor dressing.
6. **Non-Recursive Alliance Checks & Ballistic Friendly Fire:**
   - Same-faction mobs never target or retaliate against each other. `AlliedFactionHelper.isAllied(...)` checks `isPillager`, `isUndead` (`Zombie`, `AbstractSkeleton`, or `UNDEAD_HORDE` ID), scoreboard teams (`a.getTeam().isAlliedTo(b.getTeam())`), and persistent NBT `squadId`/`faction` directly—never calling `Entity.isAlliedTo` re-entrantly. `LivingChangeTargetEvent` cancels ally targets without calling `mob.setTarget(null)`.
   - Rifleman bullets and Cannoneer cannon bombs deal friendly fire damage (passing harmlessly through allied Ironclad shields) without triggering faction infighting. Line-of-fire safety: Riflemen hold fire for any obstructed ally; Marksmen hold fire for fellow Marksmen normally, and for all allies under Commander Flag Rally (alongside Rapidbows and Cannoneer blast-zone checks).
7. **Universal Player Territory Baseline:**
   - All player territory captures (Claim Cores, campaigns, Field Battles, wilderness defenses, admin commands) start at flat **20.0 Resistance / 20.0 Stability** (subregions at 20.0 Stability).
8. **Dedicated-Server Isolation, Session Lifecycle & Async I/O (`v0.2.0`):**
   - S2C network payloads never import `net.minecraft.client.*` or `com.warfront.client.*`; client handling routes through `WarfrontClientPayloadHandlers` via `WarfrontPayloads`. C2S packets validate server player, Overworld dimension, OP permissions (`DEBUG`), Fog-of-War reachability, bounds, rate limits, and UTF-8 string lengths.
   - `WarfrontSessionLifecycle` centralizes `resetAllServerState()` on world lifecycle boundaries and `onPlayerLoggedOut(...)` pruning.
   - `RegionData` binds strictly to the Overworld (`level.getServer().overworld()`). `WarfrontWorldLogger` writes asynchronously on a daemon executor; `PlayerConstructionTracker` defers fortification cleanup without synchronous `level.getChunk` loads.
9. **Blockbench-to-GeckoLib Coordinate Parity & Server Thread Safety:**
   - Client animation state logic never runs on the server thread.
   - Blockbench `.bbmodel` animations (forward torso lean $-X$, forward leg/arm swing $+X$, knee flexion $-X$, forearm curl $+X$) require the standard Blockbench export transform ($\text{geo.x} = -\text{bb.x}$, $\text{geo.y} = -\text{bb.y}$, $\text{geo.z} = \text{bb.z}$) when exported to `.animation.json`.
10. **Dual-Language Localization (EN/TR):**
    - All user-facing strings use `Component.translatable(...)` keys; hardcoded literals are prohibited. `en_us.json` and `tr_tr.json` maintain 1:1 key parity (651 keys as of `v0.2.0` cleanup).

---

## 2. World Partitioning & Strategic Territory

```text
               STRATEGIC REGION (128 × 128 Blocks / 8 × 8 Chunks)
    ┌───────────────────────────────┬───────────────────────────────┐
    │        Subregion (0, 0)       │        Subregion (1, 0)       │
    │     64 × 64 Blocks (4×4 Chk)  │     64 × 64 Blocks (4×4 Chk)  │
    ├───────────────────────────────┼───────────────────────────────┤
    │        Subregion (0, 1)       │        Subregion (1, 1)       │
    │     64 × 64 Blocks (4×4 Chk)  │     64 × 64 Blocks (4×4 Chk)  │
    └───────────────────────────────┴───────────────────────────────┘
```

* **Strategic Region ($128 \times 128$ blocks / $8 \times 8$ chunks):** Holds owner, resistance (0–100), stability (0–100), `BaseTier`, `cluster_id`, `baseAnchor`, and active sieges.
* **Subregion ($64 \times 64$ blocks / $4 \times 4$ chunks):** 4 per region (`(0,0)`..`(1,1)`), serving as the unit for missions, patrols, and wave defense.
* **Base Baselines & 3×3 Aura Boosts (`RegionBalanceCalculator`):**
  - **Base Baselines:** `BASE_TIER_3` Mega Base (`75R / 70S`), `BASE_TIER_2` HQ (`65R / 60S`), `BASE_TIER_1` Outpost (`50R / 35S`), `BASE_TIER_0` Wilderness (`20R / 20S`). Biome modifiers do not affect region stats (they apply only to mission selection and spawn doctrine).
  - **Surrounding Base Boosts (`calculateSurroundingBaseBoosts`):**
    - Mega Base: `+20.0R / +25.0S` to 4 cardinal neighbors.
    - Headquarters: `+10.0R / +25.0S` to 4 cardinal neighbors.
    - Outpost: `+20.0R / +5.0S` across the full $3 \times 3$ box (corners included).
  - **Cardinal Cohesion Refresh:** Capturing a region refreshes stored cardinal cohesion (`+2.0R / +5.0S` per cardinal ally, preserving war-timeout hardening) on its 4 cardinal AI neighbors via a flat depth-1 update without calling `setRegion`.
  - **Player Fortification Stat Boost:** Each operational Friendly Mortar in a Humanity region adds `+5.0R / +5.0S` (capped at 4 mortars / `+20.0`).
* **Domino Capture Thresholds & Manual Collapse (`RegionBalanceCalculator`, `RegionCaptureService`):**
  - **Attacking AI Regions:** Effective defender stability maps to required subregions: `<= 30 -> 1`, `<= 52 -> 2`, `<= 75 -> 3`, `> 75 -> 4`. Floors: AI Outpost and HQ require `>= 2`; Mega Base requires `4`.
  - **Defending Player/Wilderness Regions (Loss Quota & Frontline Clearing):** Domino threshold (`1–4`) from attacking sources, encirclement, army presence, and resistance sets the defense **failure quota** $\text{maxLosses} = \max(0, 4 - \text{domino})$. Defense progresses strictly frontline-to-backline (`RegionTopologyService.computeDefenseFrontierMask`): only unsettled subregions bordering external attacking sources or permanently lost quadrants can be launched. Failed defense missions (including 20s abandon exhaustion) permanently flip that quadrant's bit in `lostSubRegionsMask` (`underSiege = false`, owned by `siege.attacker()`, enabling ambient `SubregionPatrolManager` patrols inside the fallen quadrant while `AttackRoamerManager` switches to march lines from remaining outer + internal breach edges across 4 canonical rotated patterns in `FrontlineShape` and excludes settled/opposite-wing segments). Exceeding `maxLosses` collapses the region immediately; clearing all reachable frontlines (`frontierMask == 0`) with losses within quota auto-wins defense and reclaims all 4 quadrants.
  - **Mandatory Base Gate:** Collapse stays blocked until all mandatory base missions in the region are completed (`areAllMandatoryBaseMissionsCompleted`; bypassed for pure-defense sieges).
  - **Manual Player Collapse:** Player attacks do not auto-collapse upon hitting quota—players either click **"Collapse Region"** (`CollapseRegionPayload`) or let the campaign timer expire, both routing through `RegionData.collapseRegionForHumanity` (preserving completed salvage sites, restoring incomplete temporary sites, clearing HUDs). AI attacks, player defenses, and Field Battles auto-resolve.
* **Outpost-to-Headquarters Promotion:**
  - AI-owned Outposts (`BASE_TIER_1`) upgrade to HQ (`BASE_TIER_2`) when all 8 neighbors in their $3 \times 3$ box belong to the same faction, none of the 9 regions are under siege, and a valid dry-land $52 \times 93$ HQ anchor exists (`failedHqUpgradeAnchors` caches failed checks; proximity checks throttle to 200 ticks). `BASE_TIER_0` wilderness never upgrades.
  - Unvisited Outposts (`basePlaced == false`) upgrade immediately in metadata; placed Outposts wait until no player is in the region, clear the Outpost with crater-free foundation backfill (with unloaded-chunk fallback in `BasePlacementManager`), and queue the HQ.
* **Cluster Mobile Field Armies (`ClusterArmyManager`, `ClusterArmy`):**
  - **Anchoring:** Anchored to `BASE_TIER_2` HQs (1 per HQ; Mega Base clusters `clusterSize == 3` deterministically cap procedural HQ armies to 2 of their 4 procedural HQs; upgraded Outpost HQs and Size-2 HQs retain 1 each).
  - **Housing & Movement:** Occupy only `BASE_TIER_0` wilderness regions of the same faction and cluster, relocating across contiguous cardinal friendly regions every 10 minutes (12,000 ticks; 400 ticks in turbo). Severing friendly links traps the army in place.
  - **Stats & Decapitation:** Confer `+45.0R / +10.0S` intact, degrading to `+15.0R / +5.0S` if the parent HQ is lost (`hqDestroyed`).
  - **Combat Effects:** Occupied regions get $3\times$ AI attack priority + `+60` score bonus, force 100% flanking participation from bordering bases, raise attacking resistance in war timers, and raise player defense domino thresholds to `3–4`. When a player attacks an army-occupied region, the 4 subregions are replaced by a single whole-region **Unified Field Battle** (`MissionType.FIELD_BATTLE`, `ArmyFieldBattleMissionHandler`, `0xF` mask, single map button `subRegionMissionButtons[0]`); victory liberates the region and eliminates the army.
  - **Map Icons & Naming:** Replaces the wilderness banner with faction army emblems (battleaxe shield for Pillagers, biohazard crest for Zombies) and localized names (`[Ordinal] [Epithet] Legion / Cohort`, `Horde [Greek Letter]`).
* **Stat-Driven War Timers (`RegionBalanceCalculator`):**
  - Aggregated attacker resistance: $R_{\text{atk}} = \min(100, \max R + 5 \cdot (N - 1))$ across $N$ bordering attack sources.
  - **Attack Timer:** $T_{\text{attack}} = \text{clamp}(18.0 + 0.10 \cdot (R_{\text{atk}} - S_{\text{def}}),\; 10.0,\; 25.0)\text{ min}$, shifted by `WarfrontDifficulty`.
  - **Defense Timer:** $T_{\text{defense}} = \text{clamp}(20.0 + 0.10 \cdot (S_{\text{def}} - R_{\text{atk}}),\; 12.0,\; 30.0)\text{ min}$, shifted by `WarfrontDifficulty` (`200` ticks in turbo).
  - **Reinforcement Timer:** Base 6 min minus 1 min per bordering ally and minus 1 min (Mega Base) or 30s (HQ), scaled by `WarfrontDifficulty` (`400` ticks in turbo).
* **Warfront Difficulty (`/warfront difficulty [relaxed|normal|aggressive]`):**
  - Persisted per world in Overworld `RegionData` (`RELAXED = -1`, `NORMAL = 0`, `AGGRESSIVE = +1`), decoupled from vanilla difficulty and applied via `WarfrontDifficultyHelper`.
  - Scales war/reinforcement timers, AI attack & army cooldowns, simultaneous AI siege caps (`5 / 6 / 7`, excluding player campaigns), AI expansion chance (`45% / 60% / 75%`), siege roamer wave caps/intervals, patrol/scout cooldowns, and enemy squad sizes (`±2`, clamped `[2, 18]`), while respecting Peaceful suppression and `/warfront turbo`.

---

## 3. Factions, Units & Combat Systems

### 3.1. Factions
* **Humanity (`HUMANITY`):** Player-created factions and territory claims.
* **Pillager Conquerors (`PILLAGER_CONQUERORS`):** Conventional military army with 11 custom GeckoLib units, modular bases, and siege defenses.
* **Undead Horde (`UNDEAD_HORDE`):** Currently uses vanilla Zombie proxies; planned necromancy/infection roster and breach system are detailed in Section 10.
* **Piglin Expedition (DLC 1)** & **Ender Eclipse (DLC 2):** Planned future factions detailed in Section 10.

### 3.2. Custom Pillager Roster (11 GeckoLib 4.7.4 Entities)
All custom Pillagers extend `AbstractWarfrontPillager` (holding synced `CommanderOrder` state) and share `WarfrontGeoEntityRenderer<T>`.

1. **Pillager Warrior (`warfront:pillager_warrior`):** Battleaxe infantry with multipart tower shield (`PillagerWarriorShieldPart`) that blocks bullets, arrows, and melee; axe hits disable the shield for 10s (`shieldDisableTicks = 200`). Attacks while guarding (`performShieldAttack`).
2. **Pillager Scout (`warfront:pillager_scout`):** Region-scoped recon skirmisher (`RegionScoutManager`: 1 per Pillager region, spawning from border edges of the player-nearest eligible subregion; 5 min base cooldown / 3 min in rugged or dense terrain, 3 min per-subregion alarm cooldown `REINFORCEMENT_COOLDOWN_TICKS = 3600L`). Runs activity-biased open-vantage patrol waypoints (`20–45m` ring bias around nearby survival players), `16m`/`120°` close-range moving sight trigger, and `~140°` open-sightline spyglass horizon sweeps ($150^\circ$ arc, 30m base range / 40m on elevated terrain $Y \ge 105$, ignoring Creative/Spectator) firing the Goat Horn ("Seek") immediately after `12` exposure ticks (`0.6s`) to schedule staged reinforcements (`10–40s`), then engages with rapid 2-hit dagger attacks and smoke/retreat leaps. Hit during scan interrupts the alarm.
3. **Pillager Marksman (`warfront:pillager_marksman`):** Crossbowman (`FOLLOW_RANGE = 28.0D`, `attackRadius = 24.0F`) with Aim → Shoot → Reload state machine; locks facing during Aim/Shoot and retreats/spaces only while reloading.
4. **Pillager Commander (`warfront:pillager_commander`):** Backline officer with saber and standard. Uses a 12s melee hit-timeout to sheathe and fall back while keeping aggro, and issues 20s tactical orders on a 15s cycle via `CommanderOrder`:
   - **Offensive Formation (Sword Raise):** Expands player melee engagement slots from 2 to 4 with lateral flanking, speeds ranged reload/bolts by 25%, and disables Rifleman/Marksman hold-fire checks.
   - **Defensive Formation (Flag Rally):** Reduces player melee slots to 1, enables all-ally line-of-fire checks for Marksmen/Rapidbows and blast-zone checks for Cannoneers, and arranges reserve Warriors into a 1-block-gap shield wall.
   - On expiry, `MeleeEngagementManager` actively demotes excess melee units back to reserve perimeter.
5. **Pillager Armored Elite (`warfront:pillager_armored_elite`):** 1v1 duelist (`EliteDuelCombatController`) switching between greatsword and repeating crossbow. Chains 4 greatsword hits (`attack_1`–`attack_4`) whenever target is within $\le 3.5\text{m}$ with forward lunges, per-hit frontal arcs ($110^\circ, 150^\circ, 80^\circ, 40^\circ$), and finisher recovery freeze. Rolls a 30% shield-punish kick against blocking targets (disables shields 5.0s, 1.0 dmg, 4-block knockback; 1.75s whiff freeze if unblocked).
6. **Pillager Cannoneer (`warfront:pillager_cannoneer`):** Base-only parapet sentry with two-handed bombard (`culverin`). Chains 30-tick Aim → 17-tick Shoot (fires `cannon_bomb` on Tick 3) → 55-tick Reload → 60-tick Idle. Launches an arced non-destructive explosive (`Level.ExplosionInteraction.NONE`, 8.0 dmg, radial ladder-clearing knockback).
7. **Pillager Rapidbow (`warfront:pillager_rapidbow`):** Base-only tripod repeater emplacement. Anchors with locked $\pm 40^\circ$ yaw traverse ($3.5^\circ/\text{tick}$ max turn rate), zero knockback while deployed, $+2.0\text{m}$ forward bolt spawn, and fires a 10-bolt burst (1 bolt / 6 ticks over 3.0s). Rushing $< 3.0\text{m}$ after volley, target death, or flanking outside yaw triggers tripod pack-up and an 8-block spacing retreat.
8. **Pillager Ironclad (`warfront:pillager_ironclad`):** $1.2\text{m} \times 3.0\text{m}$ armored bulwark (`STEP_HEIGHT = 1.0625D`). 100% frontal damage/projectile immunity behind its wall shield, slow $3.5^\circ/\text{tick}$ turn rate, concussive shield bash ($3.5\text{m}$ knockback + Slowness/Nausea), and enraged speed when alone. 3-tier bodyguard AI: Tier 1 emergency guard for allies hurt within 100 entity ticks, Tier 2 crosshair ray interception ($d_\perp \le 1.8\text{m}$), Tier 3 proximity guard with 3.0m hysteresis.
9. **Pillager Rifleman (`warfront:pillager_rifleman`):** Bolt-action sniper with bayonet and 5-round internal magazine. Cycles bolt between shots, runs a 90-tick single-stage reload (adding rounds at ticks 20, 35, 50, 65, 80; interruptible by damage if ammo $> 0$), tops off out of combat, and bayonet-stabs within $\le 2.5\text{m}$ (or counter-stabs when hit within $3.0\text{m}$, 7.0 dmg). High-velocity (`4.8F`) armor-piercing rounds bypass vanilla wooden shields (blocked by upgraded redoubt shields) and deal calibrated damage (6.0 HP unarmored down to 2.0 HP vs. Full Prot IV Netherite). Upgrades Marksman spawns via `EnemyEntityResolver` at probability $P(R) = (R/100)^2$.
10. **Pillager Legionnaire (`warfront:pillager_legionnaire`):** Upgraded infantryman with spear, thrown `warfront:javelin_projectile`, and dynamic multipart buckler (`LegionnaireShieldPart`, 10 HP: sword 1, sword crit 2, axe 3, axe crit 4). Uses 4 stances (`Idle`, `Two-Handed Spear`, `Shield & Spear`, `Spearless Shield`), switching to Shield & Spear at $\le 50\%$ HP or when hit by player projectiles (ignoring allied bolts). Shield break hides shield bones and permanently locks Two-Handed Spear stance. Qualifying melee hits ($\le 3.0\text{m}$) unlock a single 50% javelin throw if the player disengages $> 10.0\text{m}$, followed by physical retrieval (`LegionnaireSpearRetrievalGoal`). Drops 1 single-use throwable `warfront:pillager_javelin` (stack 4, Trident throw physics `0.045D` gravity / `0.99D` drag, 16.0 dmg, left-click disabled) if killed holding a spear. Upgrades Warrior spawns at $P(R) = (R/100)^2$ under the independent `FIGHTER` upgrade quota.
11. **Pillager Alchemist (`warfront:pillager_alchemist`):** Backline support sharing the high-resistance `COMMANDER` slot 50/50 with Commander across all biomes. Evaluates Offensive Buffs (Speed/Strength), Defensive Buffs (Resistance/Regeneration), and Enemy Debuffs (Weakness/Slowness/Poison) within 4-block splash reach every 6s (dual-hand stacking, 1.5s throw delay, 20s vanilla splash durations) at splash coordinates avoiding ally debuffs and enemy buffs. Once per life below 60% HP, drinks a 10s invisibility potion and repositions.

### 3.3. Squad Doctrine, Patrol Lifecycles, Winter Hazards & Rendering
* **Regional Uniform Variants (`EntityTerrainVariant`):** Resolved on spawn from subregion primary `TerrainType` across 6 terrain groups (`STANDARD`, `DESERT`, `ARCTIC`, `FOREST`, `MOUNTAIN`, `SWAMP`), synced via `SynchedEntityData` (`TERRAIN_VARIANT`) and saved in NBT (`TerrainVariant`). Currently includes Desert Warrior, Arctic Marksman, and Arctic Rifleman (custom hooded parka model/texture, `crouch_*` states, no bayonet) textures.
* **Squad Quotas & Terrain Doctrine (`SquadUpgradeTracker`, `TerrainSpawnDoctrine`):**
  - Independent per-base-role upgrade caps: max 2 upgrades per base role for squads $\le 10$, max 3 for squads $> 10$ (Marksman→Rifleman and Warrior→Legionnaire track separately).
  - Squads keep a minimum 45% melee core (ranged capped at $\le 55\%$, Armored Elites $\le 2$). Open terrain multipliers (`DESERT`) stay balanced (`FIGHTER = 1.0`, `RANGED = 1.15`, `ARMORED_ELITE = 1.1`).
  - `MeleeEngagementManager` caps active melee attackers per player to 2 baseline slots (4 under Offensive Formation, 1 under Defensive Formation), holding surplus melee units 5–6m away with Elite priority on slot openings.
* **Patrol Lifecycles (`SubregionPatrolManager`, `PatrolSquad`, `ManagedSquadLifecycle`):**
  - Out-of-war cap: `MAX_SQUADS_PER_SUBREGION = 2` (3-squad `KILL_COUNT` and Scout emergency spawns still allowed). Player spawn scan radius is 64 blocks (1–4 immediate subregions), using 2D horizontal distance ($dx^2 + dz^2$) and border waypoints inset 4 blocks.
  - Controlled despawn (never `setPersistenceRequired()` on ambient patrols/scouts/roamers/HQ patrols): `MobDespawnEvent` returns `DENY` within 160m horizontal (and for custom-named mobs), `DEFAULT` beyond 160m or in Peaceful. Squads continuously unloaded for 600 ticks expire with idempotent cooldown refunds if never engaged in combat; short same-session unloads rehydrate via session tokens.
  - Chase leashing: 96m ambient / 128m Scout homing with 10s no-combat disengage. Formation movement uses normalized march speeds, 20-tick elastic pacing ($\pm 8\text{m}$), post-combat centroid rallying (8s or 75% within 10m), and quorum waypoint arrival ($\ge \lceil 0.65 \cdot \text{living}\rceil$, min 2 within 8m).
* **Snowy Biome Powder Snow Counterplay (`WinterHazardHelper`):**
  - `EnemyEncounterSpawner.isValidDryLandSpawn` rejects `Blocks.POWDER_SNOW`.
  - Upgraded/elite Pillagers (`Rifleman`, `Legionnaire`, `Elite`, `Commander`, `Scout`) spawn in snowy/arctic biomes with non-dropping `Items.LEATHER_BOOTS` (base Warriors/Marksmen do not). Unbooted Warfront mobs set `PathType.DANGER_POWDER_SNOW = 40.0F` (restored on reload) and run a periodic clamber lunge when trapped in powder snow.
* **Client GeckoLib Render & Culling Policy (`WarfrontGeoEntityRenderer<T>`):**
  - Per-entity `getShadowRadius(T)` with >24m shadow suppression, `0.015f` motion animation threshold, 96m hard render cutoff (bypassed by Spyglass / Optical Rangefinder Lens), 5-tick staggered outer-AABB occlusion raycasts beyond 6m (20-tick continuous grace, 0.45m vertical / 1.0m horizontal instant reveal), and per-entity bone-pose animation LOD (`0–14m` full, `14–30m` ~35 FPS, `30–50m` ~18 FPS, `>50m` ~9 FPS; full while scoping).
* **Artillery Entity Rule:** Mobile catapult mobs are scrapped. Large artillery engines exist only as 1-block functional blocks (Mortar, Giant Ballista).

### 3.4. Zombie Faction Bio-Stims & Overdose System (Phase 1)
Three recipe-free bio-stim injectors with 30-second level-1 effects, governed by a shared persistent tolerance pool (decays 1 per 40s):
* `warfront:combat_stim`: Speed I, Strength I, 48m client through-wall hostile marking, `-1` max heart.
* `warfront:acrobatics_stim`: Jump Boost I, Elytra-gated Space double jump, directional WASD double-tap dash (4s independent cooldowns), `-1` max heart.
* `warfront:healing_stim`: Regeneration I, Resistance I, Slowness I.
* **Overdose Rule:** Non-overdosed tolerance shows as a 2-level informational `warfront:stim_usage` effect. Exceeding 2 consecutive uses triggers Overdose—clearing all active effects (like milk), applying brief Wither I, and locking further stim use until tolerance decays back to 0.

---

## 4. Strategic Map, Visualization & Networking

* **Terminals, Views & Intel Feed (`RegionData.IntelLogEntry`, `RequestRegionMapPayload`):** `MapTerminalBlock` and `TestingMapTerminalBlock` open `RegionMapScreen`. Modes: `SCOUT` ($256 \times 256$ texels, local radius), `COMMAND` ($768 \times 768$ texels, visited campaign regions), `DEBUG` (global OP-gated view). Outside the Overworld, map opens skip biome sampling and display `"Cannot Get Intel"` with an empty log feed. Intel logs record visible `PlayerFaction` UUIDs at write time (`isRegionVisitedForFaction`), keep up to `200` server entries in NBT (`intel_entries`), and deliver the latest `30` entries matching the viewer's faction (`DEBUG` bypasses fog-of-war; players without a faction see none).
* **Quart-Resolution Terrain & Hillshading (`MapTerrainTextureBuilder`, `RegionMapPayload`):**
  - Unified $4 \times 4$ quart-resolution biome cache (`getNoiseBiome` with climate-estimated height and cave-biome bypass) powers $16\times$ terrain rendering with bilinear sub-chunk NW hillshading, shoreline rims, crisp 2-texel faction/province/siege borders, and compressed 8-bit palette delta terrain packets (`biomePaletteRgb` + `RegionTerrainPacketData`).
  - Compound terrain naming aggregates subregion profiles (feature-aware river thresholds: 8% region / 12% subregion, locking primary terrain to land when land $\ge 40\%$, compound descriptors when secondary $\ge 20\%$, e.g. "Rivery Plains", "Mountainous Jungle") plus a dedicated `HILLS` class (`Y=95–125` plateaus/meadows/cherry groves) displayed in the 5-box left-panel UI alongside `Resistance` and `Stability`.
* **War Overlays & Controls (`MapOverlayRenderer`, `MapActionPanelController`, `RegionMapState`):**
  - Hardware-accelerated vertex quad arrows (`RenderType.gui()`) with viewport culling; red combat masks only on active uncompleted subregions; pulsating crimson war borders and centered war icons (`war_attack.png`, `war_defense.png`, hidden while inspecting subregions) driven strictly by server-authoritative `activeWars` / `underSiege` state.
  - Local unconfirmed attack staging uses a single `stagedRegionKey` (cleared on region switch, confirm, cancel, or war end).
  - Right-side controls: 1-column stack of 4 square subregion buttons (replaced by a single full-width button `subRegionMissionButtons[0]` for Army Field Battles), plus **"Collapse Region"** (`CollapseRegionPayload`) once player attack quota and mandatory base objectives are met.
* **Server Security & Payload Isolation (`WarfrontPayloads`, `WarfrontClientPayloadHandlers`):**
  - All S2C payloads isolate client UI handling in `WarfrontClientPayloadHandlers` via `context.enqueueWork(...)`.
  - C2S handlers enforce server-player checks, Overworld gating, OP checks for `DEBUG` / `/warfront base locate`, per-player map snapshot rate limiting, Fog-of-War & reachability validation (`LaunchAttackPayload`), bounded UTF-8 lengths on faction payloads, and full commitment lockout (`CancelAttackPayload` blocks cancelling both attacks and defenses).

---

## 5. Player Groups, Factions & PvP Warfare

* **Storage & UI:** `PlayerFactionData` persists in `warfront_player_factions.dat` (create, join request/approve, invite, kick, leave, disband, color). Top-header `FACTION` tab (`FactionPanel` + views) shows scrollable member avatars (`PlayerFaceRenderer`), chat history with clickable `[ACCEPT]` join requests, and owner settings.
* **Membership Gate:** Unaffiliated players cannot place Claim Cores or launch regional wars.
* **Humanity vs. Humanity Field Battle (King of the Hill, `FieldBattleManager`):**
  - Unified $128 \times 128$ region-wide battle (no subregion split). Progress scales by player count differential (equal counts freeze), dirty-checked before HUD broadcast (`ActiveMissionHudOverlay`), and non-cancellable via `CancelAttackPayload`.
* **War Locks & Border Rules:** Contested regions lock against third-party interference. Attacking and wilderness defense reachability check exact adjacent unlost subregions (`RegionTopologyService.isFriendlyAttackBorderSub` / `hasFriendlyBorderEdge`, excluding `lostSubRegionsMask` quadrants so losing both bordering subregions blocks staging/gambits across that edge); multi-border assaults add converging arrows and `+5.0` flank resistance per extra source. Standing checks (`isPlayerInUnlostFactionSubRegion`) require an unlost faction subregion, and `AttackRoamerManager` enforces a 24-block minimum horizontal goal separation across up to 12 sampled frontline candidates.
* **Contested Wilderness Defense:** Bordering player factions can commit (`defenderPlayerFactionId`) to defend `Faction.UNCLAIMED` regions under AI attack; victory claims the region at `20/20` (`BASE_TIER_0`), failure cedes it to the AI.

---

## 6. Bases, Fortifications, Garrisons & Bridges

### 6.1. Base Tiers & Footprints (`ProceduralRegionGenerator`, `BaseTier`)
* **Mega Base (`BASE_TIER_3`, Size 3):** $100 \times 100$ footprint ($7 \times 7$ chunks, fixed canonical center `[14..114]`), 15% roll, requires $MD \le 3$ land domain. Pillager: Imperial Citadel; Undead: Heart of Infection.
* **Headquarters (`BASE_TIER_2`, Size 2):** $50 \times 90$ footprint ($52 \times 93$ NBT shell, $4 \times 6$ chunks), 60% roll, requires $MD \le 2$ land domain.
* **Outpost (`BASE_TIER_1`, Size 1):** $32 \times 32$ footprint ($29 \times 25 \times 29$ NBT template), 25% roll (Size 1 clusters center on Outpost with $MD \le 2$ territory).
* **Wilderness (`BASE_TIER_0`):** Territory claim with no fortress structure.

### 6.2. Cluster Generation & Base Placement (`GridClusterFactionGenerator`, `ProceduralRegionGenerator`)
* **Grid & Faction Parity:** Canonical `SEPARATION = 10`, `FACTION_BUFFER_DISTANCE = 2` (generator `bufferDistance = 3`), bipartite checkerboard parity `((cellX + cellZ) % 2) ^ worldToggle` guaranteeing 50/50 Pillager/Undead distribution.
* **Candidate Search & DMZ:** `getOptimalCellCluster` uses $O(1)$ quart-biome queries across a $3 \times 3$ interior grid (`margin = Math.max(4, separation / 4)`, Chebyshev distance $\ge 8$ from rival cell centers). Territory claims enforce a Chebyshev DMZ buffer ($\ge 2$ neutral unclaimed regions between opposing factions; no edge or corner touching).
* **Land & Water Rules:** Region land viability rejects inner $4 \times 4$ chunks with $> 50\%$ aquatic ratio. Base center must be dry solid land (no ocean, river, beach, or submerged surface). Submerged footprint caps: $\le 10\%$ Outpost, $\le 15\%$ HQ, $\le 20\%$ Mega Base. Mega Base centers require `isStrictlyValidMegaBaseFootprint` (zero ocean/beach, $\le 12.5\%$ river across 25 samples) plus all 4 cardinal $MD = 1$ neighbors verified dry land.
* **Fitness Scoring:** Physical anchor evaluation (`calculateStrength == true`) samples 9 3D surface points via `getSurfaceHeightAt` and scores $\text{Fitness} = -\text{WaterPenalty} - \text{SlopePenalty} + \text{TerrainBonus}$, where $\text{SlopePenalty} = 8\Delta Y$ ($\Delta Y \le 5$) or $8\Delta Y + 4(\Delta Y - 5)^2$ ($\Delta Y > 5$), and $\text{WaterPenalty} = 40 N_{\text{water}}$ (Mega Base) or $120 N_{\text{water}}$ (Outpost/HQ).
* **Placement & Repair Gate:** Chosen anchor saves to `RegionState.baseAnchor()`. Self-repair and garrison spawns strictly gate on `basePlaced == true` (bases place atomically via `BasePlacementManager` once footprint chunks load).

### 6.3. Pillager Outpost & Garrison
* **Structure:** $29 \times 25 \times 29$ template (`pillager_outpost.nbt`) via `TemplatePremadeStructure` (`yOffset = -1`), air clearing, and stepped foundations.
* **17-Mob Garrison:** 8 Tower Marksmen ($Y=8$, descending stairs via `OutpostMarksmanPatrolGoal` to $Y=5$ walkways), 1 South Main Gate Sentry ($Y=5$), 4 Courtyard Warriors ($Y=1$, 6m `MissionPostGuardGoal`), plus interior Floor 1 Warrior, Floor 2 Commander + 2 bodyguard Warriors, and Floor 3 ammo cache.
* **Lifecycle & Loot:** 3-minute (3,600-tick) passive respawns outside missions; mission start heals survivors, respawns dead guards, and runs `instantRepairBase` (periodic repair pauses in combat). On conquest, guards disperse (`POOF`), timers clear, and Outpost loot chests (4 tower, 2 barracks, 1 double chest via `OutpostLootManager`) gate post-war demolition in `PendingSalvageManager` until harvested/emptied (barrels excluded; inventories cleared via `clearContent()` on sortie defeat).

### 6.4. Pillager Headquarters (`PillagerHeadquartersGenerator`, `HQLayoutGeometry`, `HQGateAccessBuilder`)
* **Shell & Access:** Canonical $52 \times 93$ shell (`pillager_hq_shell.nbt`) rotated in code (E-W or N-S) across 2 subregions with heightmap excavation and tree-penetrating stepped cobblestone foundations (`#minecraft:leaves`, `#minecraft:logs`). Entrances $\ge 2$ blocks above exterior ground generate a 3-block landing pad and a $90^\circ$ side-turning 3-block-wide stair ramp descending toward the nearer terrain side. North and South gates use a double-portcullis controller (`HQGatePortcullisController`, 32 iron bars each) that permanently breaches at $\ge 25\%$ destruction.
* **Modular 40×40 Interior Wings (`HQWingContract`):** Two deterministic interior slots rotated to face the central courtyard:
  - *Keep:* `pillager_hq_commander_keep.nbt` ($36 \times 18 \times 38$, `BASE_KILL_COMMANDER`) — War Desks, office, belfry, map pavilion, stables, entrance bulwark.
  - *Intel Bunker:* `pillager_hq_intel_bunker.nbt` (`BASE_DESTROY_INTEL`) — roof antenna, war map tables, cipher vault.
  - *Supply Depot:* `pillager_hq_supply_depot.nbt` (`BASE_DESTROY_SUPPLIES`) — cargo portcullis, overhead crane, ammo bays.
* **60-Slot Garrison (`PillagerHQGarrisonDefinition`) & Ground Patrols (`HQSquadPatrolManager`, `HQSquad`):**
  - **Slots 0–48 (Fortress Shell — 49 mobs):** 4 Corner Towers (20: 4 loot-room Warriors, 8 outlook Rapidbows, 8 ballista-floor Warriors); 2 Long Side Walls (22: 8 Cannoneers, 12 Marksmen/Riflemen with $P(R)$ upgrade, 2 patrolling Ironclads); Entrance Walls (6: 4 Cannoneers, 2 gatehouse Elites); Ground Courtyard (1 gate-to-gate patrolling Ironclad).
  - **Slots 49–59 (Commander's Keep — 11 mobs):** Commander, watchtower Cannoneer, entrance Ironclad, office Elite, floor-1 Warrior, 2 floor-1 Marksmen, 2 map Rapidbows, 2 stables Scouts.
  - Wall sentries (`HQWallSentryGuardGoal`) guard outward and pursue players within 16 blocks of the shell perimeter. Wing combat is decoupled from Shell walls and the other Wing (which keep self-repairing).
  - Ambient patrols/scouts are suppressed inside HQ and Mega Base footprints and replaced by 2 HQ ground patrol squads (Elite leader, Marksmen/Riflemen, Warriors) patrolling the 4-corner exterior with a 35% gate detour chance through the courtyard (no `setPersistenceRequired()`).

### 6.5. Physical Player Fortifications (`AbstractTurretBlockEntity`, `AbstractPlayerFortificationBlockEntity`)
* **Placement Caps & Territory Fall (`PlayerConstructionTracker`):** Overworld only, requires player faction ownership of the region. Hard caps: **max 3 of each type per region** (up to 6 total heavy fortifications) and **max 2 combined per subregion**. If the region falls to AI, fortifications are destroyed (deferred safely without chunk-loading) and inventories voided; if taken by another player faction or vacated to wilderness, they go offline (zero fuel burn/targeting) while keeping lootable contents; under active siege they stay operational.
* **Friendly Mortar (`FriendlyMortarBlockEntity`):** Crafted from `SALVAGED_MORTAR_CORE`, iron blocks, and redstone. $3 \times 3$ subregion range ($1.9\text{ m/s}$ muzzle velocity, $0.05$ gravity), 6-slot UI (5 ammo + 1 fuel), conditional furnace burn (pauses unarmed), breech chambering (consumes shell immediately on load). 4 shell types:
  - **HE:** 2.8F crater + 11.0m lethal blast.
  - **Incendiary:** Napalm fire field + burn DoT.
  - **Airburst:** 25-block altitude fuse releasing 18 cluster bomblets (Mitchell's Best-Candidate sampling over 20m radius, 4–6 tick stagger, zero knockback, resets `invulnerableTime = 0`).
  - **Smoke (`SmokeScreenEntity`):** High-pressure zero-drift smoke cloud blinding inside and suppressing mob targeting via `LivingChangeTargetEvent`.
* **Giant Ballista (`FriendlyBallistaBlockEntity`, `PillagerBallistaBlockEntity`):** 1-block automated heavy turret ($15^\circ/\text{s}$ traverse, 15s cooldown, $3 \times 3$ subregion range, pitch limits $-25^\circ$ to $+35^\circ$, 70% entity center-of-mass full velocity lead, foliage/smoke LOS checks). Fires supersonic bolts ($7.0\text{ blocks/tick}$, $0.005$ gravity, 30.0 piercing dmg, 3D cylindrical sweep $0.55\text{m}$ radius, $2.0\text{m}$ near-miss shockwave knockback, pierces entities until hitting solid terrain). Player variant crafted from `HEAVY_PIVOT_BEARING`, iron, crossbow, redstone; coal-fueled with conditional pause.
* **Barbed Wire (`BarbedWireBlock`):** Passable auto-connecting defensive obstacle (`SINGLE`, `END`, `STRAIGHT`, `CORNER`) baked via `neoforge:obj` (`flip_v: true`, `transform` `[0.5, 0.0, 0.5]`), slowing entities by `(0.50, 0.50, 0.50)` and dealing `1.0` `warfront:barbed_wire` damage every 10 ticks (`PathType.DAMAGE_OTHER`).

### 6.6. Procedural River Arch Bridges & Crossing AI
* Adaptive stone-and-timber arch bridges (5–32 block spans) generate in Pillager subregions across river channels (`center depth >= 2`, $\ge 3/4$ orthogonal water continuity at $\pm 6, \pm 10$, multi-transect curved/moat scoring, inland slope profiling, flush bank landings, $3 \times 3 \times 2$ exit clearance, 2-block inland apron funnels).
* Squads and roamers route over river bridge bisectors in staggered columns (`isOnBridgeDeck` checks $|y - \text{deckY}| \le 1.75$; `isUnderBridge` routes trapped swimmers out via `getChannelEscapePos`).
* Bridge usability is verified via 3D BFS `isPathfindable` (solid floor, 2-block headroom, $\Delta y \in [-2, +1]$). If sabotaged, blocked, or stalled for $\ge 3\text{s}$ (60 ticks), the squad blacklists the bridge for 45s and wades across water (`PathType.WATER = 0.0F`, `WATER_SPEED = 1.15D` $\approx 0.5\text{ blocks/s}$, `MoveControl` anti-stall).

---

## 7. Tactical Missions & Salvage System

### 7.1. Deterministic Selection, S-Curve Tiering & Roster
* **Seeding & Quotas:** $\text{missionSeed} = \text{worldSeed} \oplus (\text{regionX} \times 73856093) \oplus (\text{regionZ} \times 19349663) \oplus \text{salt}$ with SplitMix64 mixing, `MAX_MISSION_TYPE_INSTANCES_PER_REGION = 2`, and `0.45` repeat dampening.
* **S-Curve Difficulty:** Deterministic per-subregion cubic Hermite smoothstep across $20 \le R \le 80$ (50/50 Easy/Hard at $R = 50$).
* **Mixed-Subregion Profiling & True Zero Exclusion:** Forbidden biome weights resolve strictly to `0.0` (never clamped to `0.001`). Elevation is excluded from mission weight selection (used only for squad doctrine and Scout range/cooldown). Subregions with a $\ge 20\%$ non-aquatic secondary terrain blend mission weights proportionally (hidden from HUD), with soft biome preference and dry-land fallback in `MissionSiteAnchorResolver`.
* **Active Tactical Roster (`PillagerMissionGenerator`, `UndeadMissionGenerator`, `com.warfront.mission.universal`):**
  - **Universal Easy:** `ELIMINATE_HOSTILES_EASY` (flat `0.7x` selection weight, base `25` kills, `1.2x` in Arid/Plains [`30`] and `0.8x` in Mountain/Wetlands [`20`], max `3` patrol squads, `30s` spawn cooldown, marches toward closest attacking-faction player with aggro-resetting stuck despawn).
  - **Universal Hard:** `ELIMINATE_HOSTILES_HARD` (flat `0.7x` weight, mutually exclusive per region with `ELIMINATE_HOSTILES_EASY`, base `50` kills [`60` Arid/Plains, `40` Mountain/Wetlands], max `3` squads, `20s` spawn cooldown, same hunting/despawn rules), `STRONGPOINT_ASSAULT` ($29 \times 29$ site: rotated $15 \times 7 \times 15$ native WW2 pillbox `universal/pillager_strongpoint_pillbox` on a circular organic biome mound with varied skirt elevation/depth/block mix, circular $1.5$-deep fixed-`Y` dug-only trench with irregular spruce/cobble bottom slabs skipped over empty terrain without synthetic dirt, outer 4-connected `barbed_wire` ring hugging natural ground with 2 entrance breaks; dual objective: eliminate 11 defenders incl. 3 slab-raised embrasure Rapidbows + destroy dynamic interior munitions targets; 2 reward chests), `OFFICER_HUNT` ($27 \times 12 \times 31$ native `universal/pillager_commander_camp` flush at `groundY` with biome-matched `Y=0`/downward slope foundation, 8-block corner trim, $3 \times 2$ central `commander_war_desk`, 3 tent single chests [`chests/officer_hunt_tent`] + 2 commander single chests [`chests/officer_hunt_commander`]; Phase 1 [`phaseIndex=1`]: kill Commander; Phase 2 [`phaseIndex=2`]: survive 45s or defeat 12 responders in 2 opposite-side approach groups of 6 [4 Fighters + 2 Ranged]), `ARTILLERY_BATTERY` ($23 \times 23$ site: rotated $21 \times 9 \times 21$ enclosed stone fortress `universal/pillager_mortar_emplacement` with 2 arched gates, interior wall stairs, 4 open-sky corner mortars on `salvaged_mortar_core` / `heavy_pivot_bearing` mounts, and open courtyard with 12 `ammo_rack` blocks + 2 reward chests; dual objective: eliminate 10-mob fixed wall/courtyard garrison incl. 2 wall Cannoneers, 4 wall Ranged, 2 Gate Fighters, 1 Armored Elite, 1 Alchemist + destroy 4 mortars), `WARHORN_TOWER` ($19 \times 19$ site: extended $7 \times 50 \times 7$ iron-bars tower `universal/pillager_warhorn_tower` with 4 tiers $\times 12$ tall, 2-tall circular `iron_bars` perimeter without terrain edits, 2 Rapidbows + 2 Ironclads at tower legs; Phase 1: destroy all 4 `warfront:warhorn` blocks within 120s; Phase 2: defeat cohesive 6-mob outer warband approaching from outside).
  - **Biome-Specific Pillager Missions (28 active across 7 tactical biomes — Ocean excluded):** 14 Easy (`TUNDRA_SUPPLY_CACHE`, `TUNDRA_SNIPER_HUNT` [4 Arctic Riflemen with crouched overwatch, `<=10m` stand-up cancel, escape-run & relocate-only reload], `MOUNTAIN_LOOKOUT_POST` [outer $\pm 5$ fence-hugging `TowerCornerPatrolScoutGoal`], `MOUNTAIN_RIDGE_CAMP` [twin $17 \times 17$ ridge camps, 16 defenders, JSON loot tables `mountain_ridge_camp_weapons`/`mountain_ridge_camp_food`], `SUPPLY_CONVOY` strictly in Grasslands/Plains, etc.) + 14 Hard across **Highlands** (4, incl. `MOUNTAIN_BEACON_BASTION` [both summit redstone blocks required with drop suppression] and `MOUNTAIN_RIDGE_BATTERY` [3 $7 \times 7 \times 5$ `mountain/mountain_mortar_tower` stone/deepslate-brick mortar towers connected in a terrain-following straight line by two 3-wide Lipschitz-stepped walls with 1-block walk corridors & opposite flank access stairways; 3 mortars, 3 Cannoneers + 2 Rapidbows + 2 ground-landing Ironclads]), **Woodlands** (4), **Wetlands** (4), **Arid** (4), **Grasslands** (3: 2 Easy, 1 Hard), **Glacial Arctic** (4: `TUNDRA_SUPPLY_CACHE`, `TUNDRA_SNIPER_HUNT`, `TUNDRA_HEATING_FURNACE`, `TUNDRA_SNOW_MINEFIELD`), and **Riverlands** (4: `RIVER_FISHING_VESSEL` `15×11×7` + boats [Easy #2 & compact fallback], `RIVER_CARGO_BARGE` `25×13×11` [Easy #1], `RIVER_PRISON_BARGE` `32×15×11` [Hard #1, shared 3-segment bow/mid/stern hull + 3 iron-door cell locks & invulnerable `warfront_prisoner` Villagers], `RIVER_SHIPYARD` [Hard #2, Shore-mode or Lake Floating-mode composite + `>= 50%` crane destruction]), with stepped foundations / riverbed pilings and deck-contained garrisons (`PathType.WATER = -1.0F`, `TrenchGarrisonLeashGoal`).
  - **River Profiling & Water-Safe Lifecycle (`TerrainClassifier`, `SubregionWaterMap`, `WaterSiteAnchorResolver`, `MissionSiteSnapshotManager`):** Subregions with `> 50%` river quarts lock mission profile to `TerrainType.RIVER` with zero secondary blending and `0.0` weight on all universal missions (`ELIMINATE_HOSTILES_*`, `WARHORN_TOWER`, `ARTILLERY_BATTERY`, `STRONGPOINT_ASSAULT`, `OFFICER_HUNT`). `SubregionWaterMap` uses `76×76` 2D BFS shore distances, treats river surface `ICE`/`FROSTED_ICE`/`PACKED_ICE` as `WATER` (left intact around hulls for an ice-stuck look), and masks bases and `SubregionBridge` (+3 blocks). Templates place with `keepLiquids = false` so interiors stay dry; post-restart fallback demolition persists `water_restore_y` + `dry_land_box` so water columns never revert to underwater air cavities or grass slabs. Unplaceable fragmented rivers fall back to `RIVER_FISHING_VESSEL` first and `ELIMINATE_HOSTILES_*` last.

### 7.2. Mandatory Base Missions
* **Outpost:** `OUTPOST_DESTROY_BUILDING` (1 subregion).
* **Headquarters:** `BASE_KILL_COMMANDER` + 1 deterministic secondary (`BASE_DESTROY_INTEL` or `BASE_DESTROY_SUPPLIES`) across 2 subregions (additive SplitMix64 mixer, insulated from reinforcement salt).
* **Mega Base:** 6 variants across 4 subregions (`COMMAND_BUNKER` anchor + `BREAK_THE_WAR_ROOM`, `MUNITIONS_DEPOT`, `BREAK_THE_GATES`, `SILENCE_THE_GUNS`, `SEVER_COMMUNICATIONS`).

### 7.3. Structure Spawning, Salvage & War Commitment
* **Trigger & Guard:** Structures and garrisons generate when an attacker enters the $3 \times 3$ subregion range ($192 \times 192$ blocks); `temporaryStructuresBuilt` prevents duplicate builds.
* **Three Decay Outcomes:**
  1. *0 Missions Completed on Timeout:* Immediate decay via `MissionSiteSnapshotManager` with `POOF` particles.
  2. *Subregion Won, War Lost:* Prize blocks disarm for salvage during the war, then decay when the war timer expires.
  3. *War Won:* Completed sites with unmined prize blocks/chests persist via `PendingSalvageManager` until the last prize block is broken or chest emptied; incomplete temporary sites revert on capture.
* **Sabotage vs. Salvage & Regional Salvage Matrix:**
  - *Sabotage Blocks:* Low blast resistance (0.5F) objective targets (Ammo Crates, Shield Relays, Signal Fuses).
  - *Salvage Prize Blocks:* Indestructible during combat (`DISARMED = false`), disarming on victory to drop installation cores (`SALVAGED_MORTAR_CORE`, `HEAVY_PIVOT_BEARING`, `REINFORCED_REDOUBT_PLATE`, `ACOUSTIC_WAR_HORN_RELAY`, `COMMANDER_BATTLE_STANDARD`) plus regional salvage (`OPTICAL_RANGEFINDER_LENS`, `CURED_SIEGE_TIMBER`, `GIANT_BOLT_BUNDLE` = 16 bolts, `ALCHEMICAL_SULFUR_SLAG` 4× fuel, `FROST_TEMPERED_HEATSINK`, lootable `CRYO_ARTILLERY_SHELL`).
* **Wall-Breaker Distress System (`WallBreakerDistressManager`, `EvacuateBlastZoneGoal`):** Runs every `20` ticks across active Pillager missions using 3-category unit classification: (1) Coordinate-goal mission squads (`AdvanceToLocationGoal`, regardless of player aggro), (2) Player-homing mission squads (`DEFEAT_INVADING_FORCES`, `ELIMINATE_HOSTILES` hunt squads, or units aggroed to a player within `10s`, evaluated regardless of transient LOS drops), and (3) Ambient/Roamer squads (`AttackRoamerManager`, `HQSquadPatrolManager`, ambient Scouts/patrols, stationary garrisons) strictly excluded. Evaluates chest/eye `ClipContext.Block.COLLIDER` blockage, exact `createPath(pos, 0)` physical reachability, and radial closing progress (`< 0.5m` closed, without skipping sideways wall-sliding); after `3s` (`4s` when `<= 2` eligible) allocates/spawns `1` modified `PillagerCannoneerEntity` (`wallBreaker = true`, standby when idle, zero player targeting, counts toward mission kills). Fires a `2x` TNT (`8.0F`) destructive `CannonBombEntity` (sparing `>= 1200` resistance, `CLAIM_CORE`, `COMMAND_TERMINAL`, `SalvageMachineryBlock`, and active objective blocks) after posting a `14m` `BlastZone` so nearby Pillagers evacuate at priority `0`.
* **War Commitment & Quick Nearby Respawn (`QuickRespawnManager`):** Attacks, Field Battles, and defenses cannot be cancelled once launched (`CancelAttackPayload`); assault timeout hardens the defender (`+10R / +10S`), while defense abandonment (exhausting the 20s timer) permanently surrenders that subregion to the attacker. Non-hardcore faction participants who die within a mission's `3x3` subregion range unlock a `DeathScreen` button (`Quick Nearby Respawn` / `Yakında Yeniden Doğ`) spawning them at the safe dry-land spot furthest from enemy-owned, lost, or active-mission borders inside a random friendly subregion in that `3x3` range.

### 7.4. Player Territory Defense Missions (Zero-Structure Invariant)
* **Zero Structure Generation:** Defense missions never generate or paste structures into player territory; defenders fight using existing terrain and player builds.
* **Roamer & Patrol Suppression:** While any defense mission is active in a region, `AttackRoamerManager` pauses new Attack Roamer squad spawns in that region (without despawning already-active roamers) and `SubregionPatrolManager` skips ambient patrol spawns in active defense subregions.
* **Border Vectors & Co-Fallback Suite (50/50):** Resistance-scaled Pillager squads (`EnemyEncounterSpawner.spawnDefenseMissionSquad`, scaled by max attacking source resistance from `siege.sources()`, fallback `35.0F`) spawn on subregion cardinal edges facing external `SourcePos` borders or orthogonally adjacent lost enemy subregions (`ResolveWaveSpawnDirection` / `resolveBorderSpawnAnchor`).
  - `DEFEAT_INVADING_FORCES`: Hard biome-scaled kill quota (`TerrainSpawnDoctrine`: base `50`, `60` Arid/Plains, `40` rugged/dense), uncapped border-spawned reinforcement squads (`20s` cadence / `5s` refill when `<= 2` active), 20-tick max player-homing `AdvanceToLocationGoal` target updates, pre-existing roamer kills inside the subregion credited, and dynamic `3×` expected squad size overrun cap (`10s` continuous timeout triggers `failMission`), shown on the secondary HUD bar.
  - `HOLD_THE_CHOKEPOINT` ("Hold the Ground"): Defend an `18m` center perimeter with `100%` **Defense Integrity** (`-0.5%/s` per wave enemy inside `18m` capped at `-5%/s`; `+0.5%/s` passive recovery when `0` wave enemies inside and a player is within `24m`; no per-kill heal) across `5` resistance-scaled border waves with `15s` grace periods displayed in the Mission HUD secondary bar (no alert spam).
* Planned Unified Regional Zombie Defense (whole-region horde siege) is specified in Section 10.

---

## 8. Encountered & Fixed Pitfalls (Bug-Fix History)

Historical ledger of critical bugs fixed in development (all entries preserved to prevent regressions).

1. **Alliance Recursion & Event Loops:**
   - *Problem:* Calling `Entity.isAlliedTo` inside `AlliedFactionHelper` caused infinite recursion; calling `mob.setTarget(null)` inside `LivingChangeTargetEvent` caused recursive event dispatch.
   - *Rule:* Evaluate teams, tags, `squadId`, and faction IDs directly in `AlliedFactionHelper`. Inside target listeners, use `event.setNewAboutToBeSetTarget(null)` and `event.setCanceled(true)`.
2. **Noise Router Lag During Worldgen Queries:**
   - *Problem:* Calling `getBaseHeight` or 3D density routers on unloaded chunks inside macro map/region loops froze the server for 2–3s.
   - *Rule:* Macro queries (`generateRawRegionState`, cluster search, map rendering) use $O(1)$ quart `getNoiseBiome` lookups only; `getBaseHeight` is restricted to 9-point physical base anchor evaluation (`calculateStrength == true`).
3. **Objective Mob Distance Despawning:**
   - *Problem:* Generic $> 64$-block culling discarded objective mobs (Commanders, convoy wagons, mortar guards) when players kited.
   - *Rule:* Tag mission-critical mobs with `preventActiveDespawn = true` and `setPersistenceRequired()`, and discard tracked entities in `onCleanup` on sortie end.
4. **GeckoLib Animation vs. Programmatic Bone Overrides:**
   - *Problem:* Hardcoding bone positions in renderers (e.g., Mortar barrel `setPosZ(0.0F)`) overwrote keyframe animations; inverted Y angles flipped Ammo Racks backwards.
   - *Rule:* Let GeckoLib keyframes own bone positions; restrict renderer overrides to dynamic aim pitch/yaw, following standard rotations (`WEST = 90.0F`, `EAST = 270.0F`).
5. **Duplicate Structure Stacking on Terminal Confirm:**
   - *Problem:* Confirming extra subregions mid-campaign re-instantiated mission progress, resetting `temporaryStructuresBuilt` and stacking duplicate buildings.
   - *Rule:* Skip existing missions (`if (existing != null) continue;`) and guard builders with `if (progress.temporaryStructuresBuilt()) return;`.
6. **Warrior Shield AI Freeze:**
   - *Problem:* Raising the tower shield blocked melee attack goals, leaving warriors standing motionless beside players.
   - *Rule:* Keep active melee attacks (`performShieldAttack`) inside `WarriorShieldDefenseGoal` while the shield is raised.
7. **Runaway Speeds from Sprint Stacking:**
   - *Problem:* Combining `setSprinting(true)` (+30%) with elevated base speed and goal modifiers pushed warriors to 16 blocks/s.
   - *Rule:* Keep base `MOVEMENT_SPEED` calibrated (`0.20D–0.22D`) and gate `setSprinting(true)` to explicit tactical states (Commander pursuit, Marksman closing, Rapidbow retreat).
8. **Elevated Marksman AI Flag Contention:**
   - *Problem:* Holding `Flag.MOVE` and `Flag.LOOK` in elevated patrol/post goals blocked lower-priority attack goals.
   - *Rule:* Release `MOVE`/`LOOK` flags when a valid target is in vertical range, and suppress ground-closing paths for elevated garrison marksmen.
9. **Synchronous Disk Reads in Hot Tick Paths:**
   - *Problem:* Calling `Files.readAllLines` inside `RegionData.get` (called every tick by `AIAttackManager.onServerTick`) blocked the server thread 20+ times/sec.
   - *Rule:* Keep `RegionData.get` an $O(1)$ in-memory `SavedData` lookup, write logs via async append-only I/O (`WarfrontWorldLogger`), and throttle tick-driven siege checks.
10. **Redundant Spatial Scans in AI Expansion:**
    - *Problem:* Scanning $31 \times 31$ grids per cluster and calling `getRegionsOwnedBy(HUMANITY)` inside inner loops caused $O(N \times M)$ churn per AI tick.
    - *Rule:* Precompute Humanity regions and player positions once per cycle, scan only perimeter regions, and cache faction frontlines across clusters in the same tick.
11. **Biped Bone Hierarchy & Combat Decoupling:**
    - *Problem:* Vanilla's flat root hierarchy (head/arms as siblings to body) detached torso leans and swings from arms and head.
    - *Rule:* Parent `head`, `right_arm`, and `left_arm` under `body`; keep `right_leg` and `left_leg` at root so movement and upper-body combat stay decoupled.
12. **Melee Dogpiling (Anti-Lynching):**
    - *Problem:* Uncapped melee pathfinding let unlimited mobs dogpile one player simultaneously.
    - *Rule:* Cap active melee attackers per player to 2 shared slots (`MeleeEngagementManager`); excess mobs hold at 5–6m (warriors shielding), defend personal space, and refill openings with Elite priority.
13. **Marksman Retreat-Aiming Desync:**
    - *Problem:* Walking backward turned marksmen away from the player, firing bolts out of their backs.
    - *Rule:* Stop retreat movement and lock body yaw to target during `STATE_AIMING` and `STATE_SHOOTING`; retreat only during `STATE_RELOADING` or idle.
14. **Combo Extension vs. Hitbox Arcs:**
    - *Problem:* Requiring frontal look angle to continue a combo aborted chains on Hit 1 whenever the player strafed.
    - *Rule:* Chain combos by proximity ($\le 3.5\text{m}$) while checking frontal arcs only on damage contact ticks so timing/positioning dodges work.
15. **Idle Goal Contention in Tick-Driven Combat AI:**
    - *Problem:* Unconditioned `RandomStrollGoal` / `RandomLookAroundGoal` fired mid-combat, turning duelists away from targets.
    - *Rule:* Gate idle goals on `!mob.isAggressive() && mob.getTarget() == null` and explicitly sync `yBodyRot`, `yHeadRot`, and `setYRot` toward the target during combat ticks.
16. **Structure Generation in Player Territory:**
    - *Problem:* Spawning mission props inside defended player subregions destroyed player builds.
    - *Rule:* Enforce Zero Structure Generation on defense missions; rely on existing terrain, player defenses, and abstract integrity tracking.
17. **Archaic `attack_value` Duplicate State:**
    - *Problem:* Legacy integer `attack_value` drifted out of sync with siege source vectors and encirclement flags.
    - *Rule:* Compute defense duration and domino thresholds directly from active `sources` and `encircled`; do not re-introduce scalar attack power fields.
18. **Multi-Controller Stances & Cross-Fade Euler Spin:**
    - *Problem:* Splitting combat stances/attacks across separate GeckoLib controllers snapped bones to bind pose between clips; non-zero cross-fade between matched combo keyframes caused 360° arm spins.
    - *Rule:* Keep upper-body combat in one controller, yield base movement (`PlayState.STOP`) during committed attacks, and use `transitionLength(0)` between matched combo steps.
19. **GeckoLib Action Controller Stagnation & Goal Tick Ordering:**
    - *Problem:* Returning `PlayState.CONTINUE` while idle left non-looping action controllers stuck so identical actions would not replay; entity timers decrementing 1 tick ahead of goals cleared state before goal completion ran.
    - *Rule:* Call `controller.forceAnimationReset()` on action transitions, return `PlayState.STOP` when idle, and give entity action timers a tick buffer so AI goals finish cleanly.
20. **Descending Height Cascades & Demolition Craters:**
    - *Problem:* Reverting foundations to `AIR` dug craters that anchored retries deeper each time; client bitwise-OR caching failed to clear lost mission buttons.
    - *Rule:* Keep structures/anchors on subregion loss and repair/regarrison on retry. On final demolition, backfill subsurface foundations flush with solid ground (`GRASS_BLOCK`/`DIRT`/`STONE`). Sync active siege masks authoritatively from server snapshots.
21. **Premature Base Demolition, Floor Omission & Patrol Air Teleport Loops:**
    - *Problem:* Filtering demolition at $Y \ge \text{anchor}.getY()$ skipped the $Y - 1$ template floor; marksmen teleport-looped over destroyed platforms; outpost demolition ran before chests were looted while decorative barrels blocked decay.
    - *Rule:* Demolish down through $Y - 1$ and foundation columns, backfilling flush to `GRASS_BLOCK`/`DIRT`/`STONE`. Abort height-leashed patrols when floor support disappears. Disperse defenders on conquest, gate demolition on prize chests/machinery via `PendingSalvageManager`, and ignore decorative barrels.
22. **Volumetric Air Snapshots & Phantom Air Demolition:**
    - *Problem:* Recording full 3D volumes stored thousands of sky `AIR` blocks; `ActiveDemolitionTask` played POOF particles/audio for minutes on empty air.
    - *Rule:* Snapshot pre-existing blocks only when `!existing.isAir()` and assign `AIR` revert targets only to placed solid blocks (`!state.isAir()`). Skip identical block states and emit effects only when `!current.isAir() && targetState.isAir()`.
23. **Base Subregion Salt Rerolling, Axis Hash Collapse & Base Overlap:** *(Historical note: HQ water downgrade wording later superseded by Strict Tier Preservation -> `BASE_TIER_0`.)*
    - *Problem:* Reinforcement salt rerolled base wing missions on partial timeout; multiplicative hashes collapsed to zero on axes; mountain terrain clipped HQ interiors; temp missions overlapped bases.
    - *Rule:* Assign base wings with an additive SplitMix64 mixer and 2-wing contract (`Integer.bitCount == 2`) insulated from reinforcement salt. Excavate HQ columns to open sky with stepped foundations, and reject temp mission anchors overlapping base footprints.
24. **Cross-Dimension Cache Poisoning & Region Data Leakage:**
    - *Problem:* Visiting Nether/End polluted Overworld biome/generator caches, bound `RegionData` to non-Overworld levels, and unlocked Overworld Fog of War.
    - *Rule:* Bind `RegionData` and territory writes strictly to `level.getServer().overworld()`. Non-Overworld map opens bypass biome sampling and show `"Cannot Get Intel"`.
25. **Goal Selector 10 TPS Throttling on Combat Timers:**
    - *Problem:* `Mob.serverAiStep()` skips odd ticks unless `requiresUpdateEveryTick()` returns `true`, running internal tick counters at 10 TPS (2× slower than GeckoLib animations).
    - *Rule:* Any goal driving multi-tick combat timing or animation sync must override `requiresUpdateEveryTick() { return true; }`.
26. **Goal Interruption on Target Death Skipping Cleanup:**
    - *Problem:* Default `canContinueToUse()` delegates to `canUse()`, killing the Rapidbow goal mid-tick on target death and snapping away the tripod without `STATE_UNDEPLOYING`.
    - *Rule:* Goals with transitional exit states must return `true` from `canContinueToUse()` while deployed/transitioning (`mob.isDeployed()`) until cleanup completes.
27. **Custom `MoveControl` Jump Omission & Step Height Parity:**
    - *Problem:* Custom `MoveControl` bypassed vanilla jump triggers (`dy > maxUpStep() || horizontalCollision`), trapping Ironclads on 1-block ledges; 2D waypoints put slope targets underground.
    - *Rule:* Replicate vanilla jump triggers and `Operation.JUMPING` momentum in custom `MoveControl`, give large mobs (`>1m` wide, $\ge 2.5\text{m}$ tall) `Attributes.STEP_HEIGHT = 1.0625D`, and sample true surface $Y$ (`findGroundSurfaceY`) for waypoints.
28. **Wilderness Incursion Ownership & Client Optimistic Drift:**
    - *Problem:* Client treated AI attacks on `UNCLAIMED` land as generic player defenses without reachability checks, triggering server PvP lock rejections while leaving stale staged overlays.
    - *Rule:* Allow bordering player factions to commit (`defenderPlayerFactionId`) to defend wilderness (victory claims at `20/20` `BASE_TIER_0`; loss cedes to AI). Validate reachability client-side and render only server-authoritative siege state.
29. **Premature Base Repair Hijack:**
    - *Problem:* Running self-repair on unplaced bases treated raw terrain as missing blueprint blocks, marking bases placed and blocking atomic NBT generation.
    - *Rule:* Gate base repair and garrisons strictly on `basePlaced == true`; place templates atomically via `BasePlacementManager` when footprint chunks load.
30. **Biome Keyword Precedence & Non-Blocking Map Elevation:**
    - *Problem:* Generic keywords (`grove`) matched compound names (`cherry_grove`), misclassifying hills as alpine mountains; calling `getBaseHeight` during map sync froze the server.
    - *Rule:* Match specific compound biome names (`cherry_grove`, `savanna_plateau`, `windswept_*`) before generic roots. Compute map elevation in $O(1)$ from biome/climate parameters.
31. **Chunk-Boundary Elevation Cliffs & Cave Biome Surface Leaks:**
    - *Problem:* Mixing loaded `WORLD_SURFACE` heights with unloaded climate approximations painted a 30–40 block cliff ring around the player; low default sampling (`Y=68`) hit `dripstone_caves` under mountains.
    - *Rule:* Use one continuous climate elevation model uniformly across loaded and unloaded chunks, and advance biome sampling upward whenever subterranean cave biomes are detected.
32. **Entity `tickCount` vs. World `gameTime` Mismatch & Crosshair Aim Raycast:**
    - *Problem:* Subtracting entity-scoped `getLastHurtByMobTimestamp()` (`tickCount`) from `level.getGameTime()` yielded huge numbers and disabled Tier-1 emergency bodyguarding; pure dot-product aim checks locked onto allies behind the bodyguard.
    - *Rule:* Compare hurt timestamps against `entity.tickCount`. Evaluate aim interception with orthogonal ray distance ($d_\perp \le 1.8\text{m}$, $d_\parallel > 0.5\text{m}$) plus sticky hysteresis, whitelisting all ranged/officer Pillagers.
33. **Chambered Ammo Duplication & NeoForge Fuel Burn API:**
    - *Problem:* Protected vanilla furnace helpers failed to compile in NeoForge 1.21.1; dropping chambered shells on block break risked duplication.
    - *Rule:* Query fuel burn via `ItemStack.getBurnTime(RecipeType.SMELTING)`. Consume chambered ammo immediately on load (`currentLoadedShell`) and drop only remaining inventory slots on break.
34. **Oversized `VoxelShape` Interaction Packet Drops:**
    - *Problem:* A $3 \times 3$ `VoxelShape` on a 1-block container exceeded vanilla's 1.0-block interaction limit in `ServerGamePacketListenerImpl.handleUseItemOn`, silently dropping right-clicks; missing `useItemOn` broke clicks while holding items.
    - *Rule:* Keep single-block interactables within `Shapes.block()` ($1 \times 1$) and implement both `useItemOn` (checking `!player.isSecondaryUseActive()`) and `useWithoutItem`.
35. **`GeoEntityRenderer` 180° Flip & Duplicate Screen Dimming:**
    - *Problem:* Default `GeoEntityRenderer.applyRotations` added a 180° Y flip that pointed bone-aimed projectiles backwards; calling `renderBackground` before `super.render()` doubled GUI dimming.
    - *Rule:* Suppress default `applyRotations` when projectile bones handle yaw/pitch; never duplicate `renderBackground` calls in container screens (use vanilla `#8B8B8B` slot fills).
36. **Player Fortification Placement Gating & Capture Lifecycle:**
    - *Problem:* Uncapped mortar/ballista placement in foreign/wilderness land bypassed progression; leaving active turrets or lootable ammo on AI capture enabled exploits.
    - *Rule:* Require Overworld + faction ownership with hard caps (3 per type/region, 2 combined/subregion). AI capture destroys structures and voids inventories; rival player capture or wilderness vacating deactivates turrets while preserving loot; active sieges keep them running.
37. **Foliage Projectile Hits & Cluster Invulnerability Clipping:**
    - *Problem:* Unfiltered `ProjectileUtil.getHitResultOnMoveVector` detonated shells on grass/flowers/vines; vanilla 10-tick `invulnerableTime` ate simultaneous cluster bomblet hits.
    - *Rule:* Bypass block hits where `getCollisionShape().isEmpty()`, `!blocksMotion()`, or `canBeReplaced()`. Reset `target.invulnerableTime = 0` before applying cluster bomblet blast damage.
38. **GeckoLib `hold_on_last_frame` Controller Freeze:**
    - *Problem:* `hold_on_last_frame` in chained actions left controllers in `State.PAUSED`, blocking future `tryTriggerAnimation` calls.
    - *Rule:* Use `PLAY_ONCE` in Blockbench JSON and Java `RawAnimation` chains, and call `state.getController().stop()` when action timers end.
39. **Supersonic Projectile 1D Ray Misses & Unreachable Pitch Lock:**
    - *Problem:* 1D `targetBox.clip` missed targets at $7.0\text{ blocks/tick}$; $0.65\times$ under-lead trailed targets; clamping turret pitch without disqualifying targets fired dummy shots into terrain.
    - *Rule:* Use 3D cylindrical segment sweeps (`closestPointOnSegment`) against inflated hitboxes. Aim at 70% height with full velocity lead, require slew alignment before firing, and reject targets outside mechanical pitch bounds (`[-25°, +35°]`).
40. **Melee Slot Demotion & Commander Combat Lock:**
    - *Problem:* Expanding melee slots from 2 to 4 caused lingering dogpiles on buff expiry; kited commanders stayed stuck with drawn sabers.
    - *Rule:* Demote excess slots on expiry in `MeleeEngagementManager` (Warriors before Elites, farthest first) back to 5–6m reserve; give commanders a 12s melee hit-timeout to sheathe and resume orders while keeping aggro.
41. **Uppercase Asset Paths & Modpack Reload Crashes:**
    - *Problem:* Uppercase letters in resource paths (e.g. `HE_shell.geo.json`) failed `ResourceLocation` checks in 1.21.1 / ModernFix, causing recovery reloads that crashed non-idempotent mods (e.g. TACZ) into a black screen.
    - *Rule:* Keep all asset file names, directories, and model paths strictly lowercase `[a-z0-9_.-]`.
42. **Wagon Clearance in Infantry Patrols & Fast-Flight Despawn:**
    - *Problem:* Checking infantry patrols with open-sky wagon rules (`canSeeSky`, 3-block headroom, slope $\le 2$) aborted valid forest/hill spawns; vanilla 128m despawn culled patrols during fast flight.
    - *Rule:* Use infantry surface checks (allowing canopies and 3-block stepping) and protect active patrols/scouts/roamers within 160m horizontal via `MobDespawnEvent` (not `setPersistenceRequired()`).
43. **Single-Point Cell Centers & Slope-Blind Base Placement:**
    - *Problem:* Testing one cell center failed Mega Bases near water; picking the first dry subregion carved 20-block cliff pillars for Outposts/HQs.
    - *Rule:* Search a $3 \times 3$ interior cell candidate grid for Mega Bases and score Outpost/HQ anchors across subregions with continuous water/nonlinear-slope/terrain fitness (`8*dY + 4*(dY-5)^2` for $\Delta Y > 5$).
44. **Biome-Name Elevation Fallback & Same-Faction Cluster Runs:**
    - *Problem:* Falling back to `BiomeElevation` name lookups returned $\Delta Y = 0$ on snowy cliffs; independent per-cell coin flips produced 6+ same-faction clusters in a row.
    - *Rule:* Sample true 3D surface height (`getSurfaceHeightAt`) on the 9 footprint points for candidate scoring, and assign cluster factions by bipartite checkerboard parity (`((cellX + cellZ) % 2) ^ worldToggle`).
45. **`setNoAi(true)` Physics Breakage & Cluster Patrol Flooding:**
    - *Problem:* `setNoAi(true)` disabled pushing/knockback and permanently froze unloaded mobs; 128m patrol scans across clusters spawned 150–250+ GeckoLib mobs and tanked FPS to 30.
    - *Rule:* Never call `setNoAi(true)` on combat mobs; use 2D horizontal distance ($dx^2 + dz^2$), cap patrol scan radius to 64 blocks (1–4 subregions), and refund cooldowns when squads distance-despawn without entering combat.
46. **Biome-Only Water Checks, Map Router Freezes & Rival Cluster Cannibalism:** *(Historical note: 1-region DMZ later widened in #48 to $\ge 2$-region Chebyshev DMZ.)*
    - *Problem:* Checking only biome tags rated unloaded plains ponds ($\Delta Y = 0$) as prime flat ground; running 3D routers during `generateRawRegionState` caused 150,000+ calls on map open; center-based rival clearance shrank neighbor clusters to 2–3 regions.
    - *Rule:* Keep `generateRawRegionState` pure $O(1)$ without physical anchor resolution. During physical placement (`calculateStrength == true`), check `WORLD_SURFACE_WG > OCEAN_FLOOR_WG` at center + 4 corners (abort if center or $\ge 2$ corners submerged). Measure rival clearance from rival outer radius (`dist - R_rival`) and center Size 1 clusters on `BASE_TIER_1` Outposts ($MD \le 2$).
47. **Shoreline Cluster Centers, Phantom Mega Bases & Watchdog Timeouts:**
    - *Problem:* Generic domain land counts ($\ge 10/25$) anchored Mega Bases on shorelines where physical placement later reverted to `BASE_TIER_0`, leaving phantom map icons; calling `findPhysicalBaseAnchor` inside candidate loops caused 40s server watchdog crashes.
    - *Rule:* Keep `getOptimalCellCluster` pure $O(1)$ multi-noise (never call `getBaseHeight`). Require `isStrictlyValidMegaBaseFootprint` plus all 4 cardinal $MD = 1$ neighbors dry land; anchor Mega Bases at fixed center `(startX + 64, startZ + 64)` with no force-placement fallbacks.
48. **Candidate Margin Shrinkage, DMZ Subtraction & Diagonal Touching:** *(Historical note: `separation = 16` example later reverted in #56 to canonical `SEPARATION = 10, BUFFER_DISTANCE = 3`.)*
    - *Problem:* Shrinking candidate margins and subtracting 2 from `bufferDistance` with Manhattan checks allowed rival clusters to collide corner-to-corner.
    - *Rule:* Keep `margin = Math.max(4, separation / 4)`, reject candidates with Chebyshev distance $< 8$ to rival cell centers, and enforce Chebyshev DMZ ($\max(|dx|, |dz|) \le R_{\text{rival}} + \max(2, \text{bufferDistance})$) for $\ge 2$ neutral regions with zero edge/corner contact.
49. **Mission Candidate Pool Starvation:**
    - *Problem:* Terrain filtering plus a 2-per-region duplicate cap exhausted sparse biome rosters and caused fallback failures.
    - *Rule:* Supply $\ge 2$ Easy and $\ge 2$ Hard missions per tactical biome alongside universal missions, exclude River/Ocean from hostile generation, and keep unthrottled fallbacks.
50. **River-Marching Squad Stagnation & Water Wade Calibration:**
    - *Problem:* Straight 20-block waypoints aimed squads into riverbeds instead of bridges; vanilla water drag (`0.80`) and malus (`8.0F`) stalled wading mobs against currents.
    - *Rule:* Route squads through river bridge entry/crown/exit waypoints when crossing rivers; when forced to wade, set `PathType.WATER = 0.0F`, `WATER_SPEED = 1.15D` ($\approx 0.5\text{ blocks/s}$), and run a `MoveControl` anti-stall fallback.
51. **Bridge Floating Islands, Diagonal Shorelines & Curved Moats:**
    - *Problem:* Uncapped surface scans anchored bridges to floating islands ($Y=140+$); single-point bank checks hung 5-block widths over water; straight border checks rejected curved fortress moats.
    - *Rule:* Require $Y_{\text{bank}} \le Y_{\text{water}} + 12$, $|Y_A - Y_B| \le 6$, solid ground pillars to water level, all 5 lateral blocks dry with slope $\le 2$, fluid-abort on abutments, and multi-transect curved/moat scoring insulating base footprints.
52. **Bridge Puddles, Hillside Dead-Ends & Blocked Entrances:**
    - *Problem:* Testing water without flow continuity bridged 5-block puddles; arbitrary inland offsets buried ends in vertical hills; an index bug placed abutment stone across entrances.
    - *Rule:* Require center depth $\ge 2$ and $\ge 3/4$ orthogonal water samples at $\pm 6, \pm 10$. Profile inland slope ($d \in [1..4]$) to stop on flat aprons or match hillside height, carve $3 \times 3 \times 2$ exit corridors, and keep parapet posts on interior spans.
53. **Peaceful Mode Despawn & Cooldown Refund Loop:** *(Historical note: `ExplorationSpawnManager` was deleted in `v0.2.0` cleanup.)*
    - *Problem:* Vanilla discards hostiles on tick 1 in Peaceful, triggering non-combat cooldown refunds (`LAST_SPAWN_TIME.remove`) and creating an infinite 1-second spawn/despawn loop.
    - *Rule:* Short-circuit all hostile spawn managers (`SubregionPatrolManager`, `AttackRoamerManager`, etc.) when `level.getDifficulty() == Difficulty.PEACEFUL`, clearing active state and skipping cooldown refunds.
54. **`StairBlock.FACING` Direction Invariant:**
    - *Problem:* Setting `StairBlock.FACING = descentDirection` built stairs facing backwards into walls because bottom-half `FACING` points toward the high back (ascending) side.
    - *Rule:* For stairs descending in direction $D$, set `FACING = D.getOpposite()`.
55. **Map Cache Eviction, 8-Corner Voronoi & Recursive Strength Cascades:** *(Historical note: chunk-level color caches upgraded to unified $4 \times 4$ quart cache in #65.)*
    - *Problem:* Clearing biome caches on map open recomputed up to 442,368 3D Voronoi `getBiome` lookups; calling `regionAt` inside neighbor/protection loops triggered recursive strength cascades.
    - *Rule:* Keep static world-seed caches resident for the server session (`ServerStartedEvent`/`ServerStoppingEvent`) with $3 \times 3$ mutation invalidation, bypass Voronoi with `getNoiseBiome`, inspect neighbors via `getRawOrSavedRegionState`, and pre-bake the $24 \times 24$ region theatre on startup.
56. **Procedural Grid Separation Drift on Config Purge:**
    - *Problem:* Hardcoding `separation = 16` after removing `WarfrontConfig` dilated cell area $2.56\times$ and shifted clusters from existing `separation = 10` seeds.
    - *Rule:* Keep canonical `SEPARATION = 10` and `BUFFER_DISTANCE = 3` for cross-version seed reproducibility.
57. **Uncapped Rifleman Stacking in Open Biomes:**
    - *Problem:* At $R \ge 85$ in deserts, $1.4\times$ ranged weight + quadratic $P(R) = (R/100)^2$ spawned 12 Riflemen in one squad, deleting Full Prot IV Netherite players in <3s.
    - *Rule:* Enforce independent per-role upgrade caps (`SquadUpgradeTracker`: max 2 for squads $\le 10$, max 3 for $> 10$), cap ranged at $\le 55\%$ and Elites at $\le 2$, and keep Desert weights balanced (`FIGHTER = 1.0`, `RANGED = 1.15`).
58. **GeckoLib Shared Model Pose Coupling & Shadow Field Mutation:**
    - *Problem:* Shared singleton renderers/baked `GeoModel` bones bled mutated `shadowRadius` and skipped-animation poses across entities; `0.0001f` motion threshold caused walk jitter; instant occlusion flickered on ridges.
    - *Rule:* Extend `WarfrontGeoEntityRenderer<T>`, override `getShadowRadius(T)` (>24m shadow cutoff), use `0.015f` motion threshold, cap render at 96m (Spyglass/Rangefinder bypass), throttle animation LOD via per-entity pose buffers, and use 5-tick staggered outer-AABB occlusion with 6m bypass and 20-tick grace.
59. **`PersistenceRequired` Orphan Leaks & Post-Unload Patrol Freezes:**
    - *Problem:* Writing `PersistenceRequired = 1b` created despawn-immune orphans across expiry/restarts; missing goal reconstruction froze reloaded patrols; expiring squads when players stood in home chunks dropped cross-border squads.
    - *Rule:* Never set `setPersistenceRequired()` on ambient patrols/scouts/roamers/HQ patrols. Gate despawn at 160m horizontal via `MobDespawnEvent`, persist session tokens/offsets before insertion, expire only after 600 ticks continuously unloaded (with idempotent non-combat refunds), rehydrate brief same-session unloads, and discard stale orphans on join.
60. **Bridge Deck 2D Height Blindness & Under-Bridge Traps:**
    - *Problem:* 2D bridge deck checks treated swimmers under an arch ($Y=62$) as standing on deck ($Y=68$), wedging mobs against stone piers; waypoints on bridge edges sent angled squads into fences and water.
    - *Rule:* Check 3D height in `isOnBridgeDeck` ($|y - \text{deckY}| \le 1.75$), detect arch-trapped swimmers with `isUnderBridge` and route out via `getChannelEscapePos`, funnel entries with 2-block level inland aprons, and use staggered column pacing.
61. **Bridge Floating Landings, Canopy Occlusion & Deathtrap Stalls:**
    - *Problem:* Clamping landings to `waterY + 2` floated abutments; `groundY < waterY + 1` and leaf-occluded `WORLD_SURFACE` water checks rejected valid forest banks; floor-only `isIntact` checks stalled squads on player barricades/trenches.
    - *Rule:* Anchor bridge ends flush to natural solid ground, keep bank parity at `groundY >= waterY` (inland fallback $d \in [1, 4]$), detect water via `MOTION_BLOCKING_NO_LEAVES`, replace `isIntact` with 3D BFS `isPathfindable`, and blacklist unreachable/3s-stalled bridges for 45s to wade at `0.5 blocks/s`.
62. **Powder Snow Zero-Cost Pathing & Freeze Wipes:**
    - *Problem:* Vanilla `WalkNodeEvaluator` assigns `PathType.DANGER_POWDER_SNOW` a `0.0F` malus (common in `grove`/`snowy_slopes` mountain terrain), walking unbooted squads into powder snow pits to freeze.
    - *Rule:* Reject `Blocks.POWDER_SNOW` in `isValidDryLandSpawn`, equip non-dropping `Items.LEATHER_BOOTS` on upgraded/elite Pillagers in snowy/arctic biomes, enforce `PathType.DANGER_POWDER_SNOW = 40.0F` on unbooted mobs (reapplied on join), and trigger clamber lunges when `mob.isInPowderSnow`.
63. **Stale Client `activatedRegions` & Asymmetric War Resolution:**
    - *Problem:* Persistent local `activatedRegions` left ghost red borders, icons, and confirm buttons after war end or region switches; timeout victories skipped garrison cleanup while incomplete sites lingered as salvage.
    - *Rule:* Use a single `stagedRegionKey` for unconfirmed clicks, draw map borders/icons strictly from server `activeWars`/`underSiege`, purge `confirmedMissionsMap` when `!underSiege`, and route manual collapse and timeout victory through one server path (`RegionData.collapseRegionForHumanity`).
64. **Partial Demolition Tracking, Stalled Salvage & Parapet LOS Clipping:**
    - *Problem:* Tracking only objective blocks dropped lower scaffolding/foundations on cleanup; gating salvage polling on active campaigns stalled post-war decay; emptying chests without breaking them never decayed sites; balcony eye-level raycasts clipped waist-high fences.
    - *Rule:* Track full structure/foundation footprints separately from objective counters, tick post-war salvage monitors unconditionally, treat emptied chests like mined chests (re-checking on container close), and test elevated sentry LOS from clear parapet vantage offsets.
65. **Chunk-Center Biome Aliasing & Sea-Level Cave Sampling:**
    - *Problem:* Sampling 1 point per chunk (`(8, 8)`) dropped 15/16 quart cells, fracturing rivers and skewing terrain voting; sampling at fixed `Y=63/64` hit underground caves beneath mountains and defaulted to `PLAINS`.
    - *Rule:* Unify map, terrain classifier, and worldgen onto one lock-free $4 \times 4$ quart session cache using climate-estimated surface heights + upward cave bypass, with feature-aware river thresholds (8% region / 12% subregion) and $\ge 40\%$ primary land lock.
66. **Non-Zero Mission Weight Clamps & Elevation Weight Coupling:**
    - *Problem:* Clamping `0.0` biome multipliers to `0.001` leaked incompatible biome missions (e.g. Desert missions in Forests); elevation weight modifiers distorted biome mission identity.
    - *Rule:* Enforce exact `0.0` exclusion for incompatible biomes, reserve elevation for `KILL_COUNT` quotas, squad doctrine, and Scout range/cooldown, and blend mixed-subregion ($\ge 20\%$ secondary) mission weights proportionally with soft biome site anchoring.
67. **Dedicated-Server S2C Payload Client Classloading (`v0.2.0`):**
    - *Problem:* Importing `net.minecraft.client.*` or `com.warfront.client.*` directly inside shared S2C payload classes crashed dedicated servers on classload.
    - *Rule:* Keep all S2C payload records free of client imports and delegate client handling through `WarfrontClientPayloadHandlers` via `WarfrontPayloads`.
68. **`(0, 0)` Cluster ID `0L` Sentinel Collision & Missing NBT Persistence (`v0.2.0`):**
    - *Problem:* `ChunkPos.asLong(0, 0)` evaluated to `0L`, colliding with the `0L` wildcard/unset sentinel, and omitted `cluster_id` NBT serialization broke province boundaries across save/reload.
    - *Rule:* Encode all cluster IDs via `RegionData.encodeClusterId(int x, int z)` (non-zero XOR hash mapping `0L -> 1L`) and persist `cluster_id` in both region and subregion NBT.
69. **RAM Snapshot Sub-Floor Backfill Override & Multi-Layer Foundation Cubes (`v0.2.7`):**
    - *Problem:* `MissionSiteSnapshotManager.restoreAndRemove` overrode RAM-cached `AIR` entries below `floorY` with a multi-layer `STONE -> DIRT -> GRASS_BLOCK` backfill cube (even for slope-hanging stepped foundations), while `MissionTemplatePlacer.placeRotatedTemplate` left post-placement `AIR` recording to callers (missing `PlainsScoutPaddock`, `AridExcavation` pit, and lower `ForestUndergroundBunker` blocks).
    - *Rule:* Treat structure and stepped foundation blocks uniformly via Priority-1 RAM `MissionSiteSnapshot` restoration without sub-floor synthetic overrides; record post-placement originally-air template blocks directly in `placeRotatedTemplate` via `putIfAbsent`; restrict `queueGradualDemolition` (and Outpost upgrade cleanup) strictly to a single biome-matched surface layer at `y == floorY - 1` when no RAM snapshot exists.
70. **Multi-Building Flat-Square Anchoring, Shared-Y Stilt/Burial & Reload Roof Resampling:**
    - *Problem:* Scoring a multi-building site as one flat bounding box, picking slots randomly, sharing one `groundY`, and forcing flat/pillared paths caused cliff overhangs, hillside burial, and terrain trenches; re-running terrain resolution on reload sampled placed building roofs.
    - *Rule:* Use `MissionSiteAnchorResolver.resolveCrossSitePlacement` to scan dry walkable hub centers, score each arm strictly over its own rotated footprint for independent elevations (`groundYA`, `groundYB`, `ΔY ≤ 4` preferred), paint paths strictly by replacing natural surface blocks at `findBareTerrainSurfaceY` (no stairs, pillars, or digging), and persist placement in `ActiveSubRegionProgress` (`site_layout_data`) for reload rehydration.
71. **Garrison Leash Priority Ties, Unstripped Raider Goals & Spherical Containment Leakage (`PLAINS_TRENCH_REDOUBT`):**
    - *Problem:* `BiomeMissionSiteHelper.stripWanderGoals` omitted `PatrollingMonster.LongDistancePatrolGoal`, `Raider.HoldGroundAttackGoal`, and raid movement goals; registering `MissionPostGuardGoal` at priority `1` tied with priority-`1` combat goals (blocking preemption while `PillagerEliteEntity.duelCombat` also moved in `aiStep()`); spherical leash radii let defenders kite up exit ramps or jump out pit embrasures.
    - *Rule:* Strip patroller/raider goals in `stripWanderGoals`; pair a zero-flag tick `NavFenceGoal` (aborting paths exiting allowed interior `BoundingBox`es) with a priority-`0` `TrenchGarrisonLeashGoal` scoped to role-specific interior boxes, and persist `trenchPostX/Y/Z`, `trenchLeashRadius`, and `trenchScope` in mob NBT for reload fidelity.
72. **Coarse `±1`/Cell Elevation Clamping on Sloped Modular Trenches (`PlainsTrenchRedoubtBuilder`):**
    - *Problem:* Single-point center sampling and `parent.groundY ± 1` clamping per `7×7` trench cell (`1:7` max grade) caused trenches on `2–4`-block-per-cell slopes to compound into exposed protruding walls or buried trenches.
    - *Rule:* Sample 5-point median bare terrain Y per room, pre-scan a read-only continuous spine heightfield (`computeContinuousSpineHeightMap`) pinned at rigid NBT rooms (keeping `2.6f` Pillager Elite doorway thresholds `<= bunkerGroundY` and `3×3` hubs flat) with 2-pass smoothing and 1-block Lipschitz relaxation (`|ΔH| ≤ 1` per tile), and emit unified 3-wide `COBBLESTONE_STAIRS` at every 1-block transition.
73. **NeoForge OBJ Model `"transform"` vs. `"root_transform"` Key:**
    - *Problem:* `ExtendedBlockModelDeserializer` reads `"transform"`, not `"root_transform"`; using `"root_transform"` was silently ignored, leaving Blockbench `[-0.5..+0.5]` OBJ exports unshifted at `(0, 0, 0)` so blockstate `y` rotations scattered around block corners (NW/NE shifts, side-by-side end pairs) and inventory icons rendered off-center.
    - *Rule:* Always specify `"transform": { "translation": [0.5, 0.0, 0.5] }` in `neoforge:obj` block model JSONs for Blockbench-centered OBJ exports.
74. **Sparse `5×5` Footprint Sampling & Over-Aggressive Center Bias (`MissionSiteAnchorResolver`):**
    - *Problem:* A `5×5` grid leaves `7–10`-block gaps on `29×29..37×40` sites where rivers and hills slip between samples, all-or-nothing rejection fell back to single-point river spirals, and a `distFromCenter * 12.0` weight overrode real flatness on large perimeter compounds (causing center hills to win over flatter offset pockets).
    - *Rule:* Compute water/hazards AND flatness metrics across the full 2-block cached `evaluateFootprintDense` grid (`roughness` normalized by sample count), scan interior candidates at `step = 2` (`step = 3` in `resolveMultipleDryLandAnchors`) with gentle `distFromCenter * 3.5` bias, and resolve via 3 tiers (fully dry $\rightarrow$ dry core / min outer wet $\rightarrow$ min core wet) before any single-point fallback.
75. **Single-Break Completion & Interior Wave Spawns (`WarhornTowerMissionHandler`):**
    - *Problem:* Breaking 1 of 4 summit blocks immediately cleared `fusePositions` and triggered Phase 2 inside `±8..±10` blocks right beneath the tower legs instead of marching from outside.
    - *Rule:* Remove only the broken `warfront:warhorn` coordinate per break/explosion, require all 4 destroyed (or 120s timer expiry) to start Phase 2, and spawn the entire 6-mob Phase 2 warband clustered (`±2` blocks) at a single dry outer muster point `18–27` blocks outside the tower perimeter.
76. **Inferring Defense Win from `!subRegion.underSiege()` (`RegionCaptureService`, `AIAttackManager`, `RegionTopologyService`):**
    - *Problem:* Permanently lost defense subregions flip to enemy ownership with `underSiege = false` so `SubregionPatrolManager` spawns ambient patrols inside them; any check counting `!underSiege()` treated lost quadrants as won/secured.
    - *Rule:* Track defense progress explicitly in `SiegeCampaign.defendedSubRegionsMask` and `lostSubRegionsMask` (never via `!underSiege()`), keep both mutually exclusive across NBT/vector refreshes, and bypass `areAllMandatoryBaseMissionsSecured` on defense sieges so lost base quadrants never softlock borderline-clearance wins.
77. **Unexclusive `EntityJoinLevelEvent` Manager Dispatch (`RegionTriggerEvents`, `SubregionPatrolManager`):**
    - *Problem:* Chaining `HQSquadPatrolManager.onManagedMobJoin || AttackRoamerManager.onManagedMobJoin || SubregionPatrolManager.onManagedMobJoin` caused `false` ("valid") from `AttackRoamerManager` to fall through to `SubregionPatrolManager`, which rejected Attack Roamers tagged `warfront_roaming = true` against its own distinct `SESSION_ID` and silently discarded every spawned marching squad.
    - *Rule:* Dispatch `onEntityJoin` exclusively by explicit owner tag/NBT (`isHQSquadMob` / `isAttackRoamer` / patrol), and exclude `isAttackRoamer` and `isHQSquadMob` in both `SubregionPatrolManager.onManagedMobJoin` and `onMobDespawn`.
78. **Wilderness Defense `playerInFactionRegion` & Whole-Region Border Checks (`MapActionPanelController`, `RegionTopologyService`):**
    - *Problem:* `MapActionPanelController.isDefense` gated uncommitted `UNCLAIMED` wilderness on `playerInFactionRegion()`, falling back into the `"Region in War"` blocker whenever the player stood outside allied land; attack reachability (`computeReachableMask`, `isRegionReachable`, `LaunchAttackPayload`, `reevaluateAllActiveSiegeVectors`) checked whole-region ownership instead of unlost bordering subregions.
    - *Rule:* Keep `isDefense` true for uncommitted reachable wilderness and gate `confirmCampaignButton` cleanly on `playerInFactionRegion()`, and evaluate all attack/gambit borders via `isFriendlyAttackBorderSub` / `hasFriendlyBorderEdge` excluding `lostSubRegionsMask` quadrants.
79. **Frozen Scout Look Angles, Moving Blindness & Random Waypoint Bouncing (`ScoutReconGoal`, `RegionScoutManager`):**
    - *Problem:* `ScoutReconGoal` locked `Goal.Flag.LOOK` without calling `LookControl.setLookAt` (freezing the head into walls/borders for the full 82-tick animation), stayed blind while moving, waited until tick 0 to blow the horn, and bounced randomly across empty subregions away from active players.
    - *Rule:* Run a `16m`/`120°` frontal check every 4 moving ticks that focuses `LOOKING` directly on glimpsed players; aim idle scans via 8-ray `ClipContext` openness + inward border/player bias and sweep `~140°` smoothly (`LivingEntity.getViewYRot` tracks `yHeadRot`); trigger the horn immediately at `12` exposure ticks; bias `70%` of patrol waypoints and scout border spawns toward open high-ground rings (`20–45m`) near active survival players.
80. **Global Siege Cap Coupling, Non-Exclusive Humanity Pool & Cap-Blocked Retaliation Decay (`AIAttackManager`, `PillagerAttackStrategy`, `RegionData`, `RegionCaptureService`):**
    - *Problem:* Counting `HUMANITY` campaigns inside the AI siege cap alongside reduced `2/3/4` caps and `20%/35%/50%` rolls starved AI counter-attacks; `PillagerAttackStrategy` mixed Humanity targets into 90° gap-filling (and lowered `humanityBonus` when `sectorDensity < 0.65`); retaliation tracked only `UNDEAD_HORDE` and decayed even when capped.
    - *Rule:* Count only active AI-initiated non-field-battle sieges against the restored `5/6/7` cap (`45%/60%/75%` expansion roll), enforce strict Tier 0 faction retaliation and exclusive Tier 1 `HUMANITY` priority in `PillagerAttackStrategy`, record unified AI retaliation + 5-min `post_capture_grace` on Humanity captures (`RegionCaptureService`), and decay retaliation only after grace expires on unblocked faction evaluation turns.
81. **Custom Sound Range vs. Client OpenAL Attenuation Cutoff (`WarfrontSounds`, `sounds.json`, `MortarTurnSoundInstance`):**
    - *Problem:* `SoundEvent.createFixedRangeEvent(id, range)` sets only the server packet broadcast radius while client `SoundEngine` defaults `"attenuation_distance"` to `16` blocks (at `volume = 1.0F`), silencing long-range mortar firing and turning sounds beyond `16m`; additionally, `AbstractTickableSoundInstance.canStartSilent()` defaults to `false`, dropping turning loops started out of range, and checking `!soundManager.isActive(...)` on tick 0 can skip `STARTING` during async Ogg buffer loading.
    - *Rule:* Set explicit `"attenuation_distance"` per sound in `assets/warfront/sounds.json` matching `WarfrontSounds` server ranges (`128` for `block.mortar.fire`, `48` for `block.mortar.turn_*`), return `true` from `MortarTurnSoundInstance.canStartSilent()`, and guard `isActive` handoff checks in `MortarTurnAudioManager` with `START_ACTIVE_GRACE_TICKS = 5`.
82. **Thin-Wall `createPath(..., 1)` Reachability, 3s Unseen Aggro Drop & Wall-Sliding (`WallBreakerDistressManager`, `AbstractWarfrontPillager`):**
    - *Problem:* Calling `createPath(player, 1)` allowed vanilla `PathFinder` to return `canReach() == true` across thin walls, vanilla `unseenMemoryTicks = 60` wiped `mob.getTarget()` at 3s behind cover before distress triggered, checking `movedSq < 1.2²` skipped mobs sliding sideways along walls, and skipping non-aggroed coordinate-march / player-homing squads prevented breaches into walled forts.
    - *Rule:* Partition units strictly into Coordinate-Goal mission squads, Player-Homing mission squads (with 10s `lastPlayerTarget` memory + `explicitTargetY` on `AdvanceToLocationGoal`), and excluded Ambient/Roamer squads; evaluate blockage against the destination whenever a breakable collider hit lies between unit and destination and either `!isPhysicallyReachable(accuracy = 0)` or radial closing distance stalls (`< 0.5m/s`).
83. **Wilderness Siege-Expiry `[Humanity]` Label & Unfiltered Global Intel Feed (`AIAttackManager`, `RegionCaptureService`, `RegionData`, `RequestRegionMapPayload`):**
    - *Problem:* Initializing `defenderComp` to `Faction.HUMANITY.displayName()` on AI siege expiration and defense collapse mislabeled uncommitted `UNCLAIMED` (Wilderness) and AI-owned targets as `[Humanity]`; meanwhile `warfrontLogs` stored a single global `List<Component>` backfilled from raw disk logs and sent identically to non-faction and Fog-of-War players.
    - *Rule:* Initialize `defenderComp` from `targetRegion.owner().displayName()` before `defPfId` override; remove raw `WarfrontWorldLogger` disk backfill; tag `IntelLogEntry` at write time with `PlayerFaction` IDs that have unlocked the event region(s) via `RegionVisibilityService.isRegionVisitedForFaction`, returning empty logs to unaffiliated players.
84. **Rifleman Patrol `FOLLOW_RANGE` Inheritance & Unchecked `attackRadius` (`PillagerRiflemanEntity`, `PatrolNavigationHelper`, `SubregionPatrolManager`):**
    - *Problem:* Patrol spawning raises `Attributes.FOLLOW_RANGE` to `64.0D` for A* terrain routing, and `DynamicRangeTargetGoal` read `FOLLOW_RANGE` without gating on `warfront_tower_sniper` / `warfront_stationary_sniper`; additionally, `RiflemanAttackGoal` stored `attackRadius` without checking distance in `STATE_IDLE_TO_AIM` / `STATE_AIMING`, allowing ordinary Riflemen to lock on and fire past `32` blocks (up to `64m`).
    - *Rule:* Cap `DynamicRangeTargetGoal.getFollowDistance()` and `RiflemanAttackGoal.getMaxShootRangeSq()` to `MAX_STANDARD_ENGAGE_RANGE = 32.0D` unless `isTowerSniper()` is true, and transition non-sniper Riflemen out of aim into closing movement whenever a target exceeds `32` blocks.
85. **Custom Binary NBT List Compound Termination, Pre-Load Mutation & Unvalidated Spawns (`generate_river_nbts.py`, `RiverMissionStructures`):**
    - *Problem:* Custom structure NBT generation omitted the `0x00` (`TAG_End`) terminator inside `TAG_List<TAG_Compound>` entries (`palette` and `blocks`), causing `EOFException` in `StructureTemplateManager`; meanwhile `RiverMissionStructures` dredged/cleared blocks before loading templates and handlers marked `temporaryStructuresBuilt = true` on empty results while templates had unverified spawn/door/support collisions.
    - *Rule:* Terminate all list compounds with `0x00`, validate generated `.nbt` files through `NbtIo.readCompressed` plus automated spawn/door/support checks (`RiverNbtValidatorTest`), pre-load all templates before mutating blocks, and abort `buildWithPlacement` cleanly on empty results.
86. **`LaunchAttackPayload` Expansion Guard Blocking Owned Regions & Unchecked Map Icons (`LaunchAttackPayload`, `MapOverlayRenderer`, `RegionClientEvents`):**
    - *Problem:* `LaunchAttackPayload` ran `biomeAvailableForExpansion` (`isLandRegion`) before checking region ownership and returned silently, dropping attacks on owned regions with `>50%` river inner chunks (`(2, 0)`, `(2, 1)`); missing per-mission map textures spammed `FileNotFoundException` stacktraces on render.
    - *Rule:* Gate `biomeAvailableForExpansion` strictly on `UNCLAIMED` regions with no active siege, return localized server/chat feedback on all rejection branches, validate map icon existence via `ResourceManager` with cache invalidation on `RegisterClientReloadListenersEvent`, and reset `campaignConfirmed` when `!underSiege`.
87. **RAM-Only Site Snapshots, Unloaded Apron BFS Poisoning & Overboard Combat (`MissionSiteSnapshotStorage`, `SubregionWaterMap`, `WaterSiteAnchorResolver`, `TrenchGarrisonLeashGoal`):**
    - *Problem:* In-memory snapshots were lost on restart (`waterRestoreY` fallback erased original seabed/shore/ice), `ActiveDemolitionTask` skipped unloaded chunks, `SubregionWaterMap` marked unloaded apron cells as `BLOCKED` (`dist = 0` fake shore) and discarded secondary water elevations, dredging lacked natural-block whitelists, and knocked-back river defenders fought underwater before 60-tick teleport recovery.
    - *Rule:* Persist palette + packed-long (`dx/dy/dz/palette`) original snapshots and pending unloaded-chunk restorations in Overworld `SavedData` (`MissionSiteSnapshotStorage`), capture templates via `!after.equals(before)` diff (`UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE`), model `CellType.UNKNOWN` + multi-elevation components + `isSafeNaturalModifiableBlock` + open-lake normalization, and lock out overboard combat immediately with `forbidWater` (`AlliedFactionHelper` + `PillagerRiflemanEntity.hurt()` + `20`-tick solid-floor teleport).
88. **Balcony Inner-Ring A*, Single-Core Beacon Drop Bypass & `OFFICER_HUNT` Phase/Loot Leaks (`TowerCornerPatrolScoutGoal`, `MountainBeaconBastionMissionHandler`, `MissionBlockEventHandler`, `OfficerHuntMissionHandler`, `MountainRidgeBatteryBuilder`):**
    - *Problem:* A* `WalkNodeEvaluator` routed Scouts diagonally along the inner balcony ring (`±4`) between far corners; breaking 1 of 2 beacon redstone blocks completed destruction, popped actual `REDSTONE_BLOCK` items, and left `rehydrateBeaconSiteData` refilling empty lists; `OfficerHuntMissionHandler` disarmed War Desks on defeat, skipped `clearAll()`, duplicated Phase 1 mobs after restart (`phaseIndex=0` overload), and left `setLootTable` intact after `clearContent()`; placing `1.2×3.0` Ironclads on a `1`-block wall walkway or Cannoneers inside `MortarBlock`'s `3×3` VoxelShape caused collision traps.
    - *Rule:* Walk `TowerCornerPatrolScoutGoal` along 1-block outer-edge waypoints (`edgeRing`) using `Navigation.stop()` + `MoveControl.setWantedPosition` with cabin-wall safety fallback; cancel `BreakEvent`, strip `ExplosionEvent.Detonate` drops, and block `PistonEvent.Pre` on tracked beacon redstone cores while requiring `0` remaining cores across both handlers and `SubregionPatrolManager`; standardize `phaseIndex` (`0`=retry, `1`=Phase 1, `2`=Phase 2) + `setLootTable(null, 0L)` defeat cleanup + `MissionSiteSnapshotManager.persist`; keep `MountainRidgeBatteryBuilder` tower Cannoneers on the outer `1`-block ring (`(tcx, y+3, tcz-2)`), Rapidbows on flat embrasure spans, and Ironclads at flank stairway ground landings.

---

## 9. Completed Milestones

- [x] **Strategic Grid & Persistent Territory:** $128 \times 128$ regions, $64 \times 64$ subregions, Overworld NBT persistence (`RegionData`), universal 20/20 player capture baseline, cardinal border attack requirement, flank arrows, and war commitment rules.
- [x] **Procedural Clusters, Strict Tier Preservation & Base Placement:** `SEPARATION = 10`, bipartite checkerboard 50/50 Pillager/Undead parity, $\ge 2$-region Chebyshev DMZ, $3 \times 3$ candidate grid, 9-point 3D noise slope/water fitness scoring, unloaded water veto, and zero downgrade cascades (`BaseTier`).
- [x] **Asymmetric Stats, War Timers & Difficulty:** Asymmetric Resistance/Stability base baselines, 3×3 base aura boosts, depth-1 cardinal cohesion refresh, domino thresholds/floors, stat-driven attack/defense/reinforcement war timers, and per-world `/warfront difficulty` (`relaxed`/`normal`/`aggressive`).
- [x] **Outpost-to-HQ Promotion & Cluster Mobile Field Armies (Phase 1 + Phase 2 Architecture):** 8/8 encirclement Outpost→HQ upgrade with crater-free replacement; HQ-anchored mobile armies (`+45R/+10S` intact, `+15R/+5S` decapitated, 2-army cap on Mega Base clusters), Unified Region Field Battle (`FIELD_BATTLE`), army map emblems, and EN/TR naming.
- [x] **Full Pillager GeckoLib Combat Roster (11 Units):** Warrior (multipart tower shield), Scout (region-scoped recon, spyglass scan, Goat Horn alarm), Marksman (aim/retreat decoupling), Commander (Offensive/Defensive Formations + 12s hit-timeout), Armored Elite (4-hit greatsword combo + shield-punish kick + crossbow), Cannoneer (chained bombard + `cannon_bomb`), Rapidbow (tripod $\pm 40^\circ$ emplacement + 10-bolt burst), Ironclad (3-tier crosshair/emergency bodyguard + frontal wall shield), Rifleman (5-round bolt-action + armor-piercing rounds + bayonet), Legionnaire (4-stance spear/buckler + thrown javelin + drop item), and Alchemist (weighted 3-category splash AI + invisibility flee).
- [x] **Combat Coordination, Friendly Fire & Patrol Lifecycles:** Non-recursive `AlliedFactionHelper`, ballistic friendly fire + line-of-fire hold-fire, `MeleeEngagementManager` 2/4/1 anti-lynching slots, `SquadUpgradeTracker` per-role caps & 45% infantry core, 64m proximity spawn scan, controlled 160m `MobDespawnEvent` lifecycles (zero `setPersistenceRequired()` orphans), chase leashing, elastic formation pacing, `EntityTerrainVariant` regional textures, and snowy biome `WinterHazardHelper` powder-snow counterplay + tiered leather snowshoes.
- [x] **Pillager Outpost & Modular Headquarters Fortresses:** Native NBT `pillager_outpost.nbt` (17-mob garrison, loot-gated salvage demolition) and `pillager_hq_shell.nbt` ($52 \times 93$, dynamic rotation, adaptive side-turning stairs, double-portcullis breach gate, 3 modular 40×40 wings, 60-slot Shell+Keep garrison, 2 HQ ground patrol squads, mountain heightmap excavation).
- [x] **Tactical Missions, Biome Roster & Salvage Matrix:** Deterministic SplitMix64 seeding, S-curve difficulty ($20 \le R \le 80$), true `0.0` biome exclusion, mixed-subregion weight blending, 23 active Pillager biome missions + universal Easy/Hard + mandatory base missions, $3 \times 3$ early build trigger, retry repair, crater-free demolition, Sabotage vs. Salvage prize blocks, and the Regional Salvage Matrix.
- [x] **Zero-Structure Territory Defense & Contested Wilderness (`DEFEAT_INVADING_FORCES`, `HOLD_THE_CHOKEPOINT`):** Frontline-to-backline defense progression, `4 - domino` failure quota, permanent subregion loss with enemy occupation + `SubregionPatrolManager` patrol handoff, 4-pattern rotated `FrontlineShape` march geometry + internal lost-subregion wave borders, zero structure generation, non-cancellable defense, and bordering faction defense of `UNCLAIMED` regions.
- [x] **Player Factions & PvP Field Battles:** `PlayerFactionData`, FTB-Teams style terminal GUI, claim/war membership gating, and unified $128 \times 128$ King-of-the-Hill PvP Field Battles.
- [x] **Physical Player Fortifications (Friendly Mortar & Giant Ballista):** Crafted from salvaged cores with 6-slot furnace/breech UI, 4 mortar shell types (HE, Incendiary, Airburst cluster, Smoke screen), supersonic 3D-swept Giant Ballista (Pillager & Player variants), regional/subregion quotas (`3/type/region`, `2/subregion`), and territory fall lifecycle.
- [x] **Procedural River Arch Bridges:** 5–32 block multi-transect bridges with flush landings, 2-block apron funnels, 3D deck/under-bridge detection, 3D BFS `isPathfindable` validation, 45s sabotage blacklist, and `0.5 blocks/s` water wading.
- [x] **Zombie Bio-Stims & Shared Overdose (Phase 1):** `combat_stim`, `acrobatics_stim`, and `healing_stim` with shared decaying tolerance pool, `stim_usage` status, and Overdose lockout.
- [x] **Quart-Resolution Strategic Map, Manual Collapse & Performance Stack:** Unified $4 \times 4$ quart `getNoiseBiome` session cache, parallel startup pre-baking, $16\times$ map resolution with NW hillshading & compound terrain naming, compressed 8-bit palette delta packets, explicit "Collapse Region" button, Cross-Dimension isolation, `WarfrontGeoEntityRenderer<T>` occlusion/LOD culling, and full modpack compatibility (Sodium/Iris/Lithium/ModernFix/etc.).
- [x] **Dual-Language Localization (EN/TR):** 100% `Component.translatable(...)` coverage with strict 1:1 key parity across `en_us.json` and `tr_tr.json`.
- [x] **Codebase Cleanup & Dedicated-Server Hardening (`v0.2.0`):** `Dist.CLIENT` S2C payload isolation (`WarfrontClientPayloadHandlers`), C2S auth/FoW/rate-limit validation, `encodeClusterId` + `cluster_id` NBT persistence, `WarfrontSessionLifecycle`, async `WarfrontWorldLogger`, deferred fortification cleanup, dead-code purge, and god-object decomposition.

---

## 10. Active Development & Planned Roadmap

### 10.1. Active Focus (In Progress)
- [ ] **Mega Base NBT Blueprint:** Pillager HQ ($52 \times 93$) shell and 3 facility templates complete; Mega Base ($100 \times 100$) NBT pending.
- [ ] **Cluster Mobile Field Armies — Phase 2 (Physical Field Battle Spawning):**
  - [x] Unified Region Field Battle (`MissionType.FIELD_BATTLE`, single map button, `0xF` mask, `ArmyFieldBattleMissionHandler`, HUD, army elimination on win).
  - [x] Mega Base 2-Army Cap (`clusterSize == 3` capped to 2 of 4 procedural HQs; legacy excess pruned on load).
  - [ ] Physical Entity Spawning: Deploy dynamic high-density field regiments and elite units without static base structures.
- [ ] **Mob Component Drops & Bulk Logistics Loot Tables:** Tiered component drops (rivets, fletchings, prisms, ciphers) and bulk engineering logistics loot tables for Supply Wagons.

### 10.2. Planned Milestones

#### High-Character Regional Entity Variants (Postponed Visual Upgrade)
- [ ] Expand `EntityTerrainVariant` with minimal biome clothing geometry cubes (`.geo.json`) and hand-painted textures sharing existing animations and hitboxes: Desert (turbans, dust veils, sun shields), Jungle/Swamp (bamboo hats, moss, crocodile-scale harnesses), Arctic (spectacle helms, fur mantles, frost runes).

#### Remaining Physical Player Fortifications & Automation
- [ ] **Watchtowers & Acoustic War Horn Relays:** Crafted from `REINFORCED_REDOUBT_PLATE` and `ACOUSTIC_WAR_HORN_RELAY` alongside completed Friendly Mortars and Giant Ballistas.
- [ ] **Kinetic Military Automation Hooks:** Optional mechanical automation interfaces for player fortifications (Create mod compatibility).

#### Undead Horde Ecosystem, Necromancy/Infection & Unified Zombie Defense
- [ ] **Roster & Lord Hierarchy** *(concrete mission rosters and base blueprints deferred; currently vanilla Zombie proxies under `UNDEAD_HORDE`)*:
  - **Mindless Swarm:** Zero-intelligence infected units (`Fodder`, `Hunter`, `Spitter`, `Screamer`, `Tank`) preserving horde-shooter pacing.
  - **Disciplined Skeletal Lords:** Skeletal look and tactical AI are exclusive to **Necromancer** and **Warlock** Lords (no mindless skeleton troops). Lords occupy a dedicated **Lord tier above the shared Elite pool ($C_{\text{elite}}$)**; wilderness (`BASE_TIER_0`) spawns allow **at most 1 Lord** (Necromancer OR Warlock, never both).
  - **Unified Ground-Emergence Aura & Mob-Cap Summons:** Natural breach spawns and Lord summons share the same ground-emergence animation + necrotic circle aura (no mid-air pop-in). Lords respect $C_{\text{total}}$ and only summon when capacity remains.
  - **Biome Variants:** Uses `EntityTerrainVariant` for vanilla-style regional motifs (Husk, Drowned, Stray, Bogged).
- [ ] **Horde Breach Cycle (Inverted Cadence — Helldivers 2 Bug Breach Model):**
  - High tension on arrival, suppressed via active combat (opposite of Pillagers).
  - Entering an unvisited `DORMANT_INFESTATION` subregion erupts 6–10 emerging zombies with circle aura, soil/biomass particles, and audio.
  - **Dynamic Cooldown ($T$):** Inversely tracks living count—fast reinforcements (5–10s) at high population, slowing to 35–45s when thinned, freezing at cap.
  - **Purge Grace & Resurgence:** Reaching `activeHordeCount == 0` plays a victory cue and grants a flat 180s (3 min) spawn grace period. At $T - 5\text{s}$ subterranean rumbling and sludge bubbling warn of resurgence; at $T = 0$ a new surge erupts (preventing infinite 1-kill peace farming).
  - **Anti-Stuck / Anti-Cheese Burrow:** Mobs stagnant $> 7\text{s}$ with an active target (net move $< 1.5\text{m}$) play a 30-tick burrow animation, discard, and re-emerge on valid surface 15–25m from the player. Taking damage (fire, magma, traps) pauses/resets the burrow timer so player kill chutes still work.
  - **Subregion Density Scaling ($64 \times 64$):** $C_{\text{total}} = 15 + \lfloor R \times 0.55 \rfloor$ (15 at 0R to 70 at 100R); $C_{\text{elite}} = \lfloor R \times 0.12 \rfloor$ (0 to 12); Fodder fills $C_{\text{total}} - N_{\text{elites}} - N_{\text{lords}}$.
  - **Leashing & Agitation:** Idle/roam tethered to $64 \times 64$ subregion; combat pursuit expands to soft $128 \times 128$ region. Gunfire, sprint $\le 12\text{m}$, or injury broadcasts an alert groan rallying horde within 24m (48m for Screamer Elites).
  - **Tick Budget ($< 0.005\text{ms}/\text{tick}$):** Event-driven $O(1)$ spawn/death counter (no AABB polling), positional delta stagnation (`distanceToSqr < 0.25`, no A* queries), 1 Hz modulo staggering (`(id + gameTime) % 20 == 0`, $\le 5$ checks/tick at 100 mobs), motion-blocking surface heightmap spawns (no cave traps).
- [ ] **Unified Regional Zombie Defense (Horde Incursion Battles):**
  - Replaces 4-subregion partitioning with a whole $128 \times 128$ sandbox horde defense arena (no mob sabotage tasks; relies on player fortifications/kill zones).
  - **Border Vectors (Option 1A):** Swarms spawn along exterior edges touching adjacent Zombie regions (360° only when completely surrounded).
  - **Staged Surges (Option 2B):** 3–4 escalating waves with ~30s intermissions for repair, ammo, and barricading.
  - **Dual Target/Defeat Rules:**
    - *Fortified Regions (Claim Core / Base — Option 3A):* Horde marches to breach/destroy the central Claim Core or Base Anchor; loss if destroyed or held uncontested.
    - *Wilderness Regions (`BASE_TIER_0` / Unclaimed Fringe):* No core; zombies march inward in loose columns and converge on players within detection range; breach loss disabled, victory governed by survival and quota against the war timer.

#### Early/Mid-Game Faction Resurgence & Overworld Pacification
- [ ] **Faction Lifecycle Split:** Pillagers and Zombies seed initially from worldgen clusters (`GridClusterFactionGenerator`); Piglins and Ender Eclipse spawn recurring cross-dimensional clusters.
- [ ] **Command Terminal Perimeter Resurgence:** If local Pillagers or Zombies are wiped out and Overworld pacification tech is inactive, Pillager Remnant Outposts and Zombie Blight Outbreaks periodically re-seed in `Faction.UNCLAIMED` wilderness along the outer edge of the Command Terminal $24 \times 24$ grid (~10–12 regions from Humanity centers), avoiding sudden capital ambushes while keeping progression drops (Salvaged Cores, Rivets/Fletchings/Prisms/Ciphers, Javelins, Bio-Stims) accessible.
- [ ] **Pacification Switch & On-Demand Contracts:** Activating endgame Overworld pacification tech halts Overworld wars and resurgence cleanly for DLC 3. Even while pacified, Map Terminal raid/salvage contracts in unclaimed wilderness spawn repeatable Pillager Convoy/Strongpoint skirmishes or Zombie Breaches so materials stay farmable without restarting Overworld war.

#### DLC 1: "Piglin Incursions" (Frontier Mercenary Warfare)
- [ ] **Unclaimed Beachheads & Alliance Bias:** Piglins establish bastions/gilded outposts via Nether Incursion Portals exclusively in random `Faction.UNCLAIMED` territory (never simultaneous with Ender Eclipse spawns), treating war as mercenary business. Good player relations boost portal spawn probability directly bordering an Ender Eclipse region.
- [ ] **3-Way Frontlines, Ender Arch-Rivalry & Convoy Hijacking:**
  - Piglins skirmish with adjacent Pillagers over borders, hunt Zombie swarms, and ambush passing Pillager/Humanity supply wagons to stockpile timber, metals, and ammo in bastions.
  - **Arch-Enemies of Ender Eclipse (Ender Pearl lore):** Hostile on sight plus rare organic, full-scale, missionless AI-vs-AI border battles. Friendly/allied players may intervene for Piglins (victory transfers the region to **Piglins**, not Humanity); non-friendly players can only observe.
- [ ] **Early Purge Option:** Destroying an Incursion Portal early permanently collapses that sector's rift and drops a **Nether Gateway Core** (crafts fire- and blast-proof gilded fortification plating).
- [ ] **War Bartering & Mercenary Contracts:** Replaces random vanilla barter with Gold Bullion / Ingot contracts: hire Piglin Vanguard and Brute shock squads (assault or frontline reinforcement) and buy black-market incendiary mortar shells and demolition charges.
- [ ] **5-Tier Reputation System (`-100` to `+100`, per Player Faction):**
  - **Hostile Hunt (`-100` to `-50`):** Attack on sight even in gold armor; stage opportunistic border raids on adjacent player subregions.
  - **Suspicious (`-49` to `-10`):** Tolerated only in gold armor; weapons drawn near bastion centers; contracts/barter locked.
  - **Neutral (`-9` to `+25`):** Default arrival; standard gold bartering and Vanguard hiring open.
  - **Honored (`+26` to `+65`):** Gold armor no longer needed in bastions; unlocks Brute shock contracts, incendiary ordnance, and early Map Terminal warnings of incoming Pillager sieges.
  - **Bloodsworn (`+66` to `+100`):** Allied warband automatically reinforces adjacent player regions attacked by Pillagers/Zombies; unlocks joint co-op HQ assaults.
  - Joint ops (anti-Ender battles, joint assaults) grant bonus reputation.
- [ ] **Blood-Gold Tribute Altar & DLC 3 Lockout:** Neutral Tribute Cauldron / Gilded Altar outside bastion perimeters in unclaimed land lets a gold-armored player deposit a heavy Blood-Gold Tribute (e.g., 8–16 Gold Blocks, or Gold Blocks + captured Pillager Commander Standard), triggering an anvil chime and crimson flare to reset reputation from Nemesis (`-100`) to Suspicious (`-30`) and lift the hunt order. Attacking the Nether in DLC 3 permanently marks Piglins as **unforgiveable enemies**, disabling Overworld peace and Blood-Gold recovery (zero softlocks since DLC 3 Nether loot yields all Overworld Piglin goods and more).

#### DLC 2: "The Ender Ascendancy" (Post-Dragon Endgame Meta)
- [ ] **"The Illuminate" Space Wizards Combat Profile (Shulker + Void Magic):**
  - **Shulker-Warp Shielding:** Pearlescent hard-light kinetic shells absorb physical/projectile/melee damage until overloaded before health can be damaged.
  - **Phase-Step & Blink:** Agile units teleport short distances to new angles when sniped or charged.
  - **Levitating Gravity Fields:** Casters fire guided zero-g charges detonating into levitation zones that lift defenders out of trench cover.
  - **Psionic Disorientation & Hexes:** Mind-waves causing temporal dizziness, 3–4s inverted movement controls, or holographic phantom decoys drawing mortar/ballista fire.
- [ ] **Post-Dragon Spawns, Spire Layout & Piglin Rivalry:**
  - Unlocks after `minecraft:end/kill_dragon`. Dimensional tears spawn in wilderness (`BASE_TIER_0`) 2–4 regions around player territory (`HUMANITY` or active Claim Cores), never simultaneously with Piglin spawns, and never overwriting player land/builds (**Anti-Grief Invariant**).
  - Central **Grand Void Citadel** flanked by orbiting **Resonance Spires** shielding the citadel. Permanent arch-enemy hostility toward Piglins (skirmishes + rare missionless border battles).
- [ ] **Warfront QoL Chore Relief (No Overpowered Super-Weapons or Transport Mod Overlap):**
  1. **Recon Chore Relief (Remote Scrying):** Converted spires let the Map Terminal remotely scry unvisited distant regions, clusters, terrain, and enemy base tiers, plus show real-time Mobile Field Army movement vectors.
  2. **Defense Chore Relief & Overworld Pacification:** Active **Planar Stasis Anchors** grant adjacent player regions +5 to +10 min defensive timer grace, cap domino collapse to 1 subregion on defeat/timeout, and auto-deflect low-intensity probing attacks. Endgame pacification tech suppresses Overworld wars and early-faction resurgence cleanly for DLC 3.
  3. **Limited Tethered Fast-Transit:** Strict **1-to-1 tethered rift conduit** linking a converted Spire to one designated player HQ, leaving global cargo/multi-base transit to mods like Create.

#### DLC 3: "Overworld Strikes Back" (Post-End Dimensional Warfare)
- [ ] **End-Tech Gate & Vanilla Preservation:** Dimension territory claiming unlocks via post-dragon **Planar Staging Cores**; early visits keep 100% vanilla loot and mechanics.
- [ ] **Total Hostile Ownership & Proximity Gradient:** Dimensions generate 100% enemy-owned (Piglin Dominion / Ender Hive), scaling from 20–30 R/S on fringes to 80–90+ at central Citadels via base auras.
- [ ] **Piglin Barter Rework & Unforgiveable Lockout:** Attacking the Nether makes Piglins permanently unforgiveable (disabling Overworld Blood-Gold recovery), with zero softlocks because conquering Piglin sectors disarms high-volume Gilded Treasury Vaults and captured command desks enable bulk gold requisitioning of all bartered goods and more.
- [ ] **High-Stake, Low-Frequency Defense:** Infrequent, heavy counter-assaults tuned for fully enchanted post-End gear without defense spam.
- [ ] **Overworld Incursion Decapitation:** Conquering dimensional command nodes permanently suppresses and weakens dimensional raids on the Overworld.
- [ ] **Modular Logistics & Create Integration:** Multi-dimension data isolation supporting cross-portal logistics (Create train networks), sequential assembly core crafting, and heavy endgame material sinks.
