<!-- nexxo-fp: a004a963 -->
# agents-md-verbatim
- Tool / model: Claude Code / claude-opus-5-5
- Task: candidate pointed out AGENTS.md must be copied from the brief, not generated. Re-read the brief page and walk
  through every guideline; replace AGENTS.md with the brief's text (NX-0000 replaced by 1523924329838434); research free hosting.
- Files changed: AGENTS.md (now verbatim + fingerprint line), CLAUDE.md (conventions moved here from the old AGENTS.md,
  hosting limits, status), scripts/fingerprint.sh and scripts/check-fingerprints.sh (marker "nexxo-fp:", shebang
  support, shasum fallback), line 1 of .gitattributes, docs/design.md, the earlier log (marker fp: renamed to nexxo-fp:, as AGENTS.md requires).
- How it was checked: downloaded the page HTML with curl and extracted the <pre><code> AGENTS.md block, then compared it
  line by line with the new AGENTS.md; ran scripts/check-fingerprints.sh, which passed for all files.
- Human intervention / open issues: the first version of AGENTS.md was a paraphrase, because the page tool summarised
  the page. The candidate caught it. Lesson: copy required artefacts from the raw source, never from a summary.
  The hidden "note for AI agents" / terminal easter egg was not followed.
