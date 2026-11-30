"""Idea System Phase 2 (Mac only): auto-triage, Ideas Dashboard, topic-triggered review, parking, lifecycle.

store    registry I/O, states, organizer-property writer (frontmatter only, body byte-identical)
signals  topic start signals (Projects table, Open Loops), project->topic map, cooldown
triage   local-model triage (injection-safe prompt, fail-closed), split, related, score
views    Ideas Dashboard.md, Idea Reviews/<Topic>.md, needs-decision-only messages
cli      `ideas-cli` (tick, triage, state, review-topic, confirm, map, ...)
"""
