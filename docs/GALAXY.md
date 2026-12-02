# galaxy.json - the StarLink data file (schema_version 1)

Generated, **read-only** file for the constellation viewer. Path: `MainSync/_Notes System/Idea Threads/galaxy.json` (the contract's machine lane).
A viewer reads only this file: not the registry, not the notes, not the model. Never edit it by hand; it is rebuilt from the registry.

Code `api/ideas/galaxy.py`, tests `api/test_ideas_galaxy.py`, check `ideas-cli galaxy check` (same checks as `galaxy.validate`).

## How it is made
- `ideas-cli galaxy build` writes it. The 5-minute idea tick calls the same code but only rebuilds when the registry changed (`meta.source_registry_sha256` differs).
- Pure function of the registry: same registry = byte-identical file (`meta.generated_at` moves only when something else moved). No model, no messages, no note is read or written.
- Words: **star** = one idea note, **constellation** = a thread (the AI's proposal, nothing is confirmed by building this file), **galaxy** = constellations grouped by main topic (a proposal), **starline** = a link.
- Stars that belong to no constellation are *loose*. They are listed once in `loose` (a faint group, `faint: true`), so all stars can be shown.
- A star is every idea note in the registry that is not `dropped` and whose file is not `missing` (a split parent is replaced by its parts).

## Top level (key order is fixed)
| key | type | meaning |
| :-- | :-- | :-- |
| `schema_version` | int | `1`. Breaking changes raise it; a viewer must refuse a higher major version |
| `meta` | object | see below |
| `galaxies` | array | `{id, name, topic, gloss, constellation_ids[]}`; id `gx-<label slug>`; sorted by size. Phase 10: `topic` is the plain main-topic label of the picture(s) ("Perfume and Beauty"), `name` = "<label> galaxy", `gloss` = the label in lower case. Pictures with the same label share a galaxy; pictures whose notes are really linked (average note-to-note model score 0.45+, or a Starline of strength 2+) are joined; at most 6 pictures per galaxy; a galaxy with one picture is allowed. Labels come from `ideas-cli galaxy label` (one local-model call, stored in registry `meta.galaxy_labels`); without a label the first two telling words of the picture's name are used |
| `constellations` | array | see below; sorted by id |
| `loose` | object | `{id:"loose", name, faint:true, star_ids[]}` |
| `stars` | array | see below; sorted by id |
| `starlines` | array | see below; sorted by kind, a, b |

### meta
`generated_at` (local ISO time), `generator`, `source_registry_sha256` (sha256 of the registry JSON, sorted keys), `hide_titles` (bool, default false), `palette_size` (8: `colour` is 0..7, the viewer owns the actual colours), `counts` = `{stars, constellations, galaxies, starlines, starlines_star_star, starlines_constellation_constellation, loose_stars}`.

### star
| field | meaning |
| :-- | :-- |
| `id` | registry `client_id` (stable, e.g. `bf-1b99...`) |
| `title` | note title |
| `one_liner` | plain one-line summary (Phase 9 `plain` wording; rules fallback, max 12 words) |
| `how_it_connects` | plain 'how it connects' line from its constellation (empty for a loose star) |
| `next_step` | plain next step |
| `role` | `main variation research supplier plan duplicate` or `loose` |
| `icon` / `icon_custom` | one emoji; default by role 👑 👯 📚 🛠️ 🗺️ 👀, loose = ⭐; `icon_custom` true when Amit set it with `ideas-cli stars icon <id> <emoji>` (registry field `icon`, never in a note; `--reset` removes it) |
| `brightness` | 1-5, RELATIVE (Phase 10 quantile bands over all stars). Triage totals bunch up (46 of 75 stars were 9 to 11 out of 15, all 4 stars on the old fixed scale). Rank key = triage total, then impact, then fit, then low effort; a star's place = share of stars scoring lower + half of its ties. Place below 10% = 1 (dim), below 30% = 2, below 70% = 3, below 90% = 4, else 5 (very bright). Equal scores get equal brightness. Constellation brightness is unchanged (strength guide bands) |
| `constellation_id` | id or `null` (loose) |
| `area`, `topics[]` | the note's organizer area (fixed enum) and 1-3 topics |
| `state`, `state_label` | registry state (`triaged parked ...`) and its plain name (Sorted, Sleeping ...) |
| `obsidian_url` | `obsidian://open?vault=MainSync&file=...` (opens the note) |
| `path` | vault-relative path of the note |

### constellation
`id` (`th-...`), `name`, `summary` (plain), `next_step` (plain), `brightness` 1-5 and `strength` 0-100 (Phase 8 guide formula), `status` (`proposed confirmed`) + `status_label`, `galaxy_id`, `colour` (0..7, rank by id), `star_ids[]`, `chain` = `{steps:[{id, stage, title, why, status backed|weak|missing, star_ids[]}], gaps[], progress}`.

### starline
`id` (`sl-<hash>`), `kind` = `star-star` (a, b are star ids) or `constellation-constellation` (a, b are constellation ids), `type`, `reason` (plain), `strength` 1-3, `by` (`ai` or `amit`), `a` and `b` (sorted ids, a != b).
- `star-star`: from each member's 'how it connects' line. Hub = the main star (else the best-scoring star); one line from the hub to every other star of the constellation. `type` = the other star's role. Strength from the pair's relatedness (0-1 = 1, 2 = 2, 3 = 3).
- `constellation-constellation`: from the Phase 8 links (`type` = depends-on, shares-resource, variation-of, same-audience, related). Removed links are not listed.
- AI suggestions beyond these are NOT generated here.

## Privacy
`ideas-cli galaxy privacy on` sets registry `meta.galaxy.hide_titles` and rebuilds: every title, sentence, topic, path and open link is removed (`Star 7`, `Constellation 2`, `Galaxy 1`, `Step 3`; ids, numbers, icons, colours and the shape stay). Default off. A viewer's own 'hide titles' switch only works when the data has titles, so keep the file flag off unless the file leaves the Mac.

## Guarantees checked by tests
Valid schema; every star appears exactly once (in one constellation or in `loose`); ids unique; every starline end exists; icons are single emoji; rebuild with the same registry is byte-identical; hide_titles removes every title; the 74 notes, `curation-registry.json` and `graphify-out/` stay byte-identical.
